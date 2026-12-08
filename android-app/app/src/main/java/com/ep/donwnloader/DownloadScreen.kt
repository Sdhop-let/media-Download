package com.ep.donwnloader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun statusText(s: String) = when (s) {
    "queued" -> "排队中"; "running" -> "下载中"; "canceling" -> "正在取消"; "done" -> "已完成"
    "canceled" -> "已取消"; "partial" -> "部分完成"; "error" -> "失败"; else -> s.ifBlank { "未知状态" }
}

private fun statusColor(s: String) = when (s) {
    "done" -> OkColor; "running" -> OkColor; "queued" -> WarnColor
    "canceled" -> WarnColor; "canceling" -> WarnColor; "partial" -> WarnColor; else -> ErrColor
}

private fun inboxStatusText(s: String) = when (s) {
    "captured" -> "待下载"; "downloading" -> "下载中"; "downloaded" -> "已完成"; else -> "失败"
}

private fun inboxStatusColor(s: String) = when (s) {
    "downloaded" -> OkColor; "downloading" -> OkColor
    "captured" -> WarnColor; else -> ErrColor
}

@Composable
private fun platColor(p: String) = when (p) {
    "twitter" -> eq().text; "instagram" -> IgColor; "bluesky" -> BsColor; else -> eq().faint
}

