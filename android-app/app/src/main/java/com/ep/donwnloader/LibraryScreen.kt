package com.ep.donwnloader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------- COUI 素材库：时间网格 / 作者分组 ----------------
// 页面使用左对齐标题、常驻时间/作者切换、可横向滚动的实色筛选 chips 和不透明列表卡片。
// 时间视图按下载日期吸顶分组，素材维持 3 列网格；作者视图使用惰性作者/媒体行和分页。

/** 日期手风琴组：按下载日期聚合的媒体（key = LocalDate.toString，组内保持下载时间倒序）。 */
private data class DayGroup(val key: String, val label: String, val items: List<MediaItem>)

/** UTC ISO → 本地 LocalDate（兼容带 Z / 无时区两种格式，解析失败返回 null）。 */
private fun parseIsoLocalDate(iso: String): LocalDate? {
    if (iso.isBlank()) return null
    return runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate()
    }.recoverCatching {
        LocalDateTime.parse(iso.trim().take(19)).atZone(ZoneId.systemDefault()).toLocalDate()
    }.getOrNull()
}

private fun authorSavedAgo(iso: String): String {
    val instant = runCatching { Instant.parse(iso) }
        .recoverCatching {
            LocalDateTime.parse(iso.trim().replace(" ", "T").take(19))
                .atZone(ZoneId.systemDefault()).toInstant()
        }.getOrNull() ?: return "时间未知"
    val minutes = java.time.Duration.between(instant, Instant.now()).toMinutes().coerceAtLeast(0)
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 24 * 60 -> "${minutes / 60} 小时前"
        minutes < 48 * 60 -> "昨天"
        else -> fmtIso(iso)
    }
}

/** 平铺媒体（已按 sortBase 倒序、同帖连续）→ 帖子归并 → 日期分组。
 *  sortBase="downloaded"（2026-09-10 用户定型）：帖子归属日期 = 组内 MAX(downloaded_at)，
 *  缺失用发帖时间兜底——整帖同组不拆散，老帖重下载时整帖浮到最新日期组；
 *  sortBase="posted"（2026-09-11 新增，修正"老帖挤新日期组"）：按发帖时间归组，
 *  时间线即推文时间线，2024 年的老帖沉回 2024，不再霸占最近日期。
 *  组间按日期倒序硬排序，杜绝"9月6日插到昨天前面"的乱序（旧版按出现顺序建组的 bug）。 */
/** 日期解析失败的帖子统一归入此组（键名非 ISO，排序时映射为最小键恒排最后）。 */
private const val UNKNOWN_DAY_KEY = "unknown"

