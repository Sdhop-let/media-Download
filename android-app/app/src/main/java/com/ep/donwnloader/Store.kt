package com.ep.donwnloader

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 全局单例容器。 */
object Store {
    lateinit var appContext: Context
    lateinit var db: Db
    lateinit var prefs: Prefs
    lateinit var proxy: ProxyManager
    lateinit var tasks: TaskManager
    lateinit var imageLoader: coil.ImageLoader
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 系统分享进来的待下载链接（下载页自动填充；用状态以便前台新分享即时生效） */
    var pendingShare: String? by androidx.compose.runtime.mutableStateOf<String?>(null)

    /** 媒体库数据版本号：媒体入库/恢复/登记的所有路径自增，素材库观察它即时重查刷新。 */
    var mediaVersion: Int by androidx.compose.runtime.mutableStateOf(0)

    /** 下载页输入框草稿（跨标签页保留） */
    val draftInput = androidx.compose.runtime.mutableStateOf("")

    /** 主题模式："system" / "light" / "dark"（运行时状态，供 UI 观察） */
    var themeMode by androidx.compose.runtime.mutableStateOf("system")

    /** Material You 动态取色已随莫奈功能整体移除（2026-10-25）：主题 = 种子色派生，稳定可预期 */

    /** 自定义主题种子色 "#RRGGBB"；"" = 默认深蓝（运行时状态） */
    var accentSeed by androidx.compose.runtime.mutableStateOf("")

    /** 底部当前 tab（0 下载 / 1 素材库 / 2 代理 / 3 设置）；空状态跨页引导跳转用 */
    var selectedTab by androidx.compose.runtime.mutableIntStateOf(0)

    /** Cookie 抓取版本号：CookieLoginActivity 捕获成功后自增，
     *  设置页以它为 remember key 重读 prefs（跨 Activity 刷新输入框与状态徽章）。 */
    val cookieEpoch = androidx.compose.runtime.mutableIntStateOf(0)

    /** 种子色 → Compose Color；空 / 非法返回 null（用默认深蓝）。 */
    fun accentSeedColor(): androidx.compose.ui.graphics.Color? {
        if (accentSeed.isBlank()) return null
        return try {
            androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(accentSeed))
        } catch (e: Exception) { null }
    }

    @Volatile private var inited = false
    private val servicesStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    @Synchronized
    fun init(ctx: Context, startServices: Boolean = true) {
        if (inited) {
            if (startServices) startAppServices()
            return
        }
        appContext = ctx.applicationContext
        db = Db(appContext)
        prefs = Prefs(appContext)
        themeMode = prefs.themeMode
        accentSeed = prefs.accentSeed
        proxy = ProxyManager()
        tasks = TaskManager()
        runCatching { db.redactProxyLogs() }
        // mirror 退役迁移（root 直读改造：镜像路径条目改指原路径）+ 物化缓存清理
        scope.launch(Dispatchers.IO) {
            runCatching { tasks.migrateMirrorPaths() }
            runCatching { ContentAccess.sweep() }
            // Bug1 修复（2026-10-25）：外部目录此前只有手动同步入口，属主 App（Edqiu）
            // 新下载的文件永远不会自动入库——启动即对已登记目录做一次静默增量登记
            runCatching { tasks.autoSyncExternal() }
        }
        OptimizeWorker.schedule(appContext)
        // 远程图片（头像等）也走当前优选路由；磁盘缓存让重启后头像/封面免网络秒出
        imageLoader = coil.ImageLoader.Builder(appContext)
            .callFactory { request -> Net.client(proxy.currentRoute()).newCall(request) }
            .crossfade(true)
            .diskCache {
                coil.disk.DiskCache.Builder()
                    .directory(java.io.File(appContext.cacheDir, "image_cache"))
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            .build()
        // T8.8：后台预热内嵌 Python + yt-dlp（首次降级提取不再卡启动开销）
        scope.launch(Dispatchers.IO) { runCatching { YtDlp.warmup() } }
        inited = true
        if (startServices) startAppServices()
    }

    /** Start app-owned workers only from a user-facing Activity/share entry, never from WorkManager init. */
    @Synchronized
    fun startAppServices() {
        if (!inited || !servicesStarted.compareAndSet(false, true)) return
        tasks.start()
        proxy.start()
    }

    fun openUrl(url: String) {
        if (url.isBlank()) return
        runCatching {
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .let { appContext.startActivity(it) }
        }
    }
}

