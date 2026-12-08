package com.ep.donwnloader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException

/** 收件箱捕获结果：新增数 / 重复数 / 新增条目 id（数据类以便按需解构）。 */
data class CaptureResult(val added: Int, val dup: Int, val newIds: List<Long>, val omitted: Int = 0)

/** 任务完成脉冲：有新素材入库时置值，驱动下载页「查看素材」跳转胶囊。 */
data class DonePulse(val taskId: Long, val doneFiles: Int)

/** 同一目标文件正被其他任务下载时抛出；上层捕获后只跳过、不删对方正在写的 dest。 */
class DestBusyException(msg: String) : Exception(msg)

/** 下载任务引擎：收件箱捕获 + 队列 + 路由回退 + 去重入库。 */
class TaskManager {
    val tasks = MutableStateFlow<List<TaskItem>>(emptyList())
    var taskStatusCounts by androidx.compose.runtime.mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var tasksHasMore by androidx.compose.runtime.mutableStateOf(false)
        private set
    private var taskLimit = 80
    private var lastTaskCountRefreshMs = 0L
    val inbox = MutableStateFlow<List<InboxItem>>(emptyList())
    var inboxStatusCounts by androidx.compose.runtime.mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var inboxHasMore by androidx.compose.runtime.mutableStateOf(false)
        private set
    private var inboxLimit = 300
    val toast = MutableStateFlow<String?>(null)
    val donePulse = MutableStateFlow<DonePulse?>(null)
    /** 值得上灵动岛（长下载）的任务 id 集合：含视频 或 文件数 ≥ 2。
     *  只增不减（内存态，重启清空），供 DownloadService 决定是否请求 promoted 灵动岛展示。 */
    val heavyTasks = MutableStateFlow<Set<Long>>(emptySet())

    private val queue = Channel<Long>(Channel.UNLIMITED)
    private val downloadAllRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val cancelFlags = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()
    private val activeCalls = java.util.concurrent.ConcurrentHashMap<Long, Call>()
    private val activeRuns = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val deletionRequested = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val fails = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private val taskLifecycleLocks = Array(64) { Any() }
    private val taskAdmissionLock = Any()
    private val mediaLocks = Array(64) { Mutex() }

    private fun taskLifecycleLock(id: Long): Any =
        taskLifecycleLocks[((id xor (id ushr 32)).toInt() and (taskLifecycleLocks.size - 1))]

    private fun mediaLock(postRowId: Long, mediaIndex: Int): Mutex {
        val hash = postRowId.hashCode() * 31 + mediaIndex
        return mediaLocks[(hash and Int.MAX_VALUE) % mediaLocks.size]
    }

    fun start() {
        // 使用事务恢复任务与收件箱状态；旧的 queued 任务也不能在重启后误继续执行。
        Store.db.recoverInterruptedTasks()
        repeat(2) { Store.scope.launch(Dispatchers.IO) { worker() } }
        refresh()
        refreshInbox()
        // 视频封面补齐：历史视频缺 thumb_path 的批量补生成（fd 抽帧，成功回写 DB）
        Store.scope.launch(Dispatchers.IO) { VideoThumbs.backfillMissing() }
        // 存量巡检：头像变体升级（零网络）→ 导入时间戳修正（零网络）→ hash 本地补算（零网络）→ 作者资料联网回填（限速幂等，失败下轮重试）
        Store.scope.launch(Dispatchers.IO) {
            runCatching { Store.db.upgradeAvatarVariants() }
            runCatching { if (fixImportedTimestamps()) Store.mediaVersion++ }
            runCatching { if (backfillPostDates()) Store.mediaVersion++ }
            runCatching { backfillHashes() }
            runCatching { backfillAuthorUids() }
        }
    }

    fun refresh() {
        tasks.value = Store.db.listTasks(limit = taskLimit)
        val now = System.currentTimeMillis()
        if (taskStatusCounts.isEmpty() || now - lastTaskCountRefreshMs >= 1_500L) {
            taskStatusCounts = Store.db.taskStatusCounts()
            lastTaskCountRefreshMs = now
        }
        // Avoid running the grouped count query on every per-file progress refresh.
        tasksHasMore = tasks.value.size == taskLimit || taskStatusCounts.values.sum() > tasks.value.size
    }

    fun loadMoreTasks() {
        if (!tasksHasMore) return
        taskLimit += 80
        refresh()
    }

    fun refreshInbox() {
        inbox.value = Store.db.listInbox(limit = inboxLimit)
        inboxHasMore = Store.db.inboxCount() > inbox.value.size
        inboxStatusCounts = listOf("captured", "downloading", "downloaded", "failed")
            .associateWith { Store.db.inboxCount(it) }
    }

    fun loadMoreInbox() {
        if (!inboxHasMore) return
        inboxLimit += 300
        refreshInbox()
    }

    // ---------- 收件箱：捕获 → 元数据 → 批量下载 ----------

    /** 捕获链接进收件箱（不直接下载）。返回 (新增数, 重复数, 新增条目 id)。 */
    fun capture(urls: List<String>): CaptureResult {
        var added = 0
        var dup = 0
        val newIds = mutableListOf<Long>()
        val candidates = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val selected = candidates.take(MAX_SHARE_LINKS)
        val omitted = (candidates.size - selected.size).coerceAtLeast(0)
        for (url in selected) {
            if (url.isEmpty()) continue
            val det = Extractors.detect(url) ?: continue
            val canonicalUrl = det.canonical
            if (!Store.db.inboxUrlExists(canonicalUrl) && Store.db.inboxCount() >= MAX_INBOX_ITEMS) {
                toast.value = "收件箱已达到 $MAX_INBOX_ITEMS 条上限，请清理后再添加"
                break
            }
            val id = Store.db.captureInboxIfAbsent(canonicalUrl, det.platform, det.kind)
            if (id == null) { dup++; continue }
            newIds.add(id)
            added++
            Store.scope.launch(Dispatchers.IO) { fetchMeta(id, canonicalUrl) }
        }
        refreshInbox()
        return CaptureResult(added, dup, newIds, omitted)
    }

    /** 系统分享入口：X / Instagram / Bluesky 分享过来的文本 → 提取链接 → 捕获（可自动下载）。 */
    suspend fun handleSharePayload(texts: List<String>, extractedLinks: List<String>? = null): Boolean {
        val links = extractedLinks ?: run {
            val found = mutableListOf<String>()
            for (text in texts.take(50)) {
                found.addAll(ShareIn.extractLinks(text))
                if (found.size >= 20) break
            }
            found
        }
        val uniqueLinks = links.distinct().take(20)
        if (uniqueLinks.isEmpty()) {
            // 没有可识别链接：退回旧行为，把文本填进下载页输入框由用户处理。
            texts.firstOrNull { it.isNotBlank() }?.let { Store.pendingShare = it }
            return false
        }
        val r = capture(uniqueLinks)
        val auto = Store.prefs.shareAutoDownload
        if (auto && r.newIds.isNotEmpty()) downloadInbox(r.newIds)
        val dupNote = if (r.dup > 0) "，${r.dup} 条重复跳过" else ""
        val limitNote = if (r.omitted > 0) "，另有 ${r.omitted} 条超出单批次上限" else ""
        toast.value = when {
            r.added == 0 && r.dup > 0 -> "分享的链接已在收件箱" + (if (auto) "" else "，可点「下载」") + limitNote
            r.added > 0 && auto -> "已接收分享：${r.added} 条开始下载$dupNote$limitNote"
            r.added > 0 -> "已捕获 ${r.added} 条到收件箱$dupNote$limitNote"
            else -> null
        }
        return true
    }

    /** 尽力拉取作者/文案等元数据（失败保持 captured，不阻塞）。 */
    private fun fetchMeta(id: Long, url: String) {
        try {
            val route = Store.proxy.currentRoute() ?: Store.proxy.alternateRoute()
            var plan = Extractors.plan(url, Http(route), Store.prefs.maxBskyPosts, Store.prefs.igCookie)
            // 原生元数据接口失效/限流（fxtwitter、IG 移动 API 等）返回空时，降级走 yt-dlp 提取，
            // 保住收件箱预览封面与作者头像（下载链路本就依赖 yt-dlp，成功率更高）
            if (plan.posts.isEmpty()) {
                YtDlp.fallbackPlan(url)?.takeIf { it.posts.isNotEmpty() }?.let { plan = it }
            }
            val first = plan.posts.firstOrNull() ?: return
            if (plan.error != null) return
            // 收件箱预览图：优先照片，视频取封面缩图（无缩图则留空显示占位）
            val m0 = first.media.firstOrNull { it.type == "photo" } ?: first.media.firstOrNull()
            val preview = previewThumbUrl(m0?.let {
                if (it.type == "photo") it.thumbUrl.ifBlank { it.url } else it.thumbUrl
            } ?: "")
            Store.db.updateInboxMeta(
                id, plan.platform, plan.kind,
                first.author.handle, first.author.name,
                first.author.avatarUrl, first.text,
                plan.posts.sumOf { it.media.size }, preview)
            refreshInbox()
        } catch (t: Exception) {
            android.util.Log.w("TaskManager", "fetchMeta 失败：$url (${t.message})")
        }
    }