private fun groupByDownloadDay(rows: List<MediaItem>, sortBase: String = "downloaded"): List<DayGroup> {
    val today = LocalDate.now()
    val postMap = LinkedHashMap<Long, MutableList<MediaItem>>()
    rows.forEach { m -> postMap.getOrPut(m.postRowId) { mutableListOf() }.add(m) }
    val dayMap = HashMap<String, MutableList<MediaItem>>()
    postMap.values.forEach { items ->
        // 日期解析不出时归入「日期未知」组（排最后），不再冒充「今天」。
        // 旧实现用 today 兜底，会把没有发帖时间的帖子（IG / 本地导入 / 共享目录等）
        // 错标成今天，与「按发帖时间」语义直接冲突。
        val d: LocalDate? = if (sortBase == "posted") {
            parseIsoLocalDate(items.first().postTime)
        } else {
            items.mapNotNull { parseIsoLocalDate(it.downloadedAt) ?: parseIsoLocalDate(it.postTime) }
                .maxOrNull()
        }
        dayMap.getOrPut(d?.toString() ?: UNKNOWN_DAY_KEY) { mutableListOf() }.addAll(items)
    }
    val f = DateTimeFormatter.ofPattern("M月d日")
    val fY = DateTimeFormatter.ofPattern("yyyy年M月d日")
    return dayMap.entries
        // ISO yyyy-MM-dd 字符序 = 日期倒序；"unknown" 映射为空串 → 恒排最后
        .sortedByDescending { if (it.key == UNKNOWN_DAY_KEY) "" else it.key }
        .map { (key, items) ->
            if (key == UNKNOWN_DAY_KEY) {
                DayGroup(key, "日期未知", items)
            } else {
                val d = LocalDate.parse(key)
                val label = when {
                    d == today -> "今天"
                    d == today.minusDays(1) -> "昨天"
                    d.year == today.year -> d.format(f)
                    else -> d.format(fY)
                }
                DayGroup(key, label, items)
            }
        }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun LibraryScreen() {
    // 两级筛选：一级分类入口（来源/分组/类型，点击过渡展开二级选项）；二级为具体选项。
    var group by remember { mutableStateOf("time") }                // 分组方式：time=按下载日期 / author=按作者
    var sortBase by remember { mutableStateOf(Store.prefs.librarySort) }       // 时间视图排序基准：downloaded=下载时间 / posted=发帖时间（持久化）
    var origin by remember { mutableStateOf("") }                   // ''=全部来源；'edqiu'=Edqiu 同步导入
    var platform by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var mediaItems by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var dayGroups by remember { mutableStateOf<List<DayGroup>>(emptyList()) }
    var mediaOffset by remember { mutableStateOf(0) }
    var mediaHasMore by remember { mutableStateOf(false) }
    var loadingMoreMedia by remember { mutableStateOf(false) }
    // 时间视图已改为「通铺网格 + 吸顶日期」（2026-10-15），不再需要 expandedDays 手风琴状态
    // 作者分组状态
    var authors by remember { mutableStateOf<List<AuthorItem>>(emptyList()) }
    var authorOffset by remember { mutableStateOf(0) }
    var authorsHasMore by remember { mutableStateOf(false) }
    var loadingMoreAuthors by remember { mutableStateOf(false) }
    var expandedAuthorId by remember { mutableStateOf<Long?>(null) }
    var authorMedia by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var authorMediaOffset by remember { mutableStateOf(0) }
    var authorMediaHasMore by remember { mutableStateOf(false) }
    var loadingMoreAuthorMedia by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf(Stats(0, 0, 0, emptyMap())) }
    // 作者统计（2026-09-11 新增）：当前筛选下的作者排行数据 + 弹层开关 + 跨分组跳转待展开作者
    var authorStatRows by remember { mutableStateOf<List<AuthorStatRow>>(emptyList()) }
    var showAuthorStats by remember { mutableStateOf(false) }
    var pendingAuthorJump by remember { mutableStateOf<Long?>(null) }
    var selected by remember { mutableStateOf<MediaItem?>(null) }
    // 全屏查看器：同类型列表 + 起始下标（图片视图只含图片、视频视图只含视频）
    var viewer by remember { mutableStateOf<Pair<List<MediaItem>, Int>?>(null) }
    var reload by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var lastFilterKey by remember { mutableStateOf("") }
    // 长按批量删除：选中模式与已选集合
    var selectMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<Long>() }
    BackHandler(enabled = selectMode) {
        selectMode = false
        selectedIds.clear()
    }

    // mediaVersion：媒体入库/恢复/登记时自增（Store），素材库观察到变化立即重查，下载完成无需切页。
    // 筛选条件变化时重置手风琴（默认展开最新一组/收起作者）并置 loading 触发内容区过渡动画；
    // mediaVersion/reload 触发的重查静默刷新（不置 loading，避免下载完成时全屏闪动画）。
    LaunchedEffect(group, platform, type, origin, sortBase, searchQuery, reload, Store.mediaVersion) {
        val fk = "$group|$platform|$type|$origin|$sortBase|$searchQuery"
        val filterChanged = fk != lastFilterKey
        lastFilterKey = fk
        if (filterChanged) loading = true
        mediaOffset = 0
        mediaHasMore = false
        loadingMoreMedia = false
        authorOffset = 0
        authorsHasMore = false
        loadingMoreAuthors = false
        withContext(Dispatchers.IO) {
            if (group == "time") {
                // 时间视图首批最多 2000 条，列表末尾提供显式加载更多入口。
                val firstPage = Store.db.listMediaTime(platform, type, searchQuery, null, 0, 2000,
                    origin = origin, sortBase = sortBase)
                mediaItems = firstPage
                mediaOffset = firstPage.size
                mediaHasMore = firstPage.size == 2000
                dayGroups = groupByDownloadDay(firstPage, sortBase)
            } else {
                val firstAuthors = Store.db.listAuthors(platform, searchQuery, 0, 1000, perAuthor = 0, origin = origin)
                authors = firstAuthors
                authorOffset = firstAuthors.size
                authorsHasMore = firstAuthors.size == 1000
            }
            stats = Store.db.stats()
            // 作者统计排行（跟随平台/类型/来源筛选；与 stats 同步刷新，弹层打开即有数据）
            authorStatRows = Store.db.authorStats(platform, type, origin)
        }
        if (filterChanged) {
            expandedAuthorId = null
            // 作者统计弹层「查看素材」跨分组跳转：分组切换重置后恢复待展开的作者
            pendingAuthorJump?.let { expandedAuthorId = it }
            pendingAuthorJump = null
        }
        loading = false
    }
    // 作者分组 · 展开作者的全部作品：作者时间线——按发帖时间从新到旧分组（同发帖时间按 postRowId
    // 稳定序），同帖内保持图片序号顺序；展示为 3 列正方形网格
    LaunchedEffect(group, expandedAuthorId, platform, type, origin, searchQuery, reload, Store.mediaVersion) {
        val id = expandedAuthorId ?: return@LaunchedEffect
        if (group != "author") return@LaunchedEffect
        authorMediaOffset = 0
        authorMediaHasMore = false
        loadingMoreAuthorMedia = false
        withContext(Dispatchers.IO) {
            val rows = Store.db.listMediaTime(platform, type, searchQuery, id, 0, 300, origin = origin)
            val groups = LinkedHashMap<Long, MutableList<MediaItem>>()
            rows.forEach { m ->
                groups.getOrPut(m.postRowId) { mutableListOf() }.add(m)
            }
            authorMedia = groups.values
                .sortedWith(compareByDescending<List<MediaItem>> { it.first().postTime }
                    .thenByDescending { it.first().postRowId })
                .flatMap { g -> g.sortedBy { it.mediaIndex } }
            authorMediaOffset = rows.size
            authorMediaHasMore = rows.size == 300
        }
    }

    fun loadMoreAuthorMedia() {
        val id = expandedAuthorId ?: return
        if (!authorMediaHasMore || loadingMoreAuthorMedia) return
        loadingMoreAuthorMedia = true
        val offset = authorMediaOffset
        Store.scope.launch(Dispatchers.IO) {
            val page = Store.db.listMediaTime(platform, type, searchQuery, id, offset, 300, origin = origin)
            val groups = LinkedHashMap<Long, MutableList<MediaItem>>()
            (authorMedia + page).forEach { media -> groups.getOrPut(media.postRowId) { mutableListOf() }.add(media) }
            val sorted = groups.values
                .sortedWith(compareByDescending<List<MediaItem>> { it.first().postTime }
                    .thenByDescending { it.first().postRowId })
                .flatMap { it.sortedBy(MediaItem::mediaIndex) }
            withContext(Dispatchers.Main) {
                authorMedia = sorted
                authorMediaOffset += page.size
                authorMediaHasMore = page.size == 300
                loadingMoreAuthorMedia = false
            }
        }
    }

    fun loadMoreAuthors() {
        if (!authorsHasMore || loadingMoreAuthors) return
        loadingMoreAuthors = true
        val offset = authorOffset
        Store.scope.launch(Dispatchers.IO) {
            val page = Store.db.listAuthors(platform, searchQuery, offset, 1000, perAuthor = 0, origin = origin)
            withContext(Dispatchers.Main) {
                authors = authors + page
                authorOffset += page.size
                authorsHasMore = page.size == 1000
                loadingMoreAuthors = false
            }
        }
    }

    fun loadMoreMedia() {
        if (!mediaHasMore || loadingMoreMedia) return
        loadingMoreMedia = true
        val offset = mediaOffset
        Store.scope.launch(Dispatchers.IO) {
            val page = Store.db.listMediaTime(platform, type, searchQuery, null, offset, 2000,
                origin = origin, sortBase = sortBase)
            withContext(Dispatchers.Main) {
                mediaItems = mediaItems + page
                mediaOffset += page.size
                mediaHasMore = page.size == 2000
                dayGroups = groupByDownloadDay(mediaItems, sortBase)
                loadingMoreMedia = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(eq().bg)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        if (group == "author") {
            CouiCenteredPageHeader(
                title = "作者分组",
                subtitle = "${authorStatRows.size} 位作者 · ${stats.total} 项素材",
                sideWidth = 64.dp,
                leading = {
                    CouiTextButton(onClick = { group = "time"; loading = true },
                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹") }
                },
            )
        } else {
            CouiCenteredPageHeader(
                "素材库", "${stats.total} 项素材 · ${fmtBytes(stats.bytes)}",
                sideWidth = 32.dp,
                trailing = {
                    Box(Modifier.size(36.dp).clickable {
                        if (searchOpen) searchQuery = ""
                        searchOpen = !searchOpen
                    }, contentAlignment = Alignment.Center) {
                        TabIcon(CouiIconType.Search, eq().text2, Modifier.size(19.dp))
                    }
                },
            )
        }
        if (group == "author") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("按素材数量排序", color = eq().faint, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Row(Modifier.clip(CircleShape).background(eq().surface).padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TabIcon(CouiIconType.Storage, eq().text2, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("最多优先", color = eq().text2, fontSize = 12.sp)
                }
            }
        } else CouiCard(Modifier.padding(horizontal = 16.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StatCell("全部", stats.total, Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(30.dp).background(eq().line))
                    StatCell("图片", stats.byType["photo"] ?: 0, Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(30.dp).background(eq().line))
                    StatCell("视频", stats.byType["video"] ?: 0, Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(30.dp).background(eq().line))
                    StatCell("作者", authorStatRows.size, Modifier.weight(1f)) {
                        showAuthorStats = true
                    }
                }
            }
        }
        if (group == "time") {
        CouiSegmented(
            options = listOf("按时间", "按作者"),
            selected = if (group == "time") 0 else 1,
            onSelect = {
                if (it == 0) {
                    group = "time"
                } else {
                    // 作者设计页不展示来源/类型筛选；清空时间视图中隐藏的筛选，避免列表被隐式过滤。
                    platform = ""
                    type = ""
                    origin = ""
                    searchQuery = ""
                    searchOpen = false
                    group = "author"
                }
                loading = true
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (searchOpen) {
            CouiTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = "搜索作者或文案",
                singleLine = true,
            )
        }
        CouiCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("来源", modifier = Modifier.width(36.dp), fontSize = 12.sp,
                        fontWeight = FontWeight.Medium, color = eq().faint)
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CouiFilterChip("全部", platform.isBlank() && origin.isBlank()) {
                            platform = ""; origin = ""; loading = true
                        }
                        CouiFilterChip("X", platform == "twitter") {
                            platform = "twitter"; origin = ""; loading = true
                        }
                        CouiFilterChip("Instagram", platform == "instagram") {
                            platform = "instagram"; origin = ""; loading = true
                        }
                        CouiFilterChip("Bluesky", platform == "bluesky") {
                            platform = "bluesky"; origin = ""; loading = true
                        }
                        CouiFilterChip("Edqiu", origin == "edqiu") {
                            platform = ""; origin = if (origin == "edqiu") "" else "edqiu"; loading = true
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("类型", modifier = Modifier.width(36.dp), fontSize = 12.sp,
                        fontWeight = FontWeight.Medium, color = eq().faint)
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CouiFilterChip("全部", type.isBlank()) { type = ""; loading = true }
                        CouiFilterChip("图片", type == "photo") { type = "photo"; loading = true }
                        CouiFilterChip("视频", type == "video") { type = "video"; loading = true }
                    }
                }
            }
        }
        }
        // 批量删除操作栏（长按进入）
        if (selectMode) {
            CouiCard(Modifier.padding(horizontal = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val selectable = if (group == "time") mediaItems else authorMedia
                    Text("已选择 ${selectedIds.size} 项", fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, color = eq().text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CouiButton("全选", onClick = {
                            selectedIds.clear()
                            selectable.forEach { selectedIds.add(it.id) }
                        }, enabled = selectable.isNotEmpty(), kind = ButtonKind.Ghost,
                            modifier = Modifier.weight(1f))
                        CouiButton("取消", onClick = {
                            selectMode = false
                            selectedIds.clear()
                        }, kind = ButtonKind.Ghost, modifier = Modifier.weight(1f))
                        CouiButton("删除", onClick = {
                            val ids = selectedIds.toList()
                            Store.scope.launch(Dispatchers.IO) {
                                ids.forEach { Store.db.deleteMedia(it) }
                                reload++
                                Store.tasks.toast.value = "已删除 ${ids.size} 项（回收站可恢复）"
                            }
                            selectMode = false
                            selectedIds.clear()
                        }, enabled = selectedIds.isNotEmpty(), modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 内容：分类/筛选切换过渡动画（淡入 + 轻微上滑）包住 骨架/空态/两种分组手风琴
        AnimatedContent(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            targetState = "$group|$platform|$type|$origin|$sortBase|$searchQuery",
            transitionSpec = {
                (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 22 }) togetherWith
                    fadeOut(tween(160))
            },
            label = "libFilter",
        ) { filterKey ->
            val showingTime = filterKey.startsWith("time|")
            when {
                loading -> SkeletonList()
                showingTime && dayGroups.isEmpty() ->
                    EmptyHint(platform.isNotBlank() || type.isNotBlank() || origin.isNotBlank())
                !showingTime && authors.isEmpty() ->
                    EmptyHint(platform.isNotBlank() || type.isNotBlank() || origin.isNotBlank())
                showingTime -> StickyGridList(
                    groups = dayGroups,
                    sortBase = sortBase,
                    onToggleSort = {
                        sortBase = if (sortBase == "downloaded") "posted" else "downloaded"
                        Store.prefs.librarySort = sortBase
                    },
                    onOpenAuthors = {
                        platform = ""
                        type = ""
                        origin = ""
                        searchQuery = ""
                        searchOpen = false
                        group = "author"
                        loading = true
                    },
                    authorCount = stats.authors,
                    selectMode = selectMode,
                    selectedIds = selectedIds,
                    hasMore = mediaHasMore,
                    loadingMore = loadingMoreMedia,
                    onLoadMore = { loadMoreMedia() },
                    onClick = { m ->
                        if (selectMode) {
                            if (m.id in selectedIds) selectedIds.remove(m.id) else selectedIds.add(m.id)
                        } else {
                            // 点击直接进全屏查看器：当前上下文内筛出同类型（图片只看图片 / 视频只看视频）
                            val src = if (group == "time") mediaItems else authorMedia
                            val same = src.filter { it.mediaType == m.mediaType }
                            val idx = same.indexOfFirst { it.id == m.id }
                            if (idx >= 0) viewer = same to idx
                        }
                    },
                    onLongClick = { m ->
                        if (!selectMode) { selectMode = true; selectedIds.clear() }
                        if (m.id in selectedIds) selectedIds.remove(m.id) else selectedIds.add(m.id)
                    },
                )
                else -> AuthorAccordion(
                    authors = authors,
                    expandedId = expandedAuthorId,
                    authorMedia = authorMedia,
                    selectMode = selectMode,
                    selectedIds = selectedIds,
                    authorMediaHasMore = authorMediaHasMore,
                    loadingMoreAuthorMedia = loadingMoreAuthorMedia,
                    onLoadMoreAuthorMedia = { loadMoreAuthorMedia() },
                    authorsHasMore = authorsHasMore,
                    loadingMoreAuthors = loadingMoreAuthors,
                    onLoadMoreAuthors = { loadMoreAuthors() },
                    onToggle = { id -> expandedAuthorId = if (expandedAuthorId == id) null else id },
                    onClick = { m ->
                        if (selectMode) {
                            if (m.id in selectedIds) selectedIds.remove(m.id) else selectedIds.add(m.id)
                        } else {
                            // 点击直接进全屏查看器：当前上下文内筛出同类型（图片只看图片 / 视频只看视频）
                            val src = if (group == "time") mediaItems else authorMedia
                            val same = src.filter { it.mediaType == m.mediaType }
                            val idx = same.indexOfFirst { it.id == m.id }
                            if (idx >= 0) viewer = same to idx
                        }
                    },
                    onLongClick = { m ->
                        if (!selectMode) { selectMode = true; selectedIds.clear() }
                        if (m.id in selectedIds) selectedIds.remove(m.id) else selectedIds.add(m.id)
                    },
                )
            }
        }
    }

    // 作者统计弹层：副标题标注当前生效的筛选，行点击跳转到作者分组视图并展开该作者
    if (showAuthorStats) {
        val filterLabel = listOfNotNull(
            if (origin == "edqiu") "Edqiu" else when (platform) {
                "twitter" -> "X"; "instagram" -> "IG"; "bluesky" -> "Bluesky"; else -> null
            },
            when (type) { "photo" -> "图片"; "video" -> "视频"; else -> null },
        ).joinToString(" · ")
        AuthorStatsSheet(
            rows = authorStatRows,
            filterLabel = filterLabel,
            onDismiss = { showAuthorStats = false },
            onOpenAuthor = { id ->
                showAuthorStats = false
                if (group == "author") {
                    expandedAuthorId = id
                } else {
                    platform = ""
                    type = ""
                    origin = ""
                    searchQuery = ""
                    searchOpen = false
                    group = "author"
                    pendingAuthorJump = id
                }
            },
        )
    }

    // 详情与操作弹层：从查看器 ⋮「详情与操作」进入，保留播放/分享/复制链接/原帖/作者/删除
    selected?.let { m ->
        MediaSheet(m,
            onDismiss = { selected = null },
            onPlay = {
                // 播放：回到全屏查看器（当前上下文的全部视频，以该视频为起点）
                val src = if (group == "time") mediaItems else authorMedia
                val videos = src.filter { it.mediaType == "video" }
                val idx = videos.indexOfFirst { it.id == m.id }
                selected = null
                if (idx >= 0) viewer = videos to idx
            },
            onShare = { shareMedia(m) },
            onCopyLink = { copyLink(m) },
            onDeleted = {
                Store.scope.launch(Dispatchers.IO) {
                    Store.db.deleteMedia(m.id)
                    reload++
                }
                selected = null
            })
    }
    // 全屏查看器：图片/视频共用竖滑分页，传入列表已按类型过滤
    viewer?.let { (items, idx) ->
        MediaViewerDialog(
            items = items,
            initialIndex = idx,
            onDismiss = { viewer = null },
            onShowDetails = { m -> selected = m },
        )
    }
}

/** 分享媒体文件（FileProvider 授权给任意 App）。外部共享路径先异步物化到本 App cache
 *  （root 通道 su cat 单文件），落盘后才拉起系统分享；自有路径直接可用零等待。 */
fun shareMedia(m: MediaItem) {
    val ctx = Store.appContext
    val local = File(m.filePath)
    if (local.isFile) {
        doShare(ctx, local, m)
        return
    }
    Store.tasks.toast.value = "正在准备文件…"
    Store.scope.launch(Dispatchers.IO) {
        val f = ContentAccess.local(m.filePath)
        if (f == null) {
            Store.tasks.toast.value = "文件不可用（Root 通道读取失败）：${local.name}"
        } else {
            kotlinx.coroutines.withContext(Dispatchers.Main) { doShare(ctx, f, m) }
        }
    }
}

private fun doShare(ctx: android.content.Context, f: File, m: MediaItem) {
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            ctx, "${ctx.packageName}.fileprovider", f)
        val type = if (m.mediaType == "video") "video/*" else "image/*"
        val send = Intent(Intent.ACTION_SEND).apply {
            this.type = type
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "@${m.handle} 的素材")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, "分享素材").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Store.tasks.toast.value = "分享失败：${it.message}"
    }
}