/** 轻量设置持久化。 */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** 加密存储：敏感凭据（登录态/Cookie/Clash 配置）写入 Keystore 主密钥保护的
     *  EncryptedSharedPreferences。该库已标记 @Deprecated，但功能正确，加抑制。 */
    @Suppress("DEPRECATION")
    private val secure: SharedPreferences? = try {
        val masterKey = MasterKey.Builder(ctx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            ctx,
            "settings_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (t: Throwable) {
        // Fail closed: never persist secrets in a plaintext fallback file.
        Log.e("Prefs", "加密存储不可用；敏感值仅在本进程内保留", t)
        null
    }

    private fun secret(key: String): String = runCatching { secure?.getString(key, "") ?: "" }
        .onFailure { Log.e("Prefs", "读取加密设置失败：$key", it) }
        .getOrDefault("")

    private fun putSecret(key: String, value: String) {
        val store = secure
        if (store == null) {
            Log.e("Prefs", "加密存储不可用，未持久化敏感设置：$key")
            return
        }
        runCatching { store.edit().putString(key, value).apply() }
            .onFailure { Log.e("Prefs", "写入加密设置失败，敏感值未写入明文：$key", it) }
    }

    var proxyMode: String
        get() = sp.getString("proxy_mode", "auto") ?: "auto"
        set(v) = sp.edit().putString("proxy_mode", v).apply()

    private var _manualProxy: String = secret("manual_proxy")
    var manualProxy: String
        get() = _manualProxy
        set(v) { _manualProxy = v; putSecret("manual_proxy", v) }

    var autoOptimize: Boolean
        get() = sp.getBoolean("auto_optimize", true)
        set(v) = sp.edit().putBoolean("auto_optimize", v).apply()

    /** 后台全量测速周期（分钟）。审计 P0：默认配置后台流量过大，由 10 分钟放宽到 30 分钟。 */
    var intervalMin: Int
        get() = sp.getInt("interval_min", 30)
        set(v) = sp.edit().putInt("interval_min", v.coerceIn(1, 120)).apply()

    var maxBskyPosts: Int
        get() = sp.getInt("max_bsky_posts", 60)
        set(v) = sp.edit().putInt("max_bsky_posts", v.coerceIn(10, 200)).apply()

    /** Instagram 会话 Cookie（至少含 sessionid=...），供移动 API 提取使用。
     *  内存缓存 + 加密存储双层；敏感凭据不落旧明文 sp。 */
    private var _igCookie: String = secret("ig_cookie")
    var igCookie: String
        get() = _igCookie
        set(v) { _igCookie = v; putSecret("ig_cookie", v) }

    /** 系统分享后自动开始下载（关闭则仅捕获进收件箱） */
    var shareAutoDownload: Boolean
        get() = sp.getBoolean("share_auto_download", true)
        set(v) = sp.edit().putBoolean("share_auto_download", v).apply()

    /** 底部胶囊通知：后台下载完成后在屏幕底部悬浮提示（需悬浮窗权限，无权限时退回系统通知） */
    var capsuleNotify: Boolean
        get() = sp.getBoolean("capsule_notify", true)
        set(v) = sp.edit().putBoolean("capsule_notify", v).apply()

    /** 共享同步目录：上次「同步其他目录」成功的外部目录，下次进页预填（增量共享引用） */
    var syncDir: String
        get() = sp.getString("sync_dir", "") ?: ""
        set(v) = sp.edit().putString("sync_dir", v).apply()

    /** Clash 配置导入原文（http/socks5 节点参与候选，随每次检测重建）。
     *  内存缓存 + 加密存储双层；敏感凭据不落旧明文 sp。 */
    private var _clashImport: String = secret("clash_import")
    var clashImport: String
        get() = _clashImport
        set(v) { _clashImport = v; putSecret("clash_import", v) }

    /** X / Twitter 登录 Cookie 双值：受限内容与主页解析用。
     *  内存缓存 + 加密存储双层；敏感凭据不落旧明文 sp。 */
    private var _twAuthToken: String = secret("tw_auth_token")
    var twAuthToken: String
        get() = _twAuthToken
        set(v) { _twAuthToken = v; putSecret("tw_auth_token", v) }

    private var _twCt0: String = secret("tw_ct0")
    var twCt0: String
        get() = _twCt0
        set(v) { _twCt0 = v; putSecret("tw_ct0", v) }

    /** 一次性迁移：旧明文凭据只在加密后持久化；Keystore 不可用时仅保留内存值并清除旧明文。 */
    init {
        val legacyFallback = ctx.getSharedPreferences("settings_secure_fb", Context.MODE_PRIVATE)
        val keys = listOf("tw_auth_token", "tw_ct0", "ig_cookie", "clash_import", "manual_proxy")
        for (k in keys) {
            val store = secure
            val current = runCatching { store?.getString(k, "") }.getOrNull().orEmpty()
            if (current.isBlank()) {
                val legacyValue = runCatching { legacyFallback.getString(k, "") }.getOrNull().orEmpty()
                    .ifBlank { runCatching { sp.getString(k, "") }.getOrNull().orEmpty() }
                if (legacyValue.isNotBlank()) {
                    when (k) {
                        "tw_auth_token" -> _twAuthToken = legacyValue
                        "tw_ct0" -> _twCt0 = legacyValue
                        "ig_cookie" -> _igCookie = legacyValue
                        "clash_import" -> _clashImport = legacyValue
                        "manual_proxy" -> _manualProxy = legacyValue
                    }
                    putSecret(k, legacyValue)
                }
            }
            // Remove any older plaintext fallback/ordinary values after migration or fail-closed load.
            legacyFallback.edit().remove(k).apply()
            sp.edit().remove(k).apply()
        }
    }

    /** 主题模式："system" / "light" / "dark" */
    var themeMode: String
        get() = sp.getString("theme_mode", "system") ?: "system"
        set(v) = sp.edit().putString("theme_mode", v).apply()

    /** 自定义主题种子色 "#RRGGBB"；"" = 默认深蓝。莫奈取色开启时不生效。 */
    var accentSeed: String
        get() = sp.getString("accent_seed", "") ?: ""
        set(v) = sp.edit().putString("accent_seed", v).apply()

    /** 素材库时间视图排序基准："downloaded"=下载时间 / "posted"=发帖时间 */
    var librarySort: String
        get() = sp.getString("library_sort", "downloaded") ?: "downloaded"
        set(v) = sp.edit().putString("library_sort", v).apply()

    /** X Cookie 拼接为请求头（两个值都有才算配置好） */
    fun twCookieHeader(): String =
        if (twAuthToken.isNotBlank() && twCt0.isNotBlank())
            "auth_token=${twAuthToken.trim()}; ct0=${twCt0.trim()}" else ""
}