    /** 本进程内已补拉过预览的收件箱 id（避免永久失败的条目每次进页都重试）。 */
    private val inboxMetaRetried = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val inboxPreviewRetried = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /**
     * 收件箱预览补齐（进下载页时调用，幂等）：对预览为空且非下载中的条目重拉一次元数据。
     * 背景：旧版 fetchMeta 失败后无重试，且 updateInboxMeta 的 CASE 只在非空时覆盖 →
     * 首次拉取失败（代理抖动 / 平台限流）的条目预览会永久空白。
     * 每个条目在本进程内只补拉一次，避免对已删除/不可见的链接反复请求。
     */
    fun backfillInboxMeta() {
        val targets = Store.db.listInbox()
            .filter { it.previewUrl.isBlank() && it.status != "downloading" }
            .filter { inboxMetaRetried.add(it.id) }
        if (targets.isEmpty()) return
        targets.forEach { item -> Store.scope.launch(Dispatchers.IO) { fetchMeta(item.id, item.url) } }
    }

    /** 收件箱预览加载失败后的重取（UI onError 触发，每进程每条目一次）：
     *  原帖仍在线时平台会返回新的 CDN 链接（旧链接可能过期/被限流），重取后预览自动恢复；
     *  原帖已删除则 fetchMeta 拿不到媒体，预览保持原状，UI 退回 ▦ 占位。 */
    fun revalidateInboxPreview(id: Long) {
        if (!inboxPreviewRetried.add(id)) return
        val item = Store.db.inboxItem(id) ?: return
        Store.scope.launch(Dispatchers.IO) { fetchMeta(item.id, item.url) }
    }

    /** 全库下载待处理收件箱项；超过并发准入上限时等待槽位释放后继续分批提交。 */
    fun downloadAllPendingInbox() {
        if (!downloadAllRunning.compareAndSet(false, true)) {
            toast.value = "正在提交全部待下载链接"
            return
        }
        Store.scope.launch(Dispatchers.IO) {
            try {
                var remaining = Store.db.listInboxIds(listOf("captured", "failed"))
                if (remaining.isEmpty()) {
                    toast.value = "没有待下载或失败的链接"
                    return@launch
                }
                val originalCount = remaining.size
                var startedTotal = 0
                var stalledBatches = 0
                while (remaining.isNotEmpty()) {
                    // Drop entries removed or processed elsewhere while this background batch was waiting.
                    remaining = remaining.filter { id ->
                        Store.db.inboxItem(id)?.status in setOf("captured", "failed")
                    }
                    if (remaining.isEmpty()) break
                    val available = (MAX_ACTIVE_TASKS - Store.db.activeTaskCount()).coerceAtLeast(0)
                    if (available == 0) {
                        kotlinx.coroutines.delay(1_000)
                        continue
                    }
                    val batch = remaining.take(available)
                    val started = downloadInbox(batch, notifyQueueFull = false)
                    if (started.isEmpty()) {
                        stalledBatches++
                        if (stalledBatches >= 5) break
                        kotlinx.coroutines.delay(1_000)
                    } else {
                        stalledBatches = 0
                        val startedSet = started.toHashSet()
                        remaining = remaining.filterNot { it in startedSet }
                        startedTotal += started.size
                    }
                }
                if (remaining.isNotEmpty()) {
                    val message = "任务暂时无法全部提交：已加入 $startedTotal 项，剩余 ${remaining.size} 项仍在收件箱"
                    toast.value = message
                } else if (startedTotal > 0) toast.value = "已加入下载队列 $startedTotal 项"
                else toast.value = if (originalCount > 0) "待下载链接已被其他操作处理" else "没有待下载链接"
            } finally {
                downloadAllRunning.set(false)
            }
        }
    }

    /** 批量下载收件箱项，返回本次实际加入任务队列的 Inbox ID。 */
    fun downloadInbox(ids: List<Long>, notifyQueueFull: Boolean = true): List<Long> {
        var started = 0
        val startedIds = mutableListOf<Long>()
        var queueFull = false
        synchronized(taskAdmissionLock) {
            for (id in ids.distinct()) {
                if (Store.db.activeTaskCount() >= MAX_ACTIVE_TASKS) { queueFull = true; break }
                val item = Store.db.inboxItem(id) ?: continue
                if (item.status == "downloading") continue
                val tid = Store.db.insertTask(item.url, item.platform, item.kind)
                if (tid <= 0L) continue
                Store.db.updateInboxStatus(id, "downloading", "", tid)
                cancelFlags[tid] = false
                queue.trySend(tid)
                started++
                startedIds.add(id)
            }
        }
        refreshInbox()
        refresh()
        if (queueFull && notifyQueueFull) toast.value = "任务队列已满：本次已加入 $started 项（最多 $MAX_ACTIVE_TASKS 个活动任务），其余仍在收件箱，可稍后继续"
        if (started > 0) ensureDownloadService(Store.appContext)
        return startedIds
    }

    fun removeInbox(id: Long) {
        Store.db.removeInbox(id)
        refreshInbox()
    }

    /** 旧接口保留：直接批量创建任务（重试等内部使用 inbox 无关路径）。 */
    fun enqueue(url: String, platform: String, kind: String): Long {
        val id = synchronized(taskAdmissionLock) {
            if (Store.db.activeTaskCount() >= MAX_ACTIVE_TASKS) null
            else Store.db.insertTask(url, platform, kind)
        }
        if (id == null || id <= 0L) {
            toast.value = "任务队列已满（最多 $MAX_ACTIVE_TASKS 个），请稍后继续"
            return -1L
        }
        cancelFlags[id] = false
        queue.trySend(id)
        refresh()
        ensureDownloadService(Store.appContext)
        return id
    }

    // ---------- 任务 ----------

    fun cancel(id: Long) {
        synchronized(taskLifecycleLock(id)) {
            val task = Store.db.getTask(id) ?: return
            when (task.status) {
                "queued" -> {
                    if (Store.db.cancelQueuedTask(id)) {
                        cancelFlags.remove(id)
                    } else {
                        // Worker may have claimed the row after the initial read.
                        Store.db.getTask(id)?.let { latest ->
                            if (latest.status == "running" || latest.status == "canceling")
                                requestRunningCancelLocked(id, latest.status)
                        }
                    }
                }
                "running", "canceling" -> requestRunningCancelLocked(id, task.status)
            }
        }
        refresh()
        refreshInbox()
    }

    private fun requestRunningCancelLocked(id: Long, status: String) {
        if (status == "running") Store.db.markTaskCanceling(id)
        cancelFlags[id] = true
        activeCalls[id]?.cancel()
    }

    /** System-imposed dataSync FGS timeout: cooperatively cancel all queued/running requests. */
    fun cancelActiveTasksForServiceTimeout() {
        Store.db.runningTaskIds().forEach { cancel(it) }
        refresh()
        refreshInbox()
    }

    fun retry(id: Long) {
        var queued = false
        var queueFull = false
        synchronized(taskLifecycleLock(id)) {
            val task = Store.db.getTask(id) ?: return
            if (activeRuns.contains(id) || deletionRequested.contains(id)) return
            // partial（部分完成）必须可重试：失败文件要能补下。
            if (task.status !in listOf("error", "done", "partial", "canceled")) return
            synchronized(taskAdmissionLock) {
                if (Store.db.activeTaskCount() >= MAX_ACTIVE_TASKS) {
                    queueFull = true
                    return@synchronized
                }
                Store.db.updateTask(id, "status" to "queued", "error" to "", "message" to "",
                    "total_files" to 0, "done_files" to 0, "skipped" to 0, "bytes" to 0,
                    "finished_at" to "")
                cancelFlags[id] = false
                Store.db.inboxByTask(id)?.let { Store.db.updateInboxStatus(it.id, "downloading", "", id) }
                queue.trySend(id)
                queued = true
            }
        }
        refresh()
        refreshInbox()
        if (queueFull) toast.value = "任务队列已满（最多 $MAX_ACTIVE_TASKS 个），请稍后继续"
        if (queued) ensureDownloadService(Store.appContext)
    }

    fun delete(id: Long) {
        var deletedNow = false
        synchronized(taskLifecycleLock(id)) {
            val task = Store.db.getTask(id) ?: return
            if (activeRuns.contains(id) || task.status == "running" || task.status == "canceling") {
                // Keep the row until run() has committed its terminal outcome and inbox state.
                deletionRequested.add(id)
                if (task.status == "running") Store.db.markTaskCanceling(id)
                cancelFlags[id] = true
                activeCalls[id]?.cancel()
            } else {
                deletionRequested.remove(id)
                cancelFlags.remove(id)
                Store.db.deleteTaskAndMedia(id)
                deletedNow = true
            }
        }
        refresh()
        refreshInbox()
        if (deletedNow) Store.mediaVersion++
    }

