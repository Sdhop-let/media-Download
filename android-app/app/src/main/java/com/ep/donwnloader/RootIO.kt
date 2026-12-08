package com.ep.donwnloader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Root 文件通道：经 su 访问本 App 进程无权直读的路径——典型是其他应用的
 * Android/data 私有目录（Android 11+ 的 FUSE 拦截无视 MANAGE_EXTERNAL_STORAGE）。
 *
 * 设计原则（2026-09-11 用户拍板，替代旧版整树镜像 cp -rpu）：【零镜像、零复制】
 *  - 目录枚举 / 元数据（size+mtime）/ 哈希 / sidecar 文本：全部在设备侧命令直出，
 *    只向 App 传文本，不落盘；
 *  - 仅当消费方必须随机访问 fd（视频播放 seek、MediaMetadataRetriever 抽帧、
 *    系统分享、FileProvider）时，才由 ContentAccess 按需把【单个文件】流式物化到
 *    本 App cache（LRU 清理）；
 *  - 属主目录（Edqiu 生态）永不写入、永不改动。
 *
 * 与 RootProxy 的差异：RootProxy 面向代理探测（授权失败静默 15 分钟、短超时）；
 * 本类面向文件操作——大目录枚举/批量哈希可达数十秒，长超时 + 输出格式约定。
 */
object RootIO {

    private const val SU_TIMEOUT_MS = 180_000L   // 3 分钟：大目录枚举/批量 md5 单条命令正常远小于 3 分钟；md5Batch 已按 40 个/批分批执行，每批独立计时
    private const val SMALL_OUTPUT_MAX_BYTES = 1 * 1024 * 1024
    private const val TREE_OUTPUT_MAX_BYTES = 32 * 1024 * 1024
    private const val SENTINEL = "__ROOTIO_OK__"
    private const val TREE_ERROR_MARKER = "__ROOTIO_STAT_ERROR__"

    /** su 是否可用（复用 RootProxy 的探测与缓存；未授权/非 root 返回 false）。 */
    fun available(): Boolean =
        runCatching { RootProxy.probe().suAvailable }.getOrDefault(false)