/** 简单 HTTP 辅助：绑定某条网络路由。 */
class Http(val route: String?) {
    val client: OkHttpClient = Net.client(route)

    /** 流式读取响应体并限制上限（默认调用方给 32MB）；超限抛 ExtractError，
     *  防止无界 body.string() 吃爆内存。 */
    private fun readLimited(body: okhttp3.ResponseBody, maxBytes: Long): String {
        val src = body.source()
        val out = okio.Buffer()
        var total = 0L
        while (true) {
            val n = src.read(out, 8192L)
            if (n == -1L) break
            total += n
            if (total > maxBytes) throw ExtractError("响应体超过上限")
        }
        return out.readUtf8()
    }

    private fun requestClient(headers: Map<String, String>): OkHttpClient =
        if (headers.keys.any { it.equals("Cookie", ignoreCase = true) })
            client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        else client

    fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject {
        val b = okhttp3.Request.Builder().url(url).header("User-Agent", UA).get()
        headers.forEach { (k, v) -> b.header(k, v) }
        requestClient(headers).newCall(b.build()).execute().use { resp ->
            val body = resp.body ?: throw ExtractError("HTTP ${resp.code}: 空响应")
            val text = readLimited(body, 8L * 1024 * 1024)
            if (!resp.isSuccessful) throw ExtractError("HTTP ${resp.code}")
            return JSONObject(text)
        }
    }

    private fun isNonPublicAddress(address: java.net.InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return true
        val bytes = address.address.map { it.toInt() and 0xff }
        if (address is java.net.Inet6Address && bytes.firstOrNull()?.let { it and 0xfe == 0xfc } == true)
            return true // IPv6 unique-local fc00::/7
        if (bytes.size == 4) {
            val a = bytes[0]; val b = bytes[1]
            if (a == 0 || a >= 224 || (a == 100 && b in 64..127) ||
                (a == 192 && b == 0) || (a == 198 && b in 18..19)) return true
        }
        return false
    }