    private suspend fun worker() {
        for (id in queue) {
            val task = synchronized(taskLifecycleLock(id)) {
                if (!Store.db.claimQueuedTask(id)) null
                else {
                    activeRuns.add(id)
                    Store.db.getTask(id)
                }
            } ?: continue
            run(id, task.url)
        }
    }

    private fun canceled(id: Long) = cancelFlags[id] == true

    /** Final status update shares the lifecycle lock with cancel/delete and is conditional in Db. */
    private fun finishTaskOutcome(id: Long, status: String, error: String, message: String): String? =
        synchronized(taskLifecycleLock(id)) {
            val current = Store.db.getTask(id) ?: return@synchronized null
            if (canceled(id) || current.status == "canceling") {
                Store.db.finishTask(id, "canceled", "", "")
            } else if (!Store.db.finishTask(id, status, error, message)) {
                val latest = Store.db.getTask(id)
                if (canceled(id) || latest?.status == "canceling")
                    Store.db.finishTask(id, "canceled", "", "")
            }
            Store.db.getTask(id)?.status
        }

    private suspend fun run(id: Long, url: String) {
        fails[id] = 0
        refresh()
        try {
            if (canceled(id)) throw InterruptedException()
            val route = Store.proxy.currentRoute()
            val alt = Store.proxy.alternateRoute()
            // 提取（主路由失败自动换备用）
            var plan = withContext(Dispatchers.IO) {
                val primary = try {
                    Extractors.plan(url, Http(route), Store.prefs.maxBskyPosts, Store.prefs.igCookie)
                } catch (e: Exception) {
                    if (alt == null) throw e
                    Plan("", "", error = e.message ?: "主路由提取失败")
                }
                if (primary.error != null && alt != null) {
                    val backup = runCatching {
                        Extractors.plan(url, Http(alt), Store.prefs.maxBskyPosts, Store.prefs.igCookie)
                    }.getOrNull()
                    if (backup != null && (backup.error == null || backup.posts.isNotEmpty())) backup else primary
                } else primary
            }
            if (canceled(id)) throw InterruptedException()
            // T8.8 降级：原生提取失败 → 内嵌 yt-dlp（X 受限内容/主页、Instagram）
            if (plan.error != null) {
                Store.db.updateTask(id, "message" to "原生提取失败，改用内置 yt-dlp…")
                refresh()
                val fb = withContext(Dispatchers.IO) { YtDlp.fallbackPlan(url) }
                if (canceled(id)) throw InterruptedException()
                if (fb != null && fb.error == null && fb.posts.isNotEmpty()) {
                    plan = fb.copy(note = "内置 yt-dlp 提取")
                } else {
                    val detail = fb?.error?.let { "（yt-dlp: $it）" } ?: ""
                    throw Exception(plan.error + detail)
                }
            }
            if (plan.error != null) throw Exception(plan.error)
            val total = plan.posts.sumOf { it.media.size }
            Store.db.updateTask(id, "total_files" to total, "platform" to plan.platform,
                "kind" to plan.kind, "message" to plan.note)
            // 长下载判定：含视频或多文件 → 值得上灵动岛实时展示；纯小图秒下完走轻量反馈
            val hasVideo = plan.posts.any { p -> p.media.any { it.type == "video" } }
            if (hasVideo || total >= 2) heavyTasks.value = heavyTasks.value + id
            refresh()
            for (post in plan.posts) {
                if (canceled(id)) throw InterruptedException()
                downloadPost(id, post, route, alt)
            }
            if (canceled(id) || Store.db.taskStatus(id) == "canceling") throw InterruptedException()
            val task = Store.db.getTask(id) ?: return
            val failed = fails[id] ?: 0
            if (task.doneFiles > 0 || task.skipped > 0) {
                var message = "完成：下载 ${task.doneFiles} 个文件"
                if (task.skipped > 0) message += "，跳过重复 ${task.skipped}"
                if (failed > 0) message += "，失败 $failed"
                if (task.message.isNotBlank()) message += "（${task.message}）"
                val finalStatus = finishTaskOutcome(id, if (failed > 0) "partial" else "done", "", message)
                if (finalStatus in listOf("done", "partial") && task.doneFiles > 0)
                    toast.value = "任务完成：${task.doneFiles} 个文件"
            } else {
                finishTaskOutcome(id, "error",
                    if (failed > 0) "$failed 个文件下载失败" else task.message.ifBlank { "没有下载到任何媒体" },
                    task.message)
            }
        } catch (e: InterruptedException) {
            finishTaskOutcome(id, "canceled", "", "")
        } catch (e: Exception) {
            val task = Store.db.getTask(id)
            if (canceled(id) || task?.status == "canceling") {
                finishTaskOutcome(id, "canceled", "", "")
            } else {
                finishTaskOutcome(id, "error", e.message ?: e.toString(), task?.message ?: "")
            }
        } finally {
            var deleted = false
            synchronized(taskLifecycleLock(id)) {
                val task = Store.db.getTask(id)
                if (task != null) {
                    Store.db.inboxByTask(id)?.let { item ->
                        val inboxStatus = when (task.status) {
                            "done", "partial" -> "downloaded"
                            "canceled" -> "captured"
                            else -> "failed"
                        }
                        val inboxError = if (inboxStatus == "captured") "" else task.error.ifBlank { task.message }
                        Store.db.updateInboxStatus(item.id, inboxStatus, inboxError, id)
                    }
                    runCatching { NotifyHub.onTaskFinished(Store.appContext, task) }
                    if (task.doneFiles > 0) pulseDone(task)
                }
                if (deletionRequested.remove(id)) {
                    Store.db.deleteTaskAndMedia(id)
                    deleted = true
                }
                fails.remove(id)
                cancelFlags.remove(id)
                routeMemory.remove(id)
                activeRuns.remove(id)
            }
            refresh()
            refreshInbox()
            if (deleted) Store.mediaVersion++
        }
    }

    /** 任务有新素材入库 → 置「查看素材」脉冲；点击消费或 10s 后自动消失。 */
    private fun pulseDone(t: TaskItem) {
        donePulse.value = DonePulse(t.id, t.doneFiles)
        Store.scope.launch {
            kotlinx.coroutines.delay(10_000)
            if (donePulse.value?.taskId == t.id) donePulse.value = null
        }
    }

    /**
     * 下载入库主链路。每个帖子/媒体索引从 mediaCheck 一直串行到 hash 与 DB 提交，
     * 防止同一 post/index 被并发任务重复下载或竞态删除。
     */
    private suspend fun downloadPost(id: Long, post: PostMeta, route: String?, alt: String?) {
        val authorId = Store.db.upsertAuthor(
            post.platform, post.author.handle, post.author.name,
            post.author.avatarUrl, post.author.profileUrl, post.author.uid)
        val prow = Store.db.upsertPost(
            post.platform, post.postId, post.postUrl, authorId, post.createdAt, post.text)
        // Legacy post-level marker remains for compatibility with older migrations/data.
        Store.db.attachPostToTask(prow, id)
        for (media in post.media) {
            val mutex = mediaLock(prow, media.index)
            mutex.lock()
            try {
                if (canceled(id)) throw InterruptedException()
                processMedia(id, prow, post, media, route, alt)
            } finally {
                mutex.unlock()
            }
        }
    }