    /**
     * su -c 执行命令，返回有上限的 stdout（含哨兵校验由调用方做）；
     * 失败、输出超限或超时返回 null。stderr 单独排空，避免错误输出填满管道。
     */
    fun exec(
        cmd: String,
        maxBytes: Int = SMALL_OUTPUT_MAX_BYTES,
        isCancelled: () -> Boolean = { false },
    ): String? {
        if (maxBytes < 0) return null
        return try {
            val p = ProcessBuilder("su", "-c", cmd).start()
            val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val outputExceeded = AtomicBoolean(false)
            val readFailed = AtomicBoolean(false)
            val stdoutReader = Thread({
                try {
                    p.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > maxBytes - total) {
                                outputExceeded.set(true)
                                runCatching { p.destroyForcibly() }
                                break
                            }
                            output.write(buffer, 0, count)
                            total += count
                        }
                    }
                } catch (_: Exception) {
                    readFailed.set(true)
                }
            }, "RootIO-stdout")
            val stderrDrainer = Thread({
                runCatching {
                    p.errorStream.use { error ->
                        val buffer = ByteArray(8192)
                        while (error.read(buffer) >= 0) Unit
                    }
                }
            }, "RootIO-stderr")
            stdoutReader.isDaemon = true
            stderrDrainer.isDaemon = true
            stdoutReader.start()                 // 并行读流，防管道缓冲满死锁
            stderrDrainer.start()                // stderr 不参与结果，但必须排空

            val deadline = System.currentTimeMillis() + SU_TIMEOUT_MS
            var completed = false
            var wasCancelled = false
            while (!completed && System.currentTimeMillis() < deadline) {
                if (runCatching { isCancelled() }.getOrDefault(false)) {
                    wasCancelled = true
                    break
                }
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                completed = p.waitFor(minOf(200L, remaining), TimeUnit.MILLISECONDS)
            }
            if (!completed || wasCancelled || outputExceeded.get()) runCatching { p.destroyForcibly() }
            if (!completed) runCatching { p.waitFor(1000, TimeUnit.MILLISECONDS) }
            stdoutReader.join(1000)
            stderrDrainer.join(1000)

            if (!completed || wasCancelled || outputExceeded.get() || readFailed.get() ||
                stdoutReader.isAlive || stderrDrainer.isAlive || runCatching { p.exitValue() != 0 }.getOrDefault(true)
            ) {
                runCatching { p.destroyForcibly() }
                null
            } else {
                String(output.toByteArray(), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** shell 单引号转义（防路径中的 ' 破坏命令）。 */
    private fun sh(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    /** 路径 → md5 前 12 位稳定 key（本地副本命名/旧镜像目录识别用）。 */
    fun key12(s: String): String = runCatching {
        MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(12)
    }.getOrDefault("")

    // ---------- 只读元数据（零复制） ----------

    /** 设备侧文件条目：绝对路径 + size + mtime(ms)。 */
    data class RootEntry(val path: String, val size: Long, val mtimeMs: Long)

    /**
     * 枚举目录树全部文件（含 size/mtime），单次 su 会话直出文本。
     * 每条记录使用 base64 路径，避免空格、竖线和换行破坏行/字段边界；元数据仍以 '|' 分隔。
     * 空树返回空 list（合法状态）；目录、遍历、stat、解析或输出超限失败均返回 null。
     */
    fun listTree(srcPath: String, isCancelled: () -> Boolean = { false }): List<RootEntry>? {
        if (srcPath.isBlank()) return null
        val statScript =
            "stat_line=\$(stat -c '%s|%Y' \"\$1\") || { printf '%s\\n' '$TREE_ERROR_MARKER'; exit 1; }; " +
                "encoded_path=\$(printf '%s' \"\$1\" | base64 | tr -d '\\n') || { printf '%s\\n' '$TREE_ERROR_MARKER'; exit 1; }; " +
                "[ -n \"\$encoded_path\" ] || { printf '%s\\n' '$TREE_ERROR_MARKER'; exit 1; }; " +
                "printf '%s|%s\\n' \"\$stat_line\" \"\$encoded_path\""
        val command = "test -d ${sh(srcPath)} || exit 21; " +
            "find ${sh(srcPath)} -type f -exec sh -c ${sh(statScript)} sh {} \\; || exit 22; " +
            "printf '%s\\n' ${sh(SENTINEL)}"
        val out = exec(command, TREE_OUTPUT_MAX_BYTES, isCancelled) ?: return null
        if (!out.endsWith("$SENTINEL\n") || out.contains(TREE_ERROR_MARKER)) return null

        val records = out.dropLast(SENTINEL.length + 1)
        if (records.isEmpty()) return emptyList()
        val lines = records.split('\n')
        if (lines.lastOrNull() != "") return null

        val entries = ArrayList<RootEntry>(lines.size - 1)
        for (line in lines.dropLast(1)) {
            if (line.isEmpty()) return null
            val fields = line.split('|', limit = 3)
            if (fields.size != 3) return null
            val size = fields[0].toLongOrNull() ?: return null
            val mtimeSeconds = fields[1].toLongOrNull() ?: return null
            val pathBytes = runCatching { Base64.getDecoder().decode(fields[2]) }.getOrNull() ?: return null
            val path = runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(pathBytes))
                    .toString()
            }.getOrNull() ?: return null
            if (path.isEmpty()) return null
            val mtimeMs = runCatching { Math.multiplyExact(mtimeSeconds, 1000L) }.getOrNull() ?: return null
            entries += RootEntry(path, size, mtimeMs)
        }
        return entries
    }

    /** 单文件 stat（低频场景：重复下载命中检查、单文件存在性）。失败返回 null。 */
    fun statOne(path: String): RootEntry? {
        val out = exec("stat -c '%s|%Y|%n' ${sh(path)} 2>/dev/null || exit 24; printf '%s\\n' ${sh(SENTINEL)}")
            ?: return null
        if (!out.contains(SENTINEL)) return null
        val seg = out.lineSequence().firstOrNull { it.contains('|') && !it.contains(SENTINEL) } ?: return null
        val parts = seg.split('|', limit = 3)
        if (parts.size < 3) return null
        val size = parts[0].toLongOrNull() ?: return null
        val mtime = parts[1].toLongOrNull() ?: return null
        return RootEntry(parts[2], size, mtime * 1000L)
    }

    /** 读文本文件（sidecar JSON 等小文件，最多 1 MiB）。哨兵隔离内容边界，失败返回 null。 */
    fun catText(path: String, isCancelled: () -> Boolean = { false }): String? {
        val out = exec("cat ${sh(path)} || exit 23; printf '\\n%s\\n' ${sh(SENTINEL)}", SMALL_OUTPUT_MAX_BYTES, isCancelled)
            ?: return null
        if (!out.endsWith("$SENTINEL\n")) return null
        return out.dropLast(SENTINEL.length + 1)
            .trimEnd('\n')
            .takeIf { it.isNotEmpty() }
    }

    /**
     * md5sum 批量：远端直出哈希（视频几十 MB 也不传输内容）。
     * 每条命令限 40 个文件防 ARG_MAX；返回 path → hash（32 hex）。
     */
    fun md5Batch(paths: List<String>, isCancelled: () -> Boolean = { false }): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val out = mutableMapOf<String, String>()
        paths.chunked(40).forEach { chunk ->
            if (runCatching { isCancelled() }.getOrDefault(true)) return@forEach
            val res = exec(
                chunk.joinToString(" ") { sh(it) }
                    .let { "md5sum $it 2>/dev/null || exit 25; printf '%s\\n' ${sh(SENTINEL)}" },
                SMALL_OUTPUT_MAX_BYTES,
                isCancelled
            ) ?: return@forEach
            if (!res.contains(SENTINEL)) return@forEach
            res.lineSequence().filter { !it.contains(SENTINEL) }.forEach { line ->
                val hash = line.takeWhile { it.isLetterOrDigit() }
                if (hash.length != 32) return@forEach
                val path = line.dropWhile { it != ' ' }.trimStart(' ', '*')
                if (path.isNotBlank()) out[path] = hash
            }
        }
        return out
    }

    // ---------- 按需流读取 / 物化（消费方需要 fd 或随机访问时） ----------

    /** su cat 流：读 sidecar / 流式复制单文件。用完必须 close()（联动销毁进程）。 */
    fun catStream(path: String): InputStream? = try {
        val p = ProcessBuilder("su", "-c", "cat ${sh(path)}").start()
        SuStream(p.inputStream, p)
    } catch (_: Exception) {
        null
    }

    /** 包装 su cat 的 stdout；close 时销毁进程防僵尸。 */
    private class SuStream(private val src: InputStream, private val proc: Process) : InputStream() {
        override fun read(): Int = src.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len)
        override fun available(): Int = src.available()
        override fun close() {
            runCatching { src.close() }
            runCatching { proc.destroy() }
        }
    }

    /** 把远端文件流式物化到本地 dst（由 ContentAccess 决定 dst 与清理策略）。 */
    fun materialize(path: String, dst: File): Boolean {
        val s = catStream(path) ?: return false
        return try {
            dst.parentFile?.mkdirs()
            dst.outputStream().use { out -> s.use { it.copyTo(out, 1 shl 16) } }
            dst.isFile && dst.length() > 0L
        } catch (_: Throwable) {
            runCatching { dst.delete() }
            false
        }
    }

    /** 删除目录树（仅限本 App 自有目录，如废弃 mirror 的退役清理）。 */
    fun rmTree(path: String): Boolean {
        val out = exec("rm -rf ${sh(path)} && echo $SENTINEL") ?: return false
        return out.contains(SENTINEL)
    }
}