    /** Fetch a user-provided public HTTPS subscription directly (no proxy DNS), with pinned DNS and caps. */
    fun getPublicHttpsText(rawUrl: String, maxBytes: Long = 1_048_576L): String {
        var uri = runCatching { java.net.URI(rawUrl.trim()) }.getOrElse {
            throw ExtractError("订阅 URL 无效")
        }
        repeat(4) { redirectIndex ->
            if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.host.isNullOrBlank())
                throw ExtractError("仅支持不含账号信息的 HTTPS 公网订阅链接")
            val host = uri.host.lowercase().trimEnd('.')
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local"))
                throw ExtractError("不允许访问本地订阅地址")
            val resolved = try { java.net.InetAddress.getAllByName(host).toList() }
                catch (_: Exception) { throw ExtractError("订阅域名解析失败") }
            if (resolved.isEmpty() || resolved.any { isNonPublicAddress(it) })
                throw ExtractError("订阅地址解析到非公网 IP，已拒绝请求")

            val pinnedDns = object : okhttp3.Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> =
                    if (hostname.equals(host, ignoreCase = true)) resolved else okhttp3.Dns.SYSTEM.lookup(hostname)
            }
            // Use explicit direct routing so the destination IP policy cannot be bypassed by a proxy resolving hostnames remotely.
            val safeClient = Net.client(null).newBuilder().dns(pinnedDns)
                .followRedirects(false).followSslRedirects(false)
                .callTimeout(15, TimeUnit.SECONDS).build()
            val request = okhttp3.Request.Builder().url(uri.toString())
                .header("User-Agent", UA).header("Accept", "text/plain, application/yaml, */*").get().build()
            safeClient.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    if (redirectIndex == 3) throw ExtractError("订阅重定向次数过多")
                    val location = response.header("Location") ?: throw ExtractError("订阅重定向缺少目标地址")
                    val next = uri.resolve(location)
                    if (!next.scheme.equals("https", true)) throw ExtractError("订阅不允许降级到 HTTP")
                    uri = next
                } else {
                    val body = response.body ?: throw ExtractError("订阅响应为空")
                    if (!response.isSuccessful) throw ExtractError("订阅 HTTP ${response.code}")
                    return readLimited(body, maxBytes)
                }
            }
        }
        throw ExtractError("订阅请求失败")
    }

    fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = 32L * 1024 * 1024,
    ): String {
        val b = okhttp3.Request.Builder().url(url).header("User-Agent", UA).get()
        headers.forEach { (k, v) -> b.header(k, v) }
        requestClient(headers).newCall(b.build()).execute().use { resp ->
            val body = resp.body ?: return ""
            val text = readLimited(body, maxBytes)
            if (!resp.isSuccessful) throw ExtractError("HTTP ${resp.code}")
            return text
        }
    }

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
    }
}

/** OkHttp 客户端工厂：按路由构建并缓存复用（连接池/TLS 会话跨请求共享——
 *  Coil callFactory 每张图都来取 client，不缓存则每张图都新建 OkHttpClient 全握手，头像加载巨慢）。
 *  路由统一经 ProxyUrl 解析，支持 HTTP/SOCKS5、HTTP 代理认证、IPv6 方括号与缺省端口。 */
object Net {
    private val clients = java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()