@Composable
fun DownloadScreen() {
    val ctx = LocalContext.current
    val tasks by Store.tasks.tasks.collectAsState()
    val inbox by Store.tasks.inbox.collectAsState()
    val scope = rememberCoroutineScope()
    var input by Store.draftInput
    var showTasks by remember { mutableStateOf(false) }
    var showTaskHistory by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showCapture by remember { mutableStateOf(false) }
    var selectMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<Long>() }
    BackHandler(enabled = showMenu || showCapture || showTasks || selectMode) {
        when {
            showMenu -> showMenu = false
            showCapture -> showCapture = false
            showTasks -> { showTasks = false; showTaskHistory = false }
            selectMode -> { selectMode = false; selectedIds.clear() }
        }
    }
    LaunchedEffect(Store.pendingShare) {
        Store.pendingShare?.let { input = it; Store.pendingShare = null }
    }
    LaunchedEffect(Unit) {
        Store.scope.launch(Dispatchers.IO) {
            Store.tasks.refresh()
            Store.tasks.refreshInbox()
            Store.tasks.backfillInboxMeta()   // 预览为空的条目补拉一次元数据（幂等，每进程每条目一次）
        }
    }

    val active = tasks.filter { it.status == "queued" || it.status == "running" || it.status == "canceling" }
    val history = tasks.filter { it.status != "queued" && it.status != "running" && it.status != "canceling" }
    val taskStatusCounts = Store.tasks.taskStatusCounts
    val queuedCount = taskStatusCounts["queued"] ?: 0
    val cancelingCount = taskStatusCounts["canceling"] ?: 0
    val runningCount = (taskStatusCounts["running"] ?: 0) + cancelingCount
    val activeTaskCount = queuedCount + runningCount + cancelingCount
    val historyTaskCount = (taskStatusCounts.values.sum() - activeTaskCount).coerceAtLeast(0)
    var inboxFilter by remember { mutableStateOf("") }
    var taskFilter by remember { mutableStateOf("") }
    val filteredInbox = if (inboxFilter.isBlank()) inbox else inbox.filter { it.status == inboxFilter }
    val selectableInbox = filteredInbox.filter { it.status == "captured" || it.status == "failed" }
    val visibleTasks = when (taskFilter) {
        "running" -> active.filter { it.status == "running" }
        "queued" -> active.filter { it.status == "queued" }
        else -> active
    }
    val visibleTaskTotalCount = when (taskFilter) {
        "running" -> runningCount
        "queued" -> queuedCount
        else -> activeTaskCount
    }
    val inboxCounts = Store.tasks.inboxStatusCounts
    val pendingCount = (inboxCounts["captured"] ?: 0) + (inboxCounts["failed"] ?: 0)
    val cntCaptured = inboxCounts["captured"] ?: 0
    val cntDownloading = inboxCounts["downloading"] ?: 0
    val cntDone = inboxCounts["downloaded"] ?: 0
    val cntFailed = inboxCounts["failed"] ?: 0

    fun captureText(text: String) {
        scope.launch {
            val urls = ShareIn.extractLinks(text)
            if (urls.isEmpty()) {
                Store.tasks.toast.value = "未识别到支持的链接（X / Instagram / Bluesky）"
                return@launch
            }
            val r = withContext(Dispatchers.IO) { Store.tasks.capture(urls) }
            input = ""
            showCapture = false
            Store.tasks.toast.value = "已捕获 ${r.added} 条到收件箱" +
                (if (r.dup > 0) "，${r.dup} 条重复跳过" else "") +
                (if (r.omitted > 0) "，另有 ${r.omitted} 条超出单批次上限" else "")
        }
    }

    val donePulse by Store.tasks.donePulse.collectAsState()

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = if (selectMode) 96.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            when {
                selectMode -> CouiCenteredPageHeader(
                    title = "多选下载",
                    subtitle = "选择待处理链接，一次加入队列",
                    sideWidth = 64.dp,
                    trailing = {
                        CouiTextButton(onClick = { selectMode = false; selectedIds.clear() },
                            contentPadding = PaddingValues(horizontal = 8.dp)) { Text("取消") }
                    },
                )
                showTasks -> CouiCenteredPageHeader(
                    title = "下载任务",
                    subtitle = "${runningCount} 项正在下载 · ${queuedCount} 项排队中",
                    sideWidth = 64.dp,
                    trailing = {
                        CouiTextButton(onClick = { showTasks = false; showTaskHistory = false },
                            contentPadding = PaddingValues(horizontal = 8.dp)) { Text("首页") }
                    },
                )
                else -> CouiCenteredPageHeader(
                    title = "首页",
                    subtitle = "${inboxCounts.values.sum()} 条链接 · $pendingCount 条待下载",
                    sideWidth = 88.dp,
                    trailing = {
                        Box {
                            Row(
                                Modifier.fillMaxWidth().height(44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(eq().surface2)
                                    .border(1.dp, eq().rim, RoundedCornerShape(999.dp))
                                    .clickable { showMenu = !showMenu }
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                TabIcon(CouiIconType.Download, eq().primaryContrast, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("下载", color = eq().text2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                Text("下载方式", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = eq().faint)
                                DropdownMenuItem(
                                    text = { Text("全部下载") },
                                    trailingIcon = { Text("$pendingCount", color = eq().faint, fontSize = 12.sp) },
                                    onClick = {
                                        Store.tasks.downloadAllPendingInbox()
                                        showMenu = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("多选下载") },
                                    trailingIcon = { Text("选择", color = eq().faint, fontSize = 12.sp) },
                                    onClick = {
                                        selectMode = true
                                        selectedIds.clear()
                                        inboxFilter = ""
                                        showMenu = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("粘贴链接") },
                                    onClick = {
                                        val clip = runCatching {
                                            ctx.getSystemService(android.content.ClipboardManager::class.java)
                                                .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                        }.getOrDefault("")
                                        if (clip.isNotBlank()) input = clip
                                        showCapture = true
                                        showMenu = false
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }

        // 手动捕获仍可从下载菜单打开；默认首页保持设计稿的收件箱焦点。
        if (showCapture && !showTasks && !selectMode) item {
            CouiCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("添加链接", style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        CouiTextButton(onClick = { showCapture = false }) { Text("收起") }
                    }
                    CouiTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "粘贴 X / Instagram / Bluesky 链接，支持多行…",
                        minLines = 2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        CouiTextButton(onClick = {
                            val clipboard = runCatching {
                                ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            }.getOrDefault("")
                            if (clipboard.isNotBlank()) {
                                input = clipboard
                                captureText(clipboard)
                            } else Store.tasks.toast.value = "剪贴板没有可用内容"
                        }) { Text("粘贴剪贴板") }
                        Spacer(Modifier.weight(1f))
                        CouiTextButton(onClick = { input = "" }) { Text("清空") }
                        CouiButton("捕获链接", onClick = { captureText(input) },
                            enabled = input.isNotBlank())
                    }
                }
            }
        }
        if (!selectMode) item {
            CouiSegmented(
                options = if (showTasks) listOf(
                    "进行中 $activeTaskCount",
                    "历史 $historyTaskCount",
                ) else listOf(
                    "收件箱 ${inboxCounts.values.sum()}",
                    "下载任务 ${taskStatusCounts.values.sum()}",
                ),
                selected = if (showTasks) if (showTaskHistory) 1 else 0 else 0,
                onSelect = { index ->
                    if (showTasks) showTaskHistory = index == 1
                    else {
                        showTasks = index == 1
                        showTaskHistory = false
                        taskFilter = ""
                    }
                    selectMode = false
                    selectedIds.clear()
                    showMenu = false
                    showCapture = false
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (showTasks && !showTaskHistory) item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CouiFilterChip("全部 $activeTaskCount", taskFilter.isBlank()) { taskFilter = "" }
                CouiFilterChip("下载中 $runningCount", taskFilter == "running") { taskFilter = "running" }
                CouiFilterChip("排队中 $queuedCount", taskFilter == "queued") { taskFilter = "queued" }
            }
        }
        if (!showTasks && !selectMode) item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CouiFilterChip("全部 ${inboxCounts.values.sum()}", inboxFilter.isBlank()) { inboxFilter = "" }
                CouiFilterChip("待下载 $cntCaptured", inboxFilter == "captured") { inboxFilter = "captured" }
                CouiFilterChip("下载中 $cntDownloading", inboxFilter == "downloading") { inboxFilter = "downloading" }
                CouiFilterChip("已完成 $cntDone", inboxFilter == "downloaded") { inboxFilter = "downloaded" }
                CouiFilterChip("失败 $cntFailed", inboxFilter == "failed") { inboxFilter = "failed" }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    showTasks && showTaskHistory -> "历史任务"
                    showTasks && taskFilter == "queued" -> "等待队列"
                    showTasks && taskFilter == "running" -> "正在下载"
                    showTasks -> "进行中"
                    selectMode -> "待下载链接"
                    else -> "链接列表"
                }, color = eq().text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                Text(when {
                    showTasks && showTaskHistory -> "$historyTaskCount 条"
                    showTasks -> if (visibleTasks.size < visibleTaskTotalCount)
                        "${visibleTasks.size} / $visibleTaskTotalCount 项" else "$visibleTaskTotalCount 项"
                    selectMode -> "${selectableInbox.size} / $pendingCount 项"
                    else -> "按时间排序"
                }, color = eq().faint, fontSize = 12.sp)
            }
        }
        if (donePulse != null) {
            item(key = "download_done_notice") {
                val pulse = donePulse!!
                CouiCard {
                    Row(Modifier.fillMaxWidth().clickable {
                        Store.tasks.donePulse.value = null
                        Store.selectedTab = 1
                    }.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("✓", color = eq().primary, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("下载完成", style = MaterialTheme.typography.titleSmall,
                                color = eq().text, fontWeight = FontWeight.SemiBold)
                            Text("已保存 ${pulse.doneFiles} 个新素材", style = MaterialTheme.typography.bodyMedium,
                                color = eq().text2)
                        }
                        CouiTextButton(onClick = { Store.tasks.donePulse.value = null; Store.selectedTab = 1 }) {
                            Text("查看素材")
                        }
                    }
                }
            }
        }
        if (showTasks) {
            if (showTaskHistory) {
                if (history.isEmpty()) {
                    item { EmptyState(icon = "✓", title = "还没有历史任务", hint = "完成的下载会显示在这里", compact = true) }
                }
                items(history, key = { "h" + it.id }) { task -> TaskRow(task) }
                if (historyTaskCount > history.size) item(key = "task_history_load_more") {
                    CouiButton("加载更早的任务", onClick = {
                        scope.launch(Dispatchers.IO) { Store.tasks.loadMoreTasks() }
                    }, kind = ButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
                }
            } else {
                if (visibleTasks.isEmpty()) item {
                    EmptyState(icon = "↓",
                        title = if (taskFilter == "queued") "队列中暂无任务" else "当前没有进行中的任务",
                        hint = "待下载链接会在这里排队", compact = true)
                }
                items(visibleTasks, key = { "t" + it.id }) { task ->
                    TaskCard(task, inbox.firstOrNull { it.taskId == task.id })
                }
                if (activeTaskCount > active.size) item(key = "active_task_load_more") {
                    CouiButton("加载更多进行中任务", onClick = {
                        scope.launch(Dispatchers.IO) { Store.tasks.loadMoreTasks() }
                    }, kind = ButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
                }
                if (pendingCount > 0) item(key = "queue_summary") {
                    CouiCard {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("$pendingCount 条待下载链接", fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold, color = eq().text)
                                Text("当前任务完成后按顺序开始", fontSize = 12.sp, color = eq().faint,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
                            CouiButton("多选下载", onClick = {
                                showTasks = false
                                selectMode = true
                                selectedIds.clear()
                                inboxFilter = ""
                            }, kind = ButtonKind.Ghost)
                        }
                    }
                }
            }
        } else {
            val visibleInbox = if (selectMode) selectableInbox else filteredInbox
            if (visibleInbox.isEmpty()) item {
                if (selectMode) {
                    EmptyState(icon = "↓", title = "没有待下载链接", hint = "收件箱中没有可加入队列的项目", compact = true)
                } else if (inbox.isEmpty()) {
                    EmptyState(icon = "↓", title = "收件箱空空如也",
                        hint = "从其他 App 分享链接，或打开下载菜单粘贴链接。",
                        actionText = "粘贴链接", onAction = {
                            val clipboard = runCatching {
                                ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            }.getOrDefault("")
                            if (clipboard.isNotBlank()) captureText(clipboard)
                            else Store.tasks.toast.value = "剪贴板没有可用内容"
                        })
                } else EmptyState(icon = "⌕", title = "该状态下暂无条目", hint = "换个状态筛选看看", compact = true)
            }
            items(visibleInbox, key = { it.id }) { inboxItem ->
                InboxCard(
                    item = inboxItem,
                    selectMode = selectMode,
                    selected = inboxItem.id in selectedIds,
                    showActions = false,
                    showMinimalSourceAction = !selectMode,
                    taskProgress = tasks.firstOrNull { it.id == inboxItem.taskId },
                    onToggle = {
                        if (inboxItem.id in selectedIds) selectedIds.remove(inboxItem.id)
                        else selectedIds.add(inboxItem.id)
                    },
                )
            }
            if (Store.tasks.inboxHasMore) item(key = "inbox_load_more") {
                CouiButton(if (selectMode) "加载更多待下载链接" else "加载更早的链接", onClick = {
                    scope.launch(Dispatchers.IO) { Store.tasks.loadMoreInbox() }
                }, kind = ButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    if (selectMode) {
        val downloadableIds = selectableInbox.filter { it.id in selectedIds }.map { it.id }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(eq().surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("已选 ${downloadableIds.size} 项", color = eq().text2,
                fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            CouiButton("↓ 下载所选", onClick = {
                scope.launch(Dispatchers.IO) { Store.tasks.downloadInbox(downloadableIds) }
                selectMode = false
                selectedIds.clear()
            }, enabled = downloadableIds.isNotEmpty())
        }
    }
    }

}

@Composable
private fun InboxCard(
    item: InboxItem,
    selectMode: Boolean = false,
    selected: Boolean = false,
    showActions: Boolean = true,
    showMinimalSourceAction: Boolean = false,
    taskProgress: TaskItem? = null,
    onToggle: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    CouiCard(shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(if (selectMode) 14.dp else 12.dp)) {
            if (!selectMode) {
                // 缩略图与设计稿同为独立方形封面；图片网络仍走应用的代理感知 Coil loader。
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)) {
                    val previewSrc = remember(item.previewUrl) { previewThumbUrl(item.previewUrl) }
                    var previewFailed by remember(item.previewUrl) { mutableStateOf(false) }
                    if (previewSrc.isNotBlank() && !previewFailed) {
                        AsyncImage(
                            model = previewSrc, contentDescription = null,
                            contentScale = ContentScale.Crop,
                            imageLoader = Store.imageLoader,
                            onError = {
                                previewFailed = true
                                Store.tasks.revalidateInboxPreview(item.id)
                            },
                            modifier = Modifier.fillMaxSize())
                    } else {
                        Text("▦", modifier = Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 20.sp)
                    }
                    if (item.mediaCount > 1) {
                        Text("×${item.mediaCount}",
                            modifier = Modifier.align(Alignment.TopStart).padding(5.dp)
                                .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            color = Color.White, fontSize = 9.sp)
                    }
                    if (item.kind == "video") {
                        Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).size(24.dp)
                            .clip(CircleShape).background(Color.Black.copy(alpha = .65f)),
                            contentAlignment = Alignment.Center) {
                            Text("▶", color = Color.White, fontSize = 10.sp)
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)
                .then(if (selectMode) Modifier.clickable { onToggle() } else Modifier)) {
                // 首行：作者 handle + 下载状态；多选时在左侧补平台、右侧补勾选状态。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectMode) {
                        PlatBadge(item.platform)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (item.handle.isNotBlank()) "@${item.handle}"
                        else if (item.name.isNotBlank()) item.name else shortUrl(item.url),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = eq().text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(6.dp))
                    StatusPill(inboxStatusText(item.status), inboxStatusColor(item.status))
                    if (selectMode) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                                .then(if (selected) Modifier.background(eq().primary)
                                    else Modifier.border(1.5.dp, eq().line, RoundedCornerShape(5.dp)))
                                .clickable { onToggle() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else if (showMinimalSourceAction) {
                        Text("原帖", color = eq().faint, fontSize = 12.sp,
                            modifier = Modifier.padding(start = 4.dp).clickable { Store.openUrl(item.url) })
                    }
                }
                if (item.text.isNotBlank()) {
                    Text(item.text, fontSize = 13.sp, lineHeight = 18.sp,
                        color = eq().text2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 3.dp)) {
                    Text("${platName(item.platform)} · " +
                        (if (item.kind == "video") "${item.mediaCount.coerceAtLeast(1)} 段视频" else "${item.mediaCount.coerceAtLeast(1)} 张照片") +
                        " · ${fmtIso(item.capturedAt)}",
                        fontSize = 11.sp, color = eq().faint, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                if (item.status == "downloading" && taskProgress != null) {
                    val t = taskProgress
                    val pct = if (t.totalFiles > 0) ((t.doneFiles + t.skipped).toFloat() / t.totalFiles).coerceIn(0f, 1f) else 0.04f
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${t.doneFiles} / ${t.totalFiles} 个文件 · ${fmtBytes(t.bytes)}",
                            fontSize = 11.sp, color = eq().faint, modifier = Modifier.weight(1f))
                        Text("${(pct * 100).toInt()}%", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = eq().text2)
                    }
                    CouiProgress(pct, modifier = Modifier.fillMaxWidth().height(4.dp), color = OkColor)
                }
                if (item.error.isNotBlank()) {
                    Text(item.error,
                        color = if (item.status == "failed") ErrColor
                        else eq().faint,
                        fontSize = 10.sp, lineHeight = 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                }
                if (!selectMode && showActions) Row(modifier = Modifier.padding(top = 2.dp)) {
                    if (item.status == "captured" || item.status == "failed") {
                        CouiTextButton(onClick = {
                            scope.launch(Dispatchers.IO) { Store.tasks.downloadInbox(listOf(item.id)) }
                        }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text(if (item.status == "failed") "重试" else "下载",
                                color = eq().primaryContrast, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                    CouiTextButton(onClick = { Store.openUrl(item.url) },
                        contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text("↗ 原帖", fontSize = 12.sp, color = eq().text2) }
                    CouiTextButton(onClick = {
                        scope.launch(Dispatchers.IO) { Store.tasks.removeInbox(item.id) }
                    }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text("移除", fontSize = 12.sp, color = eq().faint) }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(t: TaskItem, inboxMeta: InboxItem? = null) {
    CouiCard(shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatBadge(t.platform)
                Spacer(Modifier.width(8.dp))
                Text(inboxMeta?.handle?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: shortUrl(t.url),
                    color = eq().text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                StatusPill(statusText(t.status), statusColor(t.status))
            }
            Text(inboxMeta?.text?.takeIf { it.isNotBlank() } ?: shortUrl(t.url),
                modifier = Modifier.padding(top = 8.dp), color = eq().text2,
                fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text("${platName(t.platform)} · ${if (t.totalFiles > 0) t.totalFiles else "?"} 个文件",
                modifier = Modifier.padding(top = 2.dp), color = eq().faint, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val pct = if (t.totalFiles > 0)
                ((t.doneFiles + t.skipped).toFloat() / t.totalFiles).coerceIn(0f, 1f)
            else if (t.status == "running") 0.04f else 0f
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${t.doneFiles} / ${if (t.totalFiles > 0) t.totalFiles else "?"} 个文件 · ${fmtBytes(t.bytes)}",
                    color = eq().faint, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text("${(pct * 100).toInt()}%", color = eq().text2,
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
            CouiProgress(pct, modifier = Modifier.fillMaxWidth().height(4.dp), color = OkColor)
            if (t.error.isNotBlank()) Text(t.error, color = ErrColor,
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
            if (t.message.isNotBlank()) Text(t.message, color = eq().faint,
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(eq().line))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CouiTextButton(onClick = { Store.openUrl(t.url) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("原帖", color = eq().text2, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                if (t.status == "queued" || t.status == "running")
                    CouiTextButton(onClick = { Store.tasks.cancel(t.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("取消") }
                if (t.status == "error" || t.status == "partial" || t.status == "canceled" || t.status == "done")
                    CouiTextButton(onClick = { Store.tasks.retry(t.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("重试") }
                if (t.status == "error" || t.status == "partial" || t.status == "canceled" || t.status == "done")
                    CouiTextButton(onClick = { Store.tasks.delete(t.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("删除") }
            }
        }
    }
}

@Composable
private fun TaskRow(t: TaskItem) {
    CouiCard {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusPill(statusText(t.status), statusColor(t.status))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(shortUrl(t.url), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${statusText(t.status)} · ${t.doneFiles} 文件" +
                        (if (t.skipped > 0) " · 跳过${t.skipped}" else "") +
                        (if (t.error.isNotBlank()) " · ${t.error}" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(6.dp))
            CouiTextButton(onClick = { Store.openUrl(t.url) },
                contentPadding = PaddingValues(4.dp)) { Text("↗") }
            if (t.status == "error" || t.status == "done" || t.status == "partial" || t.status == "canceled")
                CouiTextButton(onClick = { Store.tasks.retry(t.id) },
                    contentPadding = PaddingValues(4.dp)) { Text("↻") }
            CouiTextButton(onClick = { Store.tasks.delete(t.id) },
                contentPadding = PaddingValues(4.dp)) { Text("🗑") }
        }
    }
}

private fun shortUrl(u: String): String =
    u.removePrefix("https://").removePrefix("http://").removePrefix("www.")