    private suspend fun processMedia(
        id: Long, postRowId: Long, post: PostMeta, media: MediaRef, route: String?, alt: String?,
    ) {
        // ---- 既有行判定（DB + 文件双验证；外部共享路径走 root stat，不误判丢失） ----
        val hit = Store.db.mediaCheck(postRowId, media.index)
        if (hit != null) {
            val fileOk = hit.filePath.isNotBlank() && ContentAccess.existsRemote(hit.filePath)
            if (hit.deleted && fileOk) {
                // Restore the existing row without rewriting downloaded_at: this media was not re-downloaded.
                if (canceled(id) || Store.db.taskStatus(id) == "canceling") throw InterruptedException()
                if (!Store.db.restoreMedia(hit.rowId, taskId = id)) throw InterruptedException()
                Store.mediaVersion++
                bump(id, done = 1)
                refresh()
                return
            }
            if (!hit.deleted && fileOk) {
                bump(id, skipped = 1)
                return
            }

            // DB 行存在但文件丢失：复用该行；foreign path 改落本 App 目录，不写属主目录。
            val destPath = if (hit.filePath.isBlank() || ContentAccess.isForeign(hit.filePath))
                destFile(post, media).absolutePath else hit.filePath
            val dest = File(destPath)
            if (dest.absolutePath != hit.filePath && Store.db.diskPathRegistered(dest.absolutePath)) {
                bump(id, skipped = 1)
                return
            }
            if (!activeDestinations.add(dest.absolutePath)) {
                bump(id, skipped = 1)
                return
            }
            var thumb = ""
            try {
                val bytes = try {
                    downloadFile(id, media.url, dest, route, alt)
                } catch (e: InterruptedException) {
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    throw e
                } catch (e: DestBusyException) {
                    bump(id, skipped = 1)
                    return
                } catch (e: Exception) {
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    fails[id] = (fails[id] ?: 0) + 1
                    bump(id)
                    return
                }
                if (canceled(id) || Store.db.taskStatus(id) == "canceling") {
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    throw InterruptedException()
                }
                thumb = if (media.type == "video") makeVideoThumb(dest) else ""
                if (canceled(id) || Store.db.taskStatus(id) == "canceling") {
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    throw InterruptedException()
                }
                val updated = Store.db.updateMediaRow(hit.rowId, dest.absolutePath, bytes, thumb,
                    fileHash(dest), taskId = id, restore = hit.deleted)
                if (!updated) {
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    if (canceled(id) || Store.db.taskStatus(id) == "canceling") throw InterruptedException()
                    fails[id] = (fails[id] ?: 0) + 1
                    bump(id)
                    return
                }
                bump(id, done = 1)
                Store.mediaVersion++
                refresh()
            } finally {
                activeDestinations.remove(dest.absolutePath)
            }
            return
        }

        // ---- 全新条目 ----
        val dest = destFile(post, media)
        if (Store.db.diskPathRegistered(dest.absolutePath)) {
            bump(id, skipped = 1)
            return
        }
        if (!activeDestinations.add(dest.absolutePath)) {
            bump(id, skipped = 1)
            return
        }
        var thumb = ""
        try {
            val bytes = try {
                downloadFile(id, media.url, dest, route, alt)
            } catch (e: InterruptedException) {
                safeDeleteDownloadedArtifacts(dest, thumb)
                throw e
            } catch (e: DestBusyException) {
                bump(id, skipped = 1)
                return
            } catch (e: Exception) {
                safeDeleteDownloadedArtifacts(dest, thumb)
                fails[id] = (fails[id] ?: 0) + 1
                bump(id)
                return
            }
            if (canceled(id) || Store.db.taskStatus(id) == "canceling") {
                safeDeleteDownloadedArtifacts(dest, thumb)
                throw InterruptedException()
            }
            thumb = if (media.type == "video") makeVideoThumb(dest) else ""
            if (canceled(id) || Store.db.taskStatus(id) == "canceling") {
                safeDeleteDownloadedArtifacts(dest, thumb)
                throw InterruptedException()
            }
            val hash = fileHash(dest)
            if (canceled(id) || Store.db.taskStatus(id) == "canceling") {
                safeDeleteDownloadedArtifacts(dest, thumb)
                throw InterruptedException()
            }

            // ---- hash 闸门：同内容归并（IG p/reel 裂帖 / 同文件不同链接形态） ----
            val duplicate = Store.db.findByHash(hash)
            if (duplicate != null) {
                if (duplicate.deleted) {
                    // 回收站命中：新文件顶替，并归属当前任务，便于任务删除时一致软删。
                    val restored = Store.db.updateMediaRow(duplicate.id, dest.absolutePath,
                        bytes, thumb, hash, taskId = id, restore = true)
                    if (restored) {
                        Store.mediaVersion++
                        bump(id, done = 1)
                    } else {
                        safeDeleteDownloadedArtifacts(dest, thumb)
                        if (canceled(id) || Store.db.taskStatus(id) == "canceling") throw InterruptedException()
                        fails[id] = (fails[id] ?: 0) + 1
                        bump(id)
                    }
                } else if (duplicate.filePath.isNotBlank() && ContentAccess.existsRemote(duplicate.filePath)) {
                    // Active duplicate with an intact source row: keep it and discard only our unreferenced file.
                    safeDeleteDownloadedArtifacts(dest, thumb)
                    bump(id, skipped = 1)
                } else {
                    // A stale hash row points to a missing file; replace it instead of discarding the good download.
                    val repaired = Store.db.updateMediaRow(duplicate.id, dest.absolutePath, bytes, thumb,
                        hash, taskId = id, restore = false)
                    if (repaired) {
                        bump(id, done = 1)
                        Store.mediaVersion++
                    } else {
                        safeDeleteDownloadedArtifacts(dest, thumb)
                        fails[id] = (fails[id] ?: 0) + 1
                        bump(id)
                    }
                }
                refresh()
                return
            }
            val inserted = Store.db.addMedia(postRowId, media.index, media.type, dest.absolutePath,
                safeMediaExt(media), bytes, media.width, media.height, media.url, thumb, hash, taskId = id)
            if (!inserted) {
                safeDeleteDownloadedArtifacts(dest, thumb)
                if (canceled(id) || Store.db.taskStatus(id) == "canceling") throw InterruptedException()
                bump(id, skipped = 1)
            } else {
                bump(id, done = 1)
                Store.mediaVersion++
            }
            refresh()
        } finally {
            activeDestinations.remove(dest.absolutePath)
        }
    }

    /** 删除下载产物前检查 DB 的 file_path/thumb_path 引用，不能破坏其他媒体行。 */
    private fun safeDeleteDownloadedArtifacts(dest: File, thumbPath: String = "") {
        safeDeleteUnreferencedPath(dest.absolutePath)
        if (thumbPath.isNotBlank() && thumbPath != dest.absolutePath)
            safeDeleteUnreferencedPath(thumbPath)
    }

    private fun safeDeleteUnreferencedPath(path: String) {
        if (path.isNotBlank() && !Store.db.diskPathRegistered(path)) File(path).delete()
    }

    /** 文件内容 MD5（流式，下载完成后算一次；失败返回空串=放弃查重不阻塞入库）。 */
    private fun fileHash(f: File, isCancelled: () -> Boolean = { false }): String = try {
        val md = java.security.MessageDigest.getInstance("MD5")
        f.inputStream().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                if (isCancelled()) return ""
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        ""
    }

    private fun bump(id: Long, done: Int = 0, skipped: Int = 0, bytes: Long = 0) {
        val t = Store.db.getTask(id) ?: return
        Store.db.updateTask(id,
            "done_files" to (t.doneFiles + done),
            "skipped" to (t.skipped + skipped),
            "bytes" to (t.bytes + bytes))
    }

    private fun safeMediaExt(media: MediaRef): String {
        val candidate = media.ext.trim().lowercase().removePrefix(".")
        if (candidate in MEDIA_EXTS) return candidate
        android.util.Log.w("TaskManager", "拒绝不安全/不支持的媒体扩展名：${media.ext.take(32)}")
        return if (media.type == "video") "mp4" else "jpg"
    }

    private fun destFile(post: PostMeta, m: MediaRef): File {
        val ext = safeMediaExt(m)
        val stamp = post.createdAt.removeSuffix("Z")
            .replace("-", "").replace("T", "_").replace(":", "").ifBlank { nowIso() }
            .replace(Regex("[^0-9_]"), "")
        val safeHandle = post.author.handle.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        val safePid = post.postId.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        val dir = File(Store.appContext.getExternalFilesDir(null), "downloads/${post.platform}/$safeHandle")
        dir.mkdirs()
        return File(dir, "${stamp}_${safePid}_${m.index}.$ext")
    }