    fun client(route: String?): OkHttpClient =
        clients.getOrPut(route ?: "direct") {
            val b = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(35, TimeUnit.SECONDS)
            val p = if (route == null) null else
                ProxyUrl.parse(route) ?: throw IllegalArgumentException("代理地址格式无效")
            if (p == null) {
                // Null route means explicitly direct; never inherit the device ProxySelector.
                b.proxy(Proxy.NO_PROXY)
            } else {
                b.proxy(Proxy(
                    if (p.isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                    InetSocketAddress(p.host, p.port)))
                // HTTP proxy authentication is supported via 407 challenge. Java Proxy has no SOCKS5 auth.
                if (p.user.isNotBlank() && !p.isSocks) {
                    val cred = okhttp3.Credentials.basic(p.user, p.pass)
                    b.proxyAuthenticator { _, resp ->
                        if (resp.request.header("Proxy-Authorization") != null) null
                        else resp.request.newBuilder()
                            .header("Proxy-Authorization", cred).build()
                    }
                }
            }
            b.build()
        }

    /** 经路由请求一个 204 端点，返回毫秒延迟；失败返回 null。 */
    fun probe(route: String?, url: String, timeoutSec: Long): Double? {
        val client = client(route).newBuilder()
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .callTimeout(timeoutSec + 1, TimeUnit.SECONDS)
            .build()
        val req = okhttp3.Request.Builder().url(url)
            .header("User-Agent", Http.UA).get().build()
        val t0 = System.nanoTime()
        return try {
            client.newCall(req).execute().use { resp ->
                resp.body?.close()
                if (resp.code == 204) (System.nanoTime() - t0) / 1e6 else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 经路由测吞吐（限时截断），返回 Mbps。
     *  主测速源 speed.cloudflare.com 在部分网络下被间歇性阻断时，改用 HTTPS 备用源重测，
     *  不为测速放宽应用明文流量策略。 */
    fun throughput(route: String?, budgetMs: Long = 5000L): Double {
        val primary = downloadThru(route, "https://speed.cloudflare.com/__down?bytes=10485760", budgetMs)
        if (primary > 0) return primary
        return downloadThru(route, "https://proof.ovh.net/files/10Mb.dat", budgetMs)
    }

    private fun downloadThru(route: String?, url: String, budgetMs: Long): Double {
        val client = client(route).newBuilder()
            .callTimeout(budgetMs + 2_000L, TimeUnit.MILLISECONDS)
            .build()
        val req = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", Http.UA).get().build()
        val t0 = System.currentTimeMillis()
        var got = 0L
        return try {
            client.newCall(req).execute().use { resp ->
                val src = resp.body?.byteStream() ?: return 0.0
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    got += n
                    if (System.currentTimeMillis() - t0 > budgetMs) break
                }
                src.close()
                val dt = (System.currentTimeMillis() - t0) / 1000.0
                if (dt > 0.2) got / dt / 1e6 else 0.0
            }
        } catch (e: Exception) {
            0.0
        }
    }
}

// ---------------- 展示辅助 ----------------

fun platName(p: String): String = when (p) {
    "twitter" -> "X"
    "instagram" -> "Instagram"
    "bluesky" -> "Bluesky"
    else -> "其他"
}

fun fmtBytes(n: Long): String = when {
    n >= (1L shl 30) -> String.format(Locale.US, "%.2f GB", n.toDouble() / (1L shl 30))
    n >= (1L shl 20) -> String.format(Locale.US, "%.1f MB", n.toDouble() / (1L shl 20))
    n >= (1L shl 10) -> "${n / (1L shl 10)} KB"
    else -> "$n B"
}

fun fmtSpeed(bps: Double): String = fmtBytes(bps.toLong()) + "/s"

/**
 * 收件箱预览图专用缩略 URL：X 图片 CDN（pbs.twimg.com）把 name=orig/large/4096x4096
 * 归一为 name=small（≈680px）。收件箱预览框只有 72dp，拿原图（动辄数 MB）经代理拉取
 * 极易超时失败 → 预览呈现为空白方块（2026-10-15 修复）。
 * 写入（TaskManager.fetchMeta）与渲染（DownloadScreen.InboxCard）两处都过一遍：
 * 前者保证新数据落库即小图，后者救回库里已存的旧原图 URL。
 * 仅影响收件箱预览；下载链路仍用 MediaRef.url 原图，画质不受影响。
 */
fun previewThumbUrl(raw: String): String {
    if (raw.isBlank() || !raw.contains("pbs.twimg.com")) return raw
    val path = raw.substringBefore('?')
    val query = raw.substringAfter('?', "")
    // 已经是指定小尺寸变体，或路径自带扩展名（视频缩略图 ext_tw_video_thumb/.../x.jpg）→ 原样返回
    if (Regex("(?:^|&)name=(small|medium|360x360)").containsMatchIn(query)) return raw
    if (Regex("\\.[A-Za-z0-9]{2,5}$").containsMatchIn(path)) return raw
    val fmt = Regex("(?:^|&)format=([A-Za-z0-9]+)").find(query)?.groupValues?.get(1) ?: "jpg"
    return "$path?format=$fmt&name=small"
}

/** 统一时间显示（中文日期 + 时刻，转为本地时区）：
 *  今天 HH:mm / 昨天 HH:mm / M月d日 HH:mm / yyyy年M月d日 HH:mm。无法解析时原样返回；空串返回「—」。 */
fun fmtIso(iso: String): String {
    if (iso.isBlank()) return "—"
    val dt: LocalDateTime = runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDateTime()
    }.recoverCatching {
        LocalDateTime.parse(iso.trim().replace(" ", "T").substring(0, 19))
    }.getOrNull() ?: return iso.trim()
    val today = LocalDate.now()
    val d = dt.toLocalDate()
    val hm = dt.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when {
        d == today -> "今天 $hm"
        d == today.minusDays(1) -> "昨天 $hm"
        d.year == today.year -> dt.format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
        else -> dt.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"))
    }
}