/** 复制帖子链接到剪贴板。 */
fun copyLink(m: MediaItem) {
    val ctx = Store.appContext
    // 本地导入 / 共享目录的普通文件没有原帖链接，避免静默复制一个空串
    if (m.postUrl.isBlank()) {
        Store.tasks.toast.value = "该素材没有原帖链接"
        return
    }
    runCatching {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("post link", m.postUrl))
        Store.tasks.toast.value = "已复制帖子链接"
    }
}

/** 骨架屏：日期手风琴加载占位（组头条 + 两张帖子卡），呼吸明暗脉冲与流光进度同节奏。 */
@Composable
private fun SkeletonList() {
    val c = eq()
    val trans = rememberInfiniteTransition(label = "sk")
    val a by trans.animateFloat(
        initialValue = 0.75f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
        label = "skA")
    LazyColumn(
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Box(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                .width(120.dp).height(18.dp).clip(RoundedCornerShape(8.dp))
                .background(c.fill.copy(alpha = a)))
        }
        items(8) {
            Box(Modifier.fillMaxWidth().height(116.dp).clip(RoundedCornerShape(14.dp))
                .background(c.surface2.copy(alpha = a)))
        }
    }
}

/** 统计块单元格：数字 + 标签居中；onClick 非空时可点（标签带 ▸ 提示，如「作者统计」入口格）。 */
@Composable
private fun StatCell(label: String, count: Int, modifier: Modifier = Modifier,
                     onClick: (() -> Unit)? = null) {
    val c = eq()
    Column(modifier.then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$count", fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = c.text)
        Text(if (onClick != null) "$label ›" else label,
            fontSize = 12.sp, lineHeight = 16.sp, color = c.faint)
    }
}