    /** 逐文件下载：每条路由试 2 次，主路由全失败再试备用；成功路由会被记住。 */
    private suspend fun downloadFile(
        id: Long, url: String, dest: File, route: String?, alt: String?,
    ): Long = withContext(Dispatchers.IO) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.absolutePath + ".t${id}.part")  // 带 taskId，并发同 URL 互不踩踏
        // 同一 dest 与 .part 同时未被占用才下载；失败获取第二把锁时释放第一把。
        if (!activePaths.add(dest.absolutePath))
            throw DestBusyException("同一文件正被其他任务下载，已跳过")
        if (!activePaths.add(tmp.absolutePath)) {
            activePaths.remove(dest.absolutePath)
            throw DestBusyException("同一文件正被其他任务下载，已跳过")
        }
        try {
            val mem = routeMemory[id]
            val attempts = buildList {
                if (mem != null) add(mem)
                add(route)
                if (alt != null && alt != route) add(alt)
            }.distinct()
            var last: Exception? = null
            for (r in attempts) {
                for (tryI in 0 until 2) {
                    if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                    var call: Call? = null
                    try {
                        val client = Net.client(r)
                        val req = Request.Builder().url(url).header("User-Agent", Http.UA).get().build()
                        val currentCall = client.newCall(req)
                        call = currentCall
                        activeCalls[id] = currentCall
                        if (canceled(id) || Thread.currentThread().isInterrupted) {
                            currentCall.cancel()
                            throw InterruptedException()
                        }
                        currentCall.execute().use { resp ->
                            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                            val body = resp.body ?: throw Exception("空响应")
                            if (body.contentLength() > MAX_MEDIA_BYTES)
                                throw Exception("文件超过单项下载上限 ${fmtBytes(MAX_MEDIA_BYTES)}")
                            val src = body.byteStream()
                            tmp.outputStream().use { out ->
                                val buf = ByteArray(1 shl 16)
                                var acc = 0L
                                var totalRead = 0L
                                var lastTick = 0L
                                while (true) {
                                    if (canceled(id) || Thread.currentThread().isInterrupted)
                                        throw InterruptedException()
                                    val n = src.read(buf)
                                    if (n < 0) break
                                    if (canceled(id) || Thread.currentThread().isInterrupted)
                                        throw InterruptedException()
                                    if (n.toLong() > MAX_MEDIA_BYTES - totalRead)
                                        throw Exception("文件超过单项下载上限 ${fmtBytes(MAX_MEDIA_BYTES)}")
                                    totalRead += n
                                    out.write(buf, 0, n)
                                    acc += n
                                    val now = System.currentTimeMillis()
                                    if (acc >= (256L shl 10) || now - lastTick >= 250) {
                                        Store.db.incTaskBytes(id, acc)
                                        refresh()
                                        acc = 0L
                                        lastTick = now
                                    }
                                }
                                if (acc > 0L) { Store.db.incTaskBytes(id, acc); refresh() }
                            }
                        }
                        if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                        val size = tmp.length()
                        if (size == 0L) throw Exception("空文件")
                        if (!tmp.renameTo(dest)) {
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                        if (r != route) routeMemory[id] = r
                        return@withContext size
                    } catch (e: InterruptedException) {
                        tmp.delete()
                        throw e
                    } catch (e: IOException) {
                        tmp.delete()
                        if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                        last = e
                        if (tryI == 0) {
                            if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                            kotlinx.coroutines.delay(800)
                        }
                    } catch (e: Exception) {
                        tmp.delete()
                        if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                        last = e
                        if (tryI == 0) {
                            if (canceled(id) || Thread.currentThread().isInterrupted) throw InterruptedException()
                            kotlinx.coroutines.delay(800)
                        }
                    } finally {
                        call?.let { activeCalls.remove(id, it) }
                    }
                }
            }
            throw Exception("下载失败: ${last?.message ?: last}")
        } finally {
            activePaths.remove(dest.absolutePath)
            activePaths.remove(tmp.absolutePath)
        }
    }

    private val routeMemory = java.util.concurrent.ConcurrentHashMap<Long, String?>()

    /** 正在执行 HTTP/part 写入的路径。 */
    private val activePaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** 已落盘、正在做 hash/DB 提交的 dest 也必须排除于 residueSweep。 */
    private val activeDestinations = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 活跃下载及提交中的 dest/.part 路径，MediaFiles.residueSweep 清理前排除。 */
    fun activeDownloadPaths(): Set<String> =
        (activePaths.toSet() + activeDestinations.toSet())

    /** 视频抽帧做缩略图；失败返回空串。复用 VideoThumbs 健壮抽帧。 */
    private fun makeVideoThumb(video: File): String =
        VideoThumbs.generate(video)?.absolutePath ?: ""

    // ---------- 存量数据巡检（启动静默跑，轻量用户的旧素材也能被新机制覆盖） ----------

    /** 本地补算素材 content_hash（零网络）：存量行入库早于 hash 机制，文件在本地理 MD5 即可回填。
     *  返回补算条数。 */
    fun backfillHashes(): Int {
        val rows = Store.db.mediaWithoutHash()
        if (rows.isEmpty()) return 0
        var done = 0
        for ((id, path) in rows) {
            val f = File(path)
            if (!f.exists() || f.length() == 0L) continue
            val h = fileHash(f)
            if (h.isNotBlank()) {
                Store.db.updateMediaHash(id, h)
                done++
            }
        }
        return done
    }

    /** 联网回填作者资料：X 走 fxtwitter user 端点（UID + 最新显示名 + 头像，共享导入作者的头像补齐）、
     *  BSky 走 resolveHandle、IG 需 Cookies（无则跳过）；local「导入素材」/unknown 伪作者直接排除。
     *  幂等：只处理 platform_uid 为空的行；单个失败跳过，下轮启动重试。返回 (成功, 总数)。 */
    suspend fun backfillAuthorUids(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val rows = Store.db.authorsWithoutUid()
        if (rows.isEmpty()) return@withContext 0 to 0
        val route = Store.proxy.currentRoute() ?: Store.proxy.alternateRoute()
        val http = Http(route)
        val igCookie = Store.prefs.igCookie
        var ok = 0
        for ((idx, row) in rows.withIndex()) {
            val (aid, platform, handle) = row
            // 伪作者无网可查（fxtwitter/BSky/IG 均必败），排除防无限重试白耗流量
            if (platform == "local" || handle.equals("unknown", true)) continue
            if (idx > 0) kotlinx.coroutines.delay(1200)  // 限速防平台限流
            try {
                when (platform) {
                    "twitter" -> {
                        // X：user 端点一并回填 UID + 最新显示名 + 头像（共享导入作者的头像补齐主路径）
                        val p = Extractors.twitterProfile(handle, http)
                        Store.db.updateAuthorProfile(aid, p.uid, p.name, p.avatarUrl)
                        ok++
                    }
                    "bluesky" -> {
                        // updateAuthorUid 带 platform_uid='' 条件，返回是否真的写入，据此计数防虚报
                        if (Store.db.updateAuthorUid(aid, Extractors.bskyDid(handle, http))) ok++
                    }
                    "instagram" -> {
                        if (igCookie.isBlank()) continue
                        val uj = http.getJson(
                            "https://i.instagram.com/api/v1/users/web_profile_info/?username=$handle",
                            mapOf(
                                "User-Agent" to Extractors.igUserAgent(),
                                "X-IG-App-ID" to Extractors.igAppId(),
                                "Cookie" to igCookie))
                        val uid = uj.optJSONObject("data")?.optJSONObject("user")
                            ?.optString("id", "")?.ifBlank { null } ?: continue
                        if (Store.db.updateAuthorUid(aid, uid)) ok++
                    }
                    else -> continue
                }
            } catch (_: Exception) {
                // 单个失败不阻塞，下次启动重试
            }
        }
        ok to rows.size
    }

    // ---------- 本地目录扫描（把磁盘上已有但库里没有的文件重新登记） ----------

    fun rescanLibrary(): Int {
        val base = Store.appContext.getExternalFilesDir(null) ?: return 0
        val root = File(base, "downloads")
        if (!root.exists()) return 0
        var added = 0
        val pat = Regex("^(\\d{8})_(\\d{4})_(.+)_(\\d+)\\.(\\w+)$")
        for (pd in root.listFiles() ?: return 0) {
            val platform = pd.name
            for (hd in pd.listFiles() ?: continue) {
                if (!hd.isDirectory) continue
                val handle = hd.name
                for (f in hd.listFiles() ?: continue) {
                    if (f.isDirectory || f.name.startsWith(".")) continue
                    val m = pat.find(f.name) ?: continue
                    val (d8, t4, pid, idxS, ext) = m.destructured
                    val created = "%s-%s-%sT%s:%s:00Z".format(
                        d8.substring(0, 4), d8.substring(4, 6), d8.substring(6, 8),
                        t4.substring(0, 2), t4.substring(2, 4))
                    val authorId = Store.db.upsertAuthor(platform, handle, handle, "",
                        profileUrlFor(platform, handle))
                    val prow = Store.db.upsertPost(platform, pid,
                        postUrlFor(platform, handle, pid), authorId, created, "")
                    val ok = Store.db.addMedia(
                        prow, idxS.toIntOrNull() ?: 0,
                        if (ext.lowercase() in VIDEO_EXTS) "video" else "photo",
                        f.absolutePath, ext.lowercase(), f.length(), 0, 0, "", "")
                    if (ok) added++
                }
            }
        }
        if (added > 0) Store.mediaVersion++
        return added
    }

    // ---------- 外部目录同步（Edqiu 智能导入：三级识别 + 共享引用 + Root 镜像通道） ----------

    /** 同步预检统计：媒体总数 / 可识别 Edqiu 来源数 / 其余普通文件数 / 是否走了 Root 镜像。 */
    data class ExternalProbe(val total: Int, val edqiu: Int, val plain: Int, val rootMirror: Boolean = false)

    /** 同步结果：入库 / 内容重复跳过 / 归真实作者 / 识别推文但作者未知 / 普通导入 / Root 镜像。 */
    data class ExternalSyncReport(
        val registered: Int, val skippedDup: Int,
        val authorized: Int, val tweetOnly: Int, val plain: Int,
        val rootMirror: Boolean = false,
        /** 用户取消：已入库部分保留，可再次同步续传（幂等登记）。 */
        val cancelled: Boolean = false,
        /** 本次待登记候选总数（指纹+登记两阶段的进度分母）。 */
        val total: Int = 0,
        /** 陈旧登记清扫：目录里已消失的文件被解除登记的条数（Bug1 后半，2026-10-25）。 */
        val stale: Int = 0,
    )

    /** Edqiu sidecar（.meta.json）关键字段。 */
    private class EdqiuMeta(
        val tweetId: String, val uploader: String, val authorName: String,
        val title: String, val mediaType: String,
    )

    /** 读 Edqiu sidecar：tweetId 无效且文件名也不匹配 → 视为无效元数据。 */
    private fun readEdqiuMeta(f: File): EdqiuMeta? {
        val text = f.resolveSibling(f.name + EDQIU_META_SUFFIX).takeIf { it.isFile }?.readText()
            ?: return null
        return try { parseEdqiuMeta(text, f.name) } catch (_: Exception) { null }
    }

    /**
     * 解析 sidecar JSON 文本（root 直读改造后 sidecar 内容可能来自 su cat，
     * 文本来源与文件系统解耦）。fileName 用于文件名兜底 tweetId。
     */
    private fun parseEdqiuMeta(text: String?, fileName: String): EdqiuMeta? = try {
        if (text.isNullOrBlank()) null
        else {
            val j = org.json.JSONObject(text)
            val tid = j.optString("tweetId", "")
            val tidOk = tid.matches(Regex("\\d{11,25}"))
            val nameId = EDQIU_NAME.matchEntire(fileName)?.groupValues?.get(2)
            if (!tidOk && nameId == null) null
            else EdqiuMeta(
                tweetId = if (tidOk) tid else nameId!!,
                uploader = j.optString("uploader", "").trim().removePrefix("@")
                    .takeIf { it.isNotBlank() && !it.equals("unknown", true) } ?: "",
                authorName = j.optString("authorName", "").trim().takeIf { it.isNotBlank() } ?: "",
                title = j.optString("title", ""),
                mediaType = j.optString("mediaType", "").lowercase(),
            )
        }
    } catch (_: Exception) { null }

    /** 推文 ID 雪花解码发帖时间（零网络）：id >> 22 + Twitter 纪元(2009-02)。越界/非法返回空串。 */
    private fun snowflakeIso(tweetId: String): String = try {
        val ms = (tweetId.toLong() ushr 22) + 1288834974657L
        val now = System.currentTimeMillis()
        if (ms < 1230000000000L || ms > now + 86_400_000L) ""
        else java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
    } catch (_: Exception) { "" }

    private fun mtimeIso(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))

    /**
     * 导入时间戳修正（启动巡检，零网络，幂等）：旧版导入把 downloaded_at 写成【导入时刻】，
     * 导致历史素材按导入时间全体霸占时间线顶部、挤压正常下载排序。
     * 修正语义：①edqiu 条目的 downloaded_at = 文件真实落盘时刻（mtime，即 Edqiu 当时的下载时间），
     * 只把"晚于真实下载时间"的条目往前修（ISO 字典序=时间序）；
     * ②其 twitter post 的 created_at 按推文 ID 雪花解码刷新（发帖时间绝对真理，不受 mtime 污染）。
     * 文件已丢失的条目保持原值。返回是否发生修正（驱动 mediaVersion 刷新）。
     */
    fun fixImportedTimestamps(): Boolean {
        var changed = false
        val touchedPosts = mutableSetOf<Long>()
        for (r in Store.db.edqiuImportedRows()) {
            touchedPosts.add(r.postRowId)
            val f = File(r.filePath)
            if (!f.isFile) continue
            val mtime = f.lastModified().takeIf { it > 0 } ?: continue
            val iso = mtimeIso(mtime)
            if (iso.isNotBlank() && iso < r.downloadedAt) {  // 只前修：导入时刻必然晚于真实下载
                Store.db.updateMediaDownloadedAt(r.id, iso)
                changed = true
            }
        }
        for (prowId in touchedPosts) {
            val p = Store.db.postById(prowId) ?: continue
            if (p.third != "twitter") continue
            val created = snowflakeIso(p.second)
            if (created.isNotBlank() && created != p.first) {
                Store.db.updatePostCreatedAt(prowId, created)
                changed = true
            }
        }
        return changed
    }

    /**
     * X 帖子发帖时间空缺回填（启动巡检，零网络，幂等）：旧版 fxtwitter 提取 created_at 时
     * 用错访问器（optJSONObject 读数字字段）导致落库为空串，素材库「按发帖时间」无法识别。
     * 推文 ID 本身是雪花 ID，反解即为发帖时间绝对真相，据此回填。
     * 另就地修复旧版 toIso 纪元秒 bug 写出的畸形 "yyyyMMdd_HHmmss[Z]"（本地时区）格式。返回是否发生修正。
     */
    private fun backfillPostDates(): Boolean {
        var changed = false
        for ((id, pid) in Store.db.twitterPostsWithoutDate()) {
            val iso = snowflakeIso(pid)
            if (iso.isNotEmpty()) {
                Store.db.updatePostCreatedAt(id, iso)
                changed = true
            }
        }
        for ((id, raw) in Store.db.legacyMalformedDates()) {
            val iso = legacyDateToIso(raw)
            if (iso.isNotEmpty()) {
                Store.db.updatePostCreatedAt(id, iso)
                changed = true
            }
        }
        return changed
    }

    /** 旧版 toIso 纪元秒 bug 产物 "yyyyMMdd_HHmmss[Z]"（本地时区）→ UTC ISO；解析失败返回空串。 */
    private fun legacyDateToIso(raw: String): String = try {
        val m = Regex("""(\d{8})_(\d{6})""").find(raw) ?: return ""
        val local = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .parse("${m.groupValues[1]}_${m.groupValues[2]}") ?: return ""
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(local)
    } catch (_: Exception) { "" }

    /**
     * 外部目录同步（2026-09-11 root 直读改造）：扫描目录（含子目录）中的图片/视频，
     * 三级识别后【登记进素材库，文件保留原位】——外部目录归其属主 App（如 Edqiu）持续管理，
     * 本 App 只做只读引用：属主新下载的文件，下次同步自动增量入账；
     * 属主删除/清空的文件，同步时自动清扫失效登记（2026-10-25，库与目录保持一致）。
     * 读通道：File API 可读走本地；不可读（Android/data 私有目录）+ 已 root 走 su 直读——
     * 目录枚举/size/mtime 单次命令直出、sidecar 文本 su cat、哈希 md5sum 远端直出，
     * 【零镜像零复制】，登记 file_path = 原路径。
     * - L1 sidecar：读 Edqiu .meta.json → tweetId 归并推文（posts 唯一键）、真实 handle/显示名/文案入库；
     * - L2 文件名兜底：{handle}_{tweetId}_{idx}_{kind}_{quality}.ext → 恢复作者与推文归属；
     * - L3 普通文件：挂 local「导入素材」，行为与旧版一致。
     * 时间语义：downloaded_at = 文件 mtime（Edqiu 真实下载时刻，时间线按原日期自然沉位，不因导入动作浮顶）；
     * posts.created_at = 推文 ID 雪花解码的发帖时间。
     * 去重：路径幂等（source_url）+ 内容 MD5（与下载链路同算法）；MD5 命中且库内未删 → 跳过。
     * sidecar 一并不动（Edqiu 收件箱 DownloadMonitor 靠它配对，删了会破坏属主生态）。
     * origin 标记：L1/L2 命中或路径含 com.ed.edqiu → 'edqiu'，素材库角标可见来源；
     * 共享素材被本 App 删除时只解除登记、不物理删文件（MediaFiles.purgeEntries 同规则）。
     * 可取消/进度（2026-09-11）：isCancelled 在「指纹分批」与「逐条登记」处轮询，取消即返回
     * 部分报告（已入库条目保留，refresh 保证 UI 一致，再同步幂等续传）；onProgress 按
     * phase="hash"（校验指纹）/ "register"（登记）上报 done/total 与已入库数。
     */
    /** 同步互斥门：自动同步（启动/后台周期）与手动同步共用，进行中再入直接失败，防并发双写。 */
    private val syncRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 外部目录自动监控入口（Bug1 修复，2026-10-25）：对已登记目录（prefs.syncDir）做
     * 静默增量登记——启动时（Store.init）与后台周期（OptimizeWorker）各触发一次。
     * 属主 App（Edqiu）新下载的文件由此自动入账，不再依赖用户手动点「开始同步」。
     * 无登记目录 / 目录不可达 / 同步进行中：静默跳过（自动通道不打扰用户）。
     */
    fun autoSyncExternal(isCancelled: () -> Boolean = { false }): ExternalSyncReport? {
        val dir = runCatching { Store.prefs.syncDir }.getOrNull()?.trim().orEmpty()
        if (dir.isBlank()) return null
        return try {
            syncExternalDir(dir, isCancelled = isCancelled)
        } catch (e: Exception) {
            android.util.Log.w("TaskManager", "autoSyncExternal: ${e.message}")
            null
        }
    }

    /** 手动/自动统一入口：互斥后转发给 [syncExternalDirLocked]。 */
    fun syncExternalDir(
        dirPath: String,
        isCancelled: () -> Boolean = { false },
        onProgress: (phase: String, done: Int, total: Int, registered: Int) -> Unit = { _, _, _, _ -> },
    ): ExternalSyncReport {
        if (!syncRunning.compareAndSet(false, true))
            throw Exception("已有同步在进行，请稍后再试")
        try {
            return syncExternalDirLocked(dirPath, isCancelled, onProgress)
        } finally {
            syncRunning.set(false)
        }
    }

    private fun syncExternalDirLocked(
        dirPath: String,
        isCancelled: () -> Boolean = { false },
        onProgress: (phase: String, done: Int, total: Int, registered: Int) -> Unit = { _, _, _, _ -> },
    ): ExternalSyncReport {
        val root = dirPath.trim()
        val dir = File(root)
        val useApi = canUseFileApi(dir) // Only trust File enumeration when full access is granted or this is app-private.
        val entries: List<RootIO.RootEntry>? = if (useApi) null else {
            if (!RootIO.available()) throw Exception(UNREACHABLE_DIR_MSG)
            RootIO.listTree(root, isCancelled) ?: if (isCancelled()) {
                refresh()
                return ExternalSyncReport(0, 0, 0, 0, 0, true, cancelled = true, total = 0)
            } else throw Exception(UNREACHABLE_DIR_MSG)
        }
        var registered = 0; var skippedDup = 0
        var authorized = 0; var tweetOnly = 0; var plain = 0
        var staleCount = 0

        // 统一候选抽象：File 通道与 root 通道都产出 (path, size, mtime, sidecarPath)
        data class Cand(val path: String, val size: Long, val mtimeMs: Long, val sidecarPath: String?)
        val cands = mutableListOf<Cand>()
        if (useApi) {
            dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.forEach { f ->
                if (isCancelled()) return ExternalSyncReport(0, 0, 0, 0, 0, false, cancelled = true, total = 0)
                if (f.extension.lowercase() !in MEDIA_EXTS) return@forEach
                val side = f.absolutePath + EDQIU_META_SUFFIX
                cands.add(Cand(f.absolutePath, f.length(), f.lastModified(),
                    if (File(side).isFile) side else null))
            }
        } else {
            if (isCancelled()) return ExternalSyncReport(0, 0, 0, 0, 0, true, cancelled = true, total = 0)
            val sidecars = entries!!.filter { it.path.endsWith(EDQIU_META_SUFFIX) }
                .mapTo(mutableSetOf()) { it.path.removeSuffix(EDQIU_META_SUFFIX) }
            entries.forEach { e ->
                if (isCancelled()) return ExternalSyncReport(0, 0, 0, 0, 0, true, cancelled = true, total = 0)
                val name = e.path.substringAfterLast('/')
                if (name.startsWith(".") || e.path.substringAfterLast('.', "").lowercase() !in MEDIA_EXTS) return@forEach
                cands.add(Cand(e.path, e.size, e.mtimeMs,
                    if (sidecars.contains(e.path)) e.path + EDQIU_META_SUFFIX else null))
            }
        }

        // 陈旧登记清扫（Bug1 后半，2026-10-25）：登记过的文件已从目录消失 → 硬删登记行 + 清缩略图。
        // 与「移除该目录登记」同语义（posts/authors 留孤儿，再同步可复用；含回收站条目）。
        // 安全前提：走到这里目录枚举必然成功（useApi 已过 isDirectory；root 通道 listTree 失败早已
        // 抛 UNREACHABLE），存在性判定与登记同源——File.exists / 全量枚举集合，临时不可读不会被误判为已删除。
        val appBase = Store.appContext.getExternalFilesDir(null)?.absolutePath?.trimEnd('/') ?: ""
        val rootExists: (String) -> Boolean
        if (useApi) {
            rootExists = { p -> File(p).exists() }
        } else {
            val entryPaths = entries!!.mapTo(HashSet()) { it.path }
            rootExists = { p -> entryPaths.contains(p) }
        }
        if (isCancelled()) {
            refresh()
            return ExternalSyncReport(0, 0, 0, 0, 0, !useApi, cancelled = true, total = cands.size)
        }
        val staleRows = Store.db.externalDirRows(root.trimEnd('/'), appBase)
            .filter { (_, path, _) -> cands.none { it.path == path } && !rootExists(path) }
        staleCount = staleRows.size
        if (staleRows.isNotEmpty()) {
            staleRows.forEach { (_, _, thumb) -> if (thumb.isNotBlank()) MediaFiles.deleteDisk(thumb) }
            Store.db.hardDeleteMedia(staleRows.map { it.first })
            android.util.Log.i("TaskManager",
                "syncExternalDir: 清扫失效登记 ${staleRows.size} 条（文件已从目录消失）")
        }

        // 幂等：原路径已登记 → 跳过（root 直读登记原路径，二次同步天然幂等）
        val fresh = cands.filter { !Store.db.mediaPathRegistered(it.path) }
        val total = fresh.size
        var cancelled = false

        /** 取消检查点：置位后走 partial() 返回部分报告。 */
        fun abortIfCancelled(): Boolean {
            if (!isCancelled()) return false
            cancelled = true
            return true
        }

        /** 部分报告：已入库条目保留（refresh 让 UI 立即一致），cancelled=true 供 UI 区分文案。 */
        fun partial(): ExternalSyncReport {
            refresh()
            if (registered > 0) Store.mediaVersion++
            return ExternalSyncReport(registered, skippedDup, authorized, tweetOnly, plain,
                !useApi, cancelled = true, total = total, stale = staleCount)
        }

        // 内容级去重：批量哈希（File 通道本地算；root 通道远端 md5sum 直出，零内容传输）
        val hashOf = HashMap<String, String>()
        if (fresh.isNotEmpty()) {
            if (useApi) {
                fresh.forEachIndexed { i, c ->
                    if (abortIfCancelled()) return partial()
                    hashOf[c.path] = fileHash(File(c.path), isCancelled)
                    if (abortIfCancelled()) return partial()
                    onProgress("hash", i + 1, total, 0)
                }
            } else {
                // root 通道：40 个/条分批（与 md5Batch 内部一致），批次间可取消/报进度
                fresh.map { it.path }.chunked(40).forEachIndexed { bi, chunk ->
                    if (abortIfCancelled()) return partial()
                    hashOf.putAll(RootIO.md5Batch(chunk, isCancelled))
                    if (abortIfCancelled()) return partial()
                    onProgress("hash", minOf((bi + 1) * 40, total), total, 0)
                }
            }
        }

        for ((idx, c) in fresh.withIndex()) {
            if (abortIfCancelled()) return partial()
            val hash = hashOf[c.path] ?: ""
            if (hash.isNotBlank()) {
                val dup = Store.db.findByHash(hash)
                if (dup != null && !dup.deleted) {
                    if (dup.filePath.isNotBlank() && ContentAccess.existsRemote(dup.filePath)) {
                        skippedDup++
                        continue
                    }
                    // Repair a stale content-hash row whose prior file disappeared; keep its identity.
                    if (Store.db.updateMediaRow(dup.id, c.path, c.size, "", hash)) {
                        registered++
                        onProgress("register", idx + 1, total, registered)
                        continue
                    }
                }
            }
            val dlIso = mtimeIso(c.mtimeMs.takeIf { it > 0 } ?: System.currentTimeMillis())
            val ext = c.path.substringAfterLast('.', "").lowercase()
            val meta = if (c.sidecarPath != null) {
                val text = if (useApi) runCatching { File(c.sidecarPath).readText() }.getOrNull()
                           else RootIO.catText(c.sidecarPath, isCancelled)
                if (abortIfCancelled()) return partial()
                parseEdqiuMeta(text, c.path.substringAfterLast('/'))
            } else null
            val nameHit = EDQIU_NAME.matchEntire(c.path.substringAfterLast('/'))
            if (meta != null || nameHit != null) {
                // L1/L2：归并到真实推文 + 作者（handle 缺失走 twitter/unknown 占位）
                val tweetId = meta?.tweetId ?: nameHit!!.groupValues[2]
                val handle = meta?.uploader ?: ""
                val h2 = handle.ifBlank { nameHit?.groupValues?.get(1) ?: "" }
                val isKnownHandle = h2.isNotBlank()
                val authorId = Store.db.upsertAuthor("twitter",
                    if (isKnownHandle) h2 else "unknown",
                    meta?.authorName?.takeIf { it.isNotBlank() }
                        ?: if (isKnownHandle) h2 else "未识别作者",
                    "", if (isKnownHandle) "https://x.com/$h2" else "")
                val prow = Store.db.upsertPost("twitter", tweetId,
                    "https://x.com/i/status/$tweetId", authorId,
                    snowflakeIso(tweetId).ifBlank { dlIso }, meta?.title ?: "")
                val type = when (meta?.mediaType) {
                    "image" -> "photo"; "video" -> "video"
                    else -> if (ext in VIDEO_EXTS) "video" else "photo"
                }
                if (Store.db.addMedia(prow, -1, type, c.path, ext,
                        c.size, 0, 0, c.path, "", hash, "edqiu", dlIso)) {
                    registered++
                    if (isKnownHandle) authorized++ else tweetOnly++
                }
            } else {
                // L3：普通文件 → 导入素材（来源路径含 Edqiu 包名则打标）
                val authorId = Store.db.upsertAuthor("local", "导入素材", "导入素材", "", "")
                val base = c.path.substringAfterLast('/').substringBeforeLast('.')
                val pid = base.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
                val prow = Store.db.upsertPost("local", pid, "", authorId, dlIso, c.path.substringAfterLast('/'))
                val origin = if (c.path.contains("com.ed.edqiu")) "edqiu" else ""
                if (Store.db.addMedia(prow, -1,
                        if (ext in VIDEO_EXTS) "video" else "photo",
                        c.path, ext, c.size, 0, 0, c.path, "", hash, origin, dlIso)) {
                    registered++; plain++
                }
            }
            onProgress("register", idx + 1, total, registered)
        }
        refresh()
        if (registered > 0 || staleCount > 0) Store.mediaVersion++
        return ExternalSyncReport(registered, skippedDup, authorized, tweetOnly, plain,
            !useApi, cancelled = cancelled, total = total, stale = staleCount)
    }

    /**
     * 目录退订计数（移除前预览用）：该目录子树下已登记（含回收站）的外部共享条目数。
     */
    fun countExternalDir(dirPath: String): Int {
        val prefix = dirPath.trim().trimEnd('/')
        if (prefix.isBlank()) return 0
        val base = Store.appContext.getExternalFilesDir(null)?.absolutePath?.trimEnd('/') ?: ""
        return Store.db.externalDirMedia(prefix, base).size
    }

    /**
     * 目录退订（2026-09-11）：把某目录同步登记的素材整体解除登记（含回收站条目）。
     * 文件一律不动——共享引用模式，原件归属主 App（如 Edqiu）管理；缩略图在本 App
     * 私有目录内，顺带清理。posts/authors 留作孤儿（不进任何视图；再同步时 upsertPost
     * 复用同一推文行，归并不丢，与 purgeEntries 的既有行为一致）。
     * 目录边界安全：只匹配 prefix/' 子树，不会误伤前缀重叠的兄弟目录。
     * 返回解除登记条数。
     */
    fun removeExternalDir(dirPath: String): Int {
        val prefix = dirPath.trim().trimEnd('/')
        if (prefix.isBlank()) throw Exception("先填写要退订的目录路径")
        val base = Store.appContext.getExternalFilesDir(null)?.absolutePath?.trimEnd('/') ?: ""
        val rows = Store.db.externalDirMedia(prefix, base)
        rows.forEach { (_, t) -> if (t.isNotBlank()) MediaFiles.deleteDisk(t) }
        val n = Store.db.removeExternalDirRows(prefix, base)
        refresh()
        if (n > 0) Store.mediaVersion++
        android.util.Log.i("TaskManager", "removeExternalDir: prefix=$prefix 解除登记 $n 条（文件保留原位）")
        return n
    }

    /**
     * mirror 退役迁移（2026-09-11 root 直读改造）：旧版共享引用把镜像路径登记进库
     * （…/files/mirror/<key12>/…），统一迁回原路径（镜像前缀 → 同步目录前缀），
     * file_path 与 source_url 同时改指。幂等：无命中即跳过。
     * 迁移后对所有【DB 零引用】的 key 子目录做退役清理（含历史换目录留下的旧 key），
     * 正被占用的文件删失败不影响其余，下次启动自动重试。
     */
    fun migrateMirrorPaths(): Boolean {
        val ext = Store.appContext.getExternalFilesDir(null) ?: return false
        val mirrorRoot = File(ext, "mirror")
        if (!mirrorRoot.isDirectory) return false
        val syncDir = runCatching { Store.prefs.syncDir }.getOrNull()?.trim().orEmpty()
        var changed = false
        if (syncDir.isNotBlank()) {
            val key = RootIO.key12(syncDir)
            val mirrorPrefix = File(mirrorRoot, key).absolutePath + "/"
            val n = Store.db.repointMirrorPaths(mirrorPrefix, syncDir.trimEnd('/') + "/")
            if (n > 0) {
                android.util.Log.i("TaskManager", "migrateMirrorPaths: $n rows repointed → $syncDir")
                changed = true
            }
        }
        // 退役清理：任何 DB 零引用的 key 目录都删（mirror 通道已废，文件留在原路径）
        mirrorRoot.listFiles()?.forEach { kd ->
            if (kd.isDirectory && Store.db.countPathsUnder(kd.absolutePath + "/") == 0L) {
                val ok = runCatching { kd.deleteRecursively() }.getOrDefault(false)
                android.util.Log.i("TaskManager", "retire mirror ${kd.name}: ${if (ok) "deleted" else "retry next boot"}")
            }
        }
        return changed
    }

    /** Use ordinary File APIs only when app-private access is guaranteed or the user granted full-file access. */
    private fun canUseFileApi(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val appFiles = Store.appContext.getExternalFilesDir(null)?.let { runCatching { it.canonicalFile }.getOrNull() }
        val candidate = runCatching { dir.canonicalFile }.getOrNull() ?: return false
        if (appFiles != null && (candidate == appFiles || candidate.path.startsWith(appFiles.path + File.separator)))
            return true
        return android.os.Environment.isExternalStorageManager()
    }

    /** 预检：验证目录可达并统计媒体数（File API 可读走本地；不可读 + 已 root 走 su 直读枚举）。 */
    fun probeExternalDir(dirPath: String, isCancelled: () -> Boolean = { false}): ExternalProbe {
        val root = dirPath.trim()
        val dir = File(root)
        val useApi = canUseFileApi(dir)
        if (!useApi && !RootIO.available()) throw Exception(UNREACHABLE_DIR_MSG)
        var total = 0; var edqiu = 0
        if (useApi) {
            dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.forEach { f ->
                if (isCancelled()) throw java.util.concurrent.CancellationException("目录验证已取消")
                if (f.extension.lowercase() !in MEDIA_EXTS) return@forEach
                total++
                if (File(f.absolutePath + EDQIU_META_SUFFIX).isFile ||
                    EDQIU_NAME.matches(f.name) || f.absolutePath.contains("com.ed.edqiu")) edqiu++
            }
        } else {
            val entries = RootIO.listTree(root, isCancelled) ?: if (isCancelled())
                throw java.util.concurrent.CancellationException("目录验证已取消")
            else throw Exception(UNREACHABLE_DIR_MSG)
            val sidecars = entries.filter { it.path.endsWith(EDQIU_META_SUFFIX) }
                .mapTo(mutableSetOf()) { it.path.removeSuffix(EDQIU_META_SUFFIX) }
            entries.forEach { e ->
                val name = e.path.substringAfterLast('/')
                if (name.startsWith(".") || e.path.substringAfterLast('.', "").lowercase() !in MEDIA_EXTS) return@forEach
                total++
                if (sidecars.contains(e.path) || EDQIU_NAME.matches(name) || e.path.contains("com.ed.edqiu")) edqiu++
            }
        }
        return ExternalProbe(total, edqiu, total - edqiu, !useApi)
    }

    private fun profileUrlFor(platform: String, handle: String) = when (platform) {        "twitter" -> "https://x.com/$handle"
        "instagram" -> "https://www.instagram.com/$handle/"
        "bluesky" -> "https://bsky.app/profile/$handle"
        else -> ""
    }

    private fun postUrlFor(platform: String, handle: String, pid: String) = when (platform) {
        "twitter" -> "https://x.com/$handle/status/$pid"
        "instagram" -> "https://www.instagram.com/p/$pid/"
        "bluesky" -> "https://bsky.app/profile/$handle/post/$pid"
        else -> ""
    }

    companion object {
        private const val MAX_ACTIVE_TASKS = 50
        private const val MAX_INBOX_ITEMS = 10_000
        private const val MAX_SHARE_LINKS = 20
        private const val MAX_MEDIA_BYTES = 2L * 1024L * 1024L * 1024L
        private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "m4v", "mkv")
        private val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
        private val MEDIA_EXTS = VIDEO_EXTS + IMG_EXTS
        /** 目录不可达的统一提示（File API 与 Root 直读通道都不可用才会出现：
         *  Android 11+ 无法读其他应用 Android/data 私有目录，且本机 Root 通道不可用）；
         *  可将文件移到公共目录（如 /sdcard/EdqiuShare）后再同步。 */
        private const val UNREACHABLE_DIR_MSG =
            "目录不存在或无权访问（系统限制读取其他应用的 Android/data 目录，且本机 Root 通道不可用）；可将文件移到公共目录（如 /sdcard/EdqiuShare）后再同步"
        /** Edqiu sidecar 后缀（媒体文件旁的元数据 JSON）。 */
        private const val EDQIU_META_SUFFIX = ".meta.json"
        /** Edqiu 内部引擎落盘命名：{uploader}_{tweetId}_{idx}_{kind}_{quality}.{ext}。 */
        private val EDQIU_NAME = Regex(
            "^([A-Za-z0-9_]{1,30})_(\\d{11,25})_(\\d{1,2})_(?:video|image)_[A-Za-z0-9]{1,12}\\.[A-Za-z0-9]{1,5}$")
    }
}