/** COUI sticky date separator: solid elevated-neutral strip with date and count. */
@Composable
private fun DateStickyHeader(
    label: String,
    dateKey: String,
    count: Int,
    sortBase: String,
    onToggleSort: () -> Unit,
) {
    val c = eq()
    val dateSuffix = runCatching {
        LocalDate.parse(dateKey).format(DateTimeFormatter.ofPattern("M月d日"))
    }.getOrDefault("")
    Column(Modifier.fillMaxWidth().background(c.bg).padding(horizontal = 4.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("下载日期", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = c.faint,
                modifier = Modifier.weight(1f))
            Text(if (sortBase == "downloaded") "↓ 下载时间" else "↓ 发布时间",
                color = c.primaryContrast, fontSize = 11.sp,
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onToggleSort)
                    .padding(horizontal = 8.dp, vertical = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (dateSuffix.isBlank()) label else "$label · $dateSuffix",
                fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
                color = c.text, modifier = Modifier.weight(1f))
            Text("$count 项", fontSize = 12.sp, color = c.faint)
        }
    }
}

@Composable
private fun AuthorHeader(author: AuthorItem, expanded: Boolean, onToggle: () -> Unit) {
    val c = eq()
    val avatarBg = when (author.platform) {
        "instagram" -> Color(0xFFE0EFFF)
        "bluesky" -> Color(0xFFE5F4F0)
        "twitter" -> c.surface2
        else -> Color(0xFFFFF1D6)
    }
    val avatarText = when (author.platform) {
        "instagram" -> c.primaryContrast
        "bluesky" -> Color(0xFF11634F)
        "twitter" -> c.text2
        else -> Color(0xFF8A5200)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(avatarBg), contentAlignment = Alignment.Center) {
            if (author.avatarUrl.isNotBlank()) AsyncImage(
                model = author.avatarUrl, contentDescription = null,
                contentScale = ContentScale.Crop, imageLoader = Store.imageLoader,
                modifier = Modifier.fillMaxSize())
            else Text(author.handle.take(1).uppercase().ifBlank { "?" },
                color = avatarText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text("@${author.handle}", fontSize = 14.sp,
                lineHeight = 19.sp, color = c.text, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${platName(author.platform)} · 最近保存 ${authorSavedAgo(author.latestTime)}", fontSize = 11.sp,
                lineHeight = 15.sp, color = c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${author.mediaCount}", fontSize = 16.sp, color = c.text, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(2.dp))
            Text("项", fontSize = 11.sp, color = c.faint)
        }
        TabIcon(CouiIconType.ChevronRight, c.faint,
            Modifier.padding(start = 8.dp).size(16.dp).rotate(if (expanded) 90f else 0f))
    }
}

/** 作者列表：卡片仅承载分组标题，素材行作为同一 LazyColumn 的独立项惰性呈现。 */
/** 作者手风琴（分组=作者）：作者卡（头像+显示名+@handle·项数+旋转箭头）点击展开/收起；
 *  展开区为该作者作品的 3 列正方形网格（发帖时间倒序、同帖连续、组内序号正序）。 */
@Composable
private fun AuthorAccordion(
    authors: List<AuthorItem>,
    expandedId: Long?,
    authorMedia: List<MediaItem>,
    selectMode: Boolean,
    selectedIds: List<Long>,
    authorMediaHasMore: Boolean,
    loadingMoreAuthorMedia: Boolean,
    onLoadMoreAuthorMedia: () -> Unit,
    authorsHasMore: Boolean,
    loadingMoreAuthors: Boolean,
    onLoadMoreAuthors: () -> Unit,
    onToggle: (Long) -> Unit,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        authors.forEach { author ->
            val isExpanded = expandedId == author.id
            item(key = "author_${author.id}") {
                CouiCard(Modifier.animateItem()) {
                    AuthorHeader(author, isExpanded) { onToggle(author.id) }
                }
            }
            if (isExpanded && authorMedia.isEmpty()) {
                item(key = "author_${author.id}_empty") {
                    CouiCard {
                        Text("该作者暂无此类素材", color = eq().faint,
                            modifier = Modifier.fillMaxWidth().padding(16.dp))
                    }
                }
            } else if (isExpanded) {
                val rows = authorMedia.chunked(3)
                items(rows.size, key = { index -> "author_${author.id}_media_${rows[index].first().id}" }) { index ->
                    val row = rows[index]
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { media ->
                            Box(Modifier.weight(1f)) {
                                MediaCell(media,
                                    selected = selectMode && media.id in selectedIds,
                                    onClick = { onClick(media) },
                                    onLongClick = { onLongClick(media) })
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (authorMediaHasMore || loadingMoreAuthorMedia) {
                    item(key = "author_${author.id}_media_more") {
                        CouiButton(if (loadingMoreAuthorMedia) "加载中…" else "加载更多素材",
                            onClick = onLoadMoreAuthorMedia,
                            enabled = authorMediaHasMore && !loadingMoreAuthorMedia,
                            kind = ButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (authorsHasMore || loadingMoreAuthors) {
            item(key = "authors_load_more") {
                CouiButton(if (loadingMoreAuthors) "加载中…" else "加载更多作者",
                    onClick = onLoadMoreAuthors, enabled = authorsHasMore && !loadingMoreAuthors,
                    kind = ButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** 时间视图（2026-10-15 排版重构）：3 列网格通铺 + 日期分隔条吸顶。
 *  与旧「日期手风琴」的区别：不再逐日点开/收起，滚动即浏览全部，日期条滚动时吸顶常驻。
 *  长按批量选择、点击详情、视频 ▶ / Edqiu E 角标全部沿用 MediaCell，功能不变。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickyGridList(
    groups: List<DayGroup>,
    sortBase: String,
    onToggleSort: () -> Unit,
    onOpenAuthors: () -> Unit,
    authorCount: Int,
    selectMode: Boolean,
    selectedIds: List<Long>,
    hasMore: Boolean,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        groups.forEach { g ->
            stickyHeader(key = "sh_" + g.key) {
                DateStickyHeader(g.label, g.key, g.items.size, sortBase, onToggleSort)
            }
            if (g.items.isNotEmpty()) item(key = "feature_${g.key}_${g.items.first().id}") {
                MediaCell(g.items.first(), tileAspectRatio = 2.05f,
                    selected = selectMode && g.items.first().id in selectedIds,
                    onClick = { onClick(g.items.first()) },
                    onLongClick = { onLongClick(g.items.first()) })
            }
            val rows = g.items.drop(1).chunked(2)
            items(rows.size, key = { ri -> "r_${g.key}_${rows[ri].first().id}" }) { ri ->
                val row = rows[ri]
                Row(Modifier.fillMaxWidth().animateItem(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { media ->
                        Box(Modifier.weight(1f)) {
                            MediaCell(media, selected = selectMode && media.id in selectedIds,
                                onClick = { onClick(media) }, onLongClick = { onLongClick(media) })
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        item(key = "author_directory_entry") {
            CouiCard(shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.fillMaxWidth().clickable(onClick = onOpenAuthors).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(eq().primarySoft),
                        contentAlignment = Alignment.Center) {
                        TabIcon(CouiIconType.Account, eq().primaryContrast, Modifier.size(19.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text("按作者浏览", color = eq().text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("$authorCount 位作者 · 分组查看已保存素材", color = eq().faint,
                            fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TabIcon(CouiIconType.ChevronRight, eq().faint, Modifier.size(16.dp))
                }
            }
        }
        if (hasMore || loadingMore) {
            item(key = "media_load_more") {
                CouiButton(if (loadingMore) "加载中…" else "加载更多素材", onClick = onLoadMore,
                    enabled = hasMore && !loadingMore, kind = ButtonKind.Ghost,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun EmptyHint(filtered: Boolean) {
    if (filtered) {
        EmptyState(icon = "🔍", title = "没有符合条件的素材",
            hint = "试试切换平台或类型筛选")
    } else {
        EmptyState(icon = "🖼️", title = "素材库还空着",
            hint = "下载的图片和视频会自动归档到这里",
            actionText = "去下载页", onAction = { Store.selectedTab = 0 })
    }
}

/** 解析媒体封面：图片直接取原图；视频取缩略图，缺失/失效时在后台补抽帧并回写数据库。
 *  外部共享路径（root 直读登记的原路径）：图片走 su 流降采样缩略图（.thumbs_ext 持久位），
 *  网格不物化原图；视频由 VideoThumbs.ensure 按需单文件物化后抽帧。 */
@Composable
private fun rememberVideoCover(m: MediaItem): File? {
    if (m.mediaType != "video") {
        if (File(m.filePath).isFile) {
            return remember(m.filePath) { File(m.filePath) }
        }
        if (!ContentAccess.isForeign(m.filePath)) return null
        // 外部图片：先查持久缩略图，没有则 su 流生成（IO 线程）
        val cached = remember(m.filePath) { ContentAccess.thumbOutFile(m.filePath)?.takeIf { it.isFile && it.length() > 0L } }
        val state = remember(m.filePath) { mutableStateOf(cached) }
        LaunchedEffect(m.filePath) {
            if (state.value == null) {
                val t = withContext(Dispatchers.IO) { ContentAccess.imageThumb(m.filePath) }
                if (t != null) state.value = t
            }
        }
        return state.value
    }
    val state = remember(m.id, m.filePath, m.thumbPath) {
        mutableStateOf(VideoThumbs.resolve(m))
    }
    LaunchedEffect(m.id, m.filePath, m.thumbPath) {
        if (state.value == null) {
            val t = withContext(Dispatchers.IO) { VideoThumbs.ensure(m) }
            if (t != null) state.value = t
        }
    }
    return state.value
}

/** 媒体格子：封面（图片用原图，视频用抽帧缩略图）+ 视频角标 + 中性细描边；支持长按批量选择。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaCell(m: MediaItem, selected: Boolean = false, onClick: () -> Unit,
              onLongClick: (() -> Unit)? = null, tileAspectRatio: Float = 1f) {
    val ctx = LocalContext.current
    val c = eq()
    val cover = rememberVideoCover(m)
    Box(
        Modifier.aspectRatio(tileAspectRatio).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .then(
                if (onLongClick != null)
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                else Modifier.clickable(onClick = onClick))
            .semantics {
                val kind = if (m.mediaType == "video") "视频" else "图片"
                contentDescription = "$kind: ${m.authorName.ifBlank { m.handle }}, ${m.postText.take(80)}"
            },
    ) {
        if (cover != null) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(cover).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                imageLoader = Store.imageLoader,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(if (m.mediaType == "video") "🎬" else "🖼",
                modifier = Modifier.align(Alignment.Center), fontSize = 30.sp)
        }
        if (m.mediaType == "video") {
            Text("▶",
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(5.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp))
        }
        // 来源角标：Edqiu 同步导入的素材（时间/作者视图共用此 Cell）
        if (m.origin == "edqiu") {
            Text("E",
                color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                    .background(Color(0x88000000), RoundedCornerShape(5.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp))
        }
        if (selected) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            Box(Modifier.size(26.dp).clip(CircleShape).background(c.accent)
                .align(Alignment.Center), contentAlignment = Alignment.Center) {
                Text("✓", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** 素材详情：实色底部弹层（封面 + 信息 + 操作）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaSheet(
    m: MediaItem,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onCopyLink: () -> Unit,
    onDeleted: () -> Unit,
) {
    val c = eq()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
        contentColor = c.text,
        scrimColor = Color.Black.copy(alpha = 0.36f),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp)
                .background(c.line, RoundedCornerShape(2.dp)))
        },
    ) {
        // 竖版媒体封面曾把弹层撑到超屏（fillMaxWidth+Fit 无高度上限），底部按钮排被推出屏幕
        // 无法点击——封面限高 + 整体可滚动双保险（2026-09-10 修）
        Column(Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 34.dp)) {
            val cover = rememberVideoCover(m)
            if (cover != null) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(cover).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    imageLoader = Store.imageLoader,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
                        .clip(RoundedCornerShape(18.dp)),
                )
                Spacer(Modifier.height(14.dp))
            }
            Text("@${m.handle}", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text("${platName(m.platform)} · ${if (m.mediaType == "video") "视频" else "图片"} · ${fmtIso(m.postTime)}",
                style = MaterialTheme.typography.labelSmall, color = c.faint)
            if (m.postText.isNotBlank()) {
                Text(m.postText, style = MaterialTheme.typography.bodySmall, color = c.text2,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
            }
            Text("文件：${m.ext} · ${fmtBytes(m.fileSize)}",
                style = MaterialTheme.typography.labelSmall, color = c.faint,
                modifier = Modifier.padding(top = 4.dp))
            if (m.origin == "edqiu") {
                Text("来源：Edqiu 导入",
                    style = MaterialTheme.typography.labelSmall, color = c.faint,
                    modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m.mediaType == "video") {
                    CouiButton("▶ 播放", onClick = onPlay, modifier = Modifier.weight(1f))
                }
                CouiButton("⤴ 分享", onClick = onShare, modifier = Modifier.weight(1f))
                CouiButton("↗ 原帖", onClick = { Store.openUrl(m.postUrl) },
                    kind = ButtonKind.Ghost, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CouiButton("⧉ 复制链接", onClick = onCopyLink,
                    kind = ButtonKind.Ghost, modifier = Modifier.weight(1f))
                CouiButton("@ 作者", onClick = { Store.openUrl(m.profileUrl) },
                    kind = ButtonKind.Ghost, modifier = Modifier.weight(1f))
                CouiButton("删除", onClick = onDeleted,
                    kind = ButtonKind.Ghost, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** 作者统计弹层（2026-09-11 新增）：当前筛选下按素材数排行的作者榜。
 *  汇总行 = 作者数/素材总数/总容量（+当前筛选）；每行 = 头像 + 名字 + 图/视拆分 +
 *  素材数/容量 + 主色占比条（以榜首为基准），点行跳到作者分组视图并展开该作者。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthorStatsSheet(
    rows: List<AuthorStatRow>,
    filterLabel: String,
    onDismiss: () -> Unit,
    onOpenAuthor: (Long) -> Unit,
) {
    val c = eq()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val totalItems = rows.sumOf { it.mediaCount }
    val totalBytes = rows.sumOf { it.bytes }
    val maxCnt = rows.maxOfOrNull { it.mediaCount } ?: 0
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
        contentColor = c.text,
        scrimColor = Color(0x66000000),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp)
                .background(if (c.isDark) Color(0xFF3A4A6E) else Color(0xFFC3CDE2), RoundedCornerShape(2.dp)))
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            Text("作者统计", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, color = c.text)
            Text(
                "${rows.size} 位作者 · $totalItems 项素材 · ${fmtBytes(totalBytes)}" +
                    if (filterLabel.isNotBlank()) " · $filterLabel" else "",
                style = MaterialTheme.typography.labelSmall, color = c.faint,
                modifier = Modifier.padding(top = 2.dp))
            if (rows.isEmpty()) {
                Text("当前筛选下还没有作者素材",
                    style = MaterialTheme.typography.bodySmall, color = c.faint,
                    modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(max = 430.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(rows, key = { it.id }) { r ->
                        AuthorStatRowItem(r, maxCnt, onClick = { onOpenAuthor(r.id) })
                    }
                }
            }
        }
    }
}

/** 作者统计排行行：头像 + 名字/@handle·图视拆分 + 素材数/容量，下方主色占比条（榜首=满格）。 */
@Composable
private fun AuthorStatRowItem(r: AuthorStatRow, maxCount: Int, onClick: () -> Unit) {
    val c = eq()
    Column(Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(10.dp))
        .clickable(onClick = onClick)
        .padding(horizontal = 2.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)) {
                if (r.avatarUrl.isNotBlank()) AsyncImage(
                    model = r.avatarUrl, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    imageLoader = Store.imageLoader,
                    modifier = Modifier.fillMaxSize())
                else Text(r.handle.take(1).uppercase().ifBlank { "?" },
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name.ifBlank { r.handle },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                val split = buildString {
                    append("@").append(r.handle)
                    if (r.photoCount > 0) append(" · 图 ").append(r.photoCount)
                    if (r.videoCount > 0) append(" · 视 ").append(r.videoCount)
                    if (r.postCount > 0) append(" · ").append(r.postCount).append(" 帖")
                }
                Text(split, style = MaterialTheme.typography.labelSmall,
                    color = c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${r.mediaCount} 项", fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold, color = c.text)
                Text(fmtBytes(r.bytes), fontSize = 10.sp, color = c.faint)
            }
        }
        Spacer(Modifier.height(5.dp))
        Box(Modifier.fillMaxWidth().height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(c.line.copy(alpha = 0.45f))) {
            val frac = if (maxCount <= 0) 0f else
                (r.mediaCount.toFloat() / maxCount).coerceIn(0.04f, 1f)
            Box(Modifier.fillMaxWidth(frac).fillMaxHeight()
                .background(c.accent.copy(alpha = 0.75f)))
        }
    }
}
