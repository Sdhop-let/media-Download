package com.ep.donwnloader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private data class ProxyDisplayNode(
    val title: String,
    val detail: String,
    val latency: String,
    val state: String,
    val selected: Boolean,
    val type: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxyScreen() {
    val ctx = LocalContext.current
    val cands by Store.proxy.cands.collectAsState()
    val testing by Store.proxy.testing.collectAsState()
    val logs by Store.proxy.logs.collectAsState()
    val lastError by Store.proxy.lastError.collectAsState()
    val envStatus by Store.proxy.envStatus.collectAsState()
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(Store.prefs.proxyMode) }
    var manual by remember { mutableStateOf(Store.prefs.manualProxy) }
    var revealManualCredentials by remember { mutableStateOf(false) }
    val maskProxyCredentials = remember {
        VisualTransformation { input ->
            TransformedText(AnnotatedString(ProxyUrl.maskCredentials(input.text)), OffsetMapping.Identity)
        }
    }
    var autoOpt by remember { mutableStateOf(Store.prefs.autoOptimize) }
    var interval by remember { mutableStateOf(Store.prefs.intervalMin.toString()) }
    var intervalDraft by remember { mutableStateOf(Store.prefs.intervalMin.toString()) }
    var intervalDialogOpen by remember { mutableStateOf(false) }
    var logsOpen by remember { mutableStateOf(false) }
    var pasteOpen by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var urlOpen by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { Store.proxy.refreshLogs() }

    // 从文件选择器读入 Clash 配置并导入
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val text = runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > 1_048_576) throw IllegalArgumentException("配置文件超过 1 MiB 上限")
                            out.write(buffer, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    }
                }.getOrElse { error ->
                    Store.proxy.toast.value = error.message ?: "文件读取失败"
                    null
                }.orEmpty()
                if (text.isNotBlank()) Store.proxy.importClash(text)
                else Store.proxy.toast.value = "文件为空或无法读取"
            }
        }
    }

    val c = eq()
    val actualRoute = Store.proxy.currentRoute()
    val actualRouteParsed = actualRoute?.let { ProxyUrl.parse(it) }
    val currentCandidate = when {
        mode == "direct" -> cands.firstOrNull { it.type == "direct" }
        actualRouteParsed != null -> cands.firstOrNull {
            it.type != "direct" && it.host == actualRouteParsed.host && it.port == actualRouteParsed.port
        }
        actualRoute == null -> cands.firstOrNull { it.type == "direct" }
        else -> null
    }
    val currentLatency = Store.proxy.currentRouteLatency()?.toInt()?.let { "$it ms" } ?: "延迟 —"
    val currentSpeed = if (Store.proxy.lastTestThroughput) Store.proxy.currentRouteSpeed()
        ?.let { " · ${"%.1f".format(it)} Mbps" }.orEmpty() else ""
    val currentScheme = when {
        mode == "direct" || currentCandidate?.type == "direct" -> "直连"
        mode == "manual" -> actualRouteParsed?.scheme?.uppercase() ?: "HTTP"
        else -> actualRouteParsed?.scheme?.uppercase() ?: "HTTP"
    }
    val hasActiveRoute = Store.proxy.currentRouteVerified()
    val displayNodes = cands.map { candidate ->
        val isSelected = when {
            candidate.type == "direct" -> actualRoute == null
            actualRouteParsed != null -> actualRouteParsed.host == candidate.host && actualRouteParsed.port == candidate.port
            else -> false
        } && candidate.alive
        ProxyDisplayNode(
            title = if (candidate.type == "direct") "直连" else candidate.source.ifBlank { "代理节点" },
            detail = if (candidate.type == "direct") "不经过代理"
                else "${candidate.label()} · ${candidate.type.uppercase()}",
            latency = candidate.latencyMs?.toInt()?.let { "$it ms" } ?: "— ms",
            state = when {
                isSelected -> "使用中"
                candidate.alive -> "可用"
                candidate.lastTested.isNotBlank() -> "不可用"
                else -> "待测"
            },
            selected = isSelected,
            type = candidate.type,
        )
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(c.bg),
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            CouiCenteredPageHeader(
                title = "代理",
                subtitle = "自动检测网络路线并优选节点",
                sideWidth = 48.dp,
                trailing = {
                    Box(Modifier.size(40.dp).background(c.surface, CircleShape)
                        .clickable(enabled = !testing) {
                            scope.launch(Dispatchers.IO) { Store.proxy.detectAndTest("手动检测") }
                        }, contentAlignment = Alignment.Center) {
                        TabIcon(CouiIconType.Refresh, c.text2, Modifier.size(18.dp))
                    }
                },
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        lastError?.let { err ->
            item {
                CouiCard(topStripe = c.err) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("⚠", color = c.errText, fontSize = 16.sp)
                        Text(err, style = MaterialTheme.typography.bodySmall,
                            color = c.text, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                        val canRetry = Store.prefs.proxyMode != "manual" || Store.prefs.manualProxy.isNotBlank()
                        CouiButton(if (canRetry) "重试" else "先填写地址", onClick = {
                            scope.launch(Dispatchers.IO) {
                                if (Store.prefs.proxyMode == "manual") Store.proxy.detectAndTest("手动重试")
                                else Store.proxy.detectAndTest("错误重试")
                            }
                        }, enabled = canRetry, kind = ButtonKind.Ghost)
                    }
                }
            }
        }
        item {
            CouiCard(shape = RoundedCornerShape(21.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).background(c.primarySoft, RoundedCornerShape(18.dp)),
                            contentAlignment = Alignment.Center) {
                            TabIcon(CouiIconType.Router, c.primaryContrast, Modifier.size(20.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        StatusPill(
                            when {
                                testing -> "检测中"
                                lastError != null || !hasActiveRoute -> "连接异常"
                                mode == "direct" -> "直连模式"
                                mode == "manual" -> "手动代理已验证"
                                else -> "连接正常"
                            },
                            when {
                                testing -> c.primaryContrast
                                lastError != null || !hasActiveRoute -> c.errText
                                mode == "direct" -> c.text2
                                else -> c.ok
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("当前优选路线", color = c.faint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(when (mode) {
                        "direct" -> "直连（不走代理）"
                        "manual" -> Store.prefs.manualProxy.trim().let { raw ->
                            ProxyUrl.parse(raw)?.display() ?: if (raw.isBlank()) "未配置地址" else "代理格式无效"
                        }
                        else -> Store.proxy.bestLabel()
                    }, modifier = Modifier.padding(top = 2.dp), color = c.text,
                        fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (mode == "direct") "直连模式" else "$currentScheme 代理",
                            color = c.text2, fontSize = 12.sp)
                        Text("  ·  ", color = c.faint, fontSize = 12.sp)
                        Text(currentLatency, color = c.text2, fontSize = 12.sp)
                        if (currentSpeed.isNotBlank()) {
                            Text("  ·  ", color = c.faint, fontSize = 12.sp)
                            Text(currentSpeed.trim().removePrefix("· "), color = c.text2, fontSize = 12.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (envStatus != null) envStatus!! else if (hasActiveRoute) "当前网络路线已就绪" else "尚无可用网络路线",
                            color = c.faint, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TabIcon(CouiIconType.Shield, if (hasActiveRoute) c.ok else c.faint, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (mode == "auto") "自动优选中" else if (mode == "manual") "手动指定" else "直连模式",
                                color = if (hasActiveRoute) c.ok else c.faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Column {
                SectionTitle("工作模式", Modifier.padding(horizontal = 4.dp))
                CouiSegmented(
                    options = listOf("自动优选", "手动", "直连"),
                    selected = when (mode) { "manual" -> 1; "direct" -> 2; else -> 0 },
                    onSelect = { i ->
                        val v = when (i) { 1 -> "manual"; 2 -> "direct"; else -> "auto" }
                        mode = v
                        Store.proxy.setMode(v, if (v == "manual") manual else null)
                    },
                )
                if (mode == "manual") {
                    Spacer(Modifier.height(12.dp))
                    Text("手动代理地址", style = MaterialTheme.typography.labelMedium,
                        color = c.text, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    CouiTextField(value = manual, onValueChange = { manual = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "http://127.0.0.1:7897 或 socks5://10.0.2.2:7890",
                        singleLine = true,
                        visualTransformation = if (revealManualCredentials) VisualTransformation.None else maskProxyCredentials)
                    CouiTextButton(onClick = { revealManualCredentials = !revealManualCredentials }) {
                        Text(if (revealManualCredentials) "隐藏认证信息" else "显示认证信息", color = c.primaryContrast)
                    }
                    val parsed = ProxyUrl.parse(manual)
                    if (manual.isNotBlank()) Text(
                        if (parsed != null) "✓ 格式有效 → ${parsed.display()}" else "✗ 无法解析 · ${ProxyUrl.HINT}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (parsed != null) c.ok else c.errText,
                    )
                    CouiButton("应用", onClick = { Store.proxy.setMode("manual", manual) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("候选路线", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("按速度与延迟自动排序", color = c.faint, fontSize = 12.sp)
                }
                CouiTextButton(onClick = {
                    scope.launch(Dispatchers.IO) { Store.proxy.testNow() }
                }, enabled = !testing, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    TabIcon(CouiIconType.Refresh, c.primaryContrast, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (testing) "测速中" else "测速", color = c.primaryContrast, fontSize = 12.sp)
                }
            }
            CouiCard(shape = RoundedCornerShape(21.dp)) {
                Column {
                    if (displayNodes.isEmpty()) {
                        Text(if (testing) "正在检测与测速…" else "尚未检测，点击右上角重新检测",
                            color = c.faint, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp))
                    }
                    displayNodes.forEachIndexed { index, node ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(40.dp).background(
                                if (node.selected) c.primarySoft else c.surface2, RoundedCornerShape(15.dp)),
                                contentAlignment = Alignment.Center) {
                                TabIcon(when (node.type) {
                                    "direct" -> CouiIconType.Wifi
                                    "socks5" -> CouiIconType.Router
                                    else -> CouiIconType.Server
                                }, if (node.selected) c.primaryContrast else c.text2, Modifier.size(18.dp))
                            }
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(node.title, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(node.detail, color = c.faint, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(node.latency, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(node.state, color = if (node.selected) c.ok else c.faint,
                                    fontSize = 11.sp, fontWeight = if (node.selected) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                        if (index < displayNodes.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    }
                }
            }
        }

        item {
            CouiCard(shape = RoundedCornerShape(21.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).background(c.primarySoft, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                        TabIcon(CouiIconType.Refresh, c.primaryContrast, Modifier.size(18.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text("自动优选", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("每 ${interval} 分钟", color = c.primaryContrast, fontSize = 12.sp,
                                modifier = Modifier.heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { intervalDraft = interval; intervalDialogOpen = true }
                                    .padding(horizontal = 4.dp))
                            Text("复测，可用路线变化时自动切换", color = c.faint,
                                fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                    CouiSwitch(checked = autoOpt, onChange = {
                        autoOpt = it
                        Store.prefs.autoOptimize = it
                        interval.toIntOrNull()?.takeIf { n -> n in 1..120 }?.let { Store.prefs.intervalMin = it }
                    })
                }
            }
        }

        item {
            CouiCard(shape = RoundedCornerShape(21.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("导入 Clash 配置", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("从文件、剪贴板或 HTTPS 订阅添加候选节点", color = c.faint,
                            fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            CouiTextButton(onClick = { filePicker.launch("*/*") }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("文件") }
                            CouiTextButton(onClick = { pasteOpen = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("剪贴板") }
                            CouiTextButton(onClick = { urlOpen = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("HTTPS") }
                        }
                        if (Store.prefs.clashImport.isNotBlank()) {
                            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("已导入配置 · 可用 HTTP/SOCKS5 节点参与优选", color = c.ok, fontSize = 11.sp,
                                    modifier = Modifier.weight(1f))
                                CouiTextButton(onClick = { Store.proxy.clearImport() },
                                    contentPadding = PaddingValues(horizontal = 6.dp)) { Text("清除") }
                            }
                        }
                    }
                }
            }
        }

        item {
            CouiCard(shape = RoundedCornerShape(21.dp)) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { logsOpen = !logsOpen }
                        .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("事件日志", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text("检测、测速与导入记录", color = c.faint, fontSize = 12.sp)
                        }
                        Text("${logs.size} 条", color = c.faint, fontSize = 12.sp)
                        Spacer(Modifier.width(6.dp))
                        TabIcon(if (logsOpen) CouiIconType.ChevronDown else CouiIconType.ChevronRight,
                            c.faint, Modifier.size(16.dp))
                    }
                    AnimatedVisibility(visible = logsOpen, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (logs.isEmpty()) Text("暂无日志", color = c.faint, fontSize = 12.sp)
                            logs.take(30).forEach { log -> Row(verticalAlignment = Alignment.Top) {
                                Text(fmtIso(log.ts), color = c.faint, fontSize = 11.sp,
                                    modifier = Modifier.width(96.dp), maxLines = 1, softWrap = false)
                                Text("${log.event}：${log.detail}", color = c.text2, fontSize = 12.sp)
                            } }
                        }
                    }
                }
            }
        }
    }

    // 粘贴 Clash 配置弹层
    if (pasteOpen) {
        ModalBottomSheet(
            onDismissRequest = { pasteOpen = false },
            containerColor = c.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 30.dp)) {
                Text("粘贴 Clash 配置 / 代理链接", fontWeight = FontWeight.Bold,
                    fontSize = 18.sp, color = c.text)
                Text("支持完整配置文件内容，或每行一个 socks5://host:port、http://host:port",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.faint,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                CouiTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    placeholder = "proxies:\n  - {name: xx, type: socks5, server: 1.2.3.4, port: 1080}\n或 socks5://127.0.0.1:7890",
                    minLines = 5,
                )
                Spacer(Modifier.height(12.dp))
                CouiButton("导入", onClick = {
                    val t = pasteText
                    pasteOpen = false
                    pasteText = ""
                    if (t.isNotBlank()) {
                        scope.launch(Dispatchers.IO) { Store.proxy.importClash(t) }
                    }
                }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    // URL 导入弹层：拉取订阅/配置内容再解析
    if (intervalDialogOpen) {
        val validInterval = intervalDraft.toIntOrNull()?.let { it in 1..120 } == true
        CouiAlertDialog(
            onDismissRequest = { intervalDialogOpen = false },
            title = { Text("自动优选间隔") },
            text = {
                Column {
                    Text("设置复测周期（1–120 分钟）", color = c.text2, fontSize = 13.sp)
                    CouiTextField(
                        value = intervalDraft,
                        onValueChange = { raw -> intervalDraft = raw.filter(Char::isDigit) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        singleLine = true,
                    )
                    if (intervalDraft.isNotBlank() && !validInterval) {
                        Text("请输入 1–120 的整数", color = c.errText, fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
            },
            confirmButton = {
                CouiTextButton(enabled = validInterval, onClick = {
                    val minutes = intervalDraft.toInt()
                    interval = minutes.toString()
                    Store.prefs.intervalMin = minutes
                    intervalDialogOpen = false
                }) { Text("保存") }
            },
            dismissButton = { CouiTextButton(onClick = { intervalDialogOpen = false }) { Text("取消") } },
        )
    }

    if (urlOpen) {
        ModalBottomSheet(
            onDismissRequest = { urlOpen = false },
            containerColor = c.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 30.dp)) {
                Text("URL 导入 Clash 配置", fontWeight = FontWeight.Bold,
                    fontSize = 18.sp, color = c.text)
                Text("只从 HTTPS 公网地址直连拉取（不经代理，以防代理侧解析到内网）；base64 订阅自动解码",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.faint,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                CouiTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "https://example.com/clash.yaml",
                    singleLine = true,
                )
                Spacer(Modifier.height(12.dp))
                CouiButton("拉取并导入", onClick = {
                    val u = urlText.trim()
                    urlOpen = false
                    urlText = ""
                    if (!Regex("^https://", RegexOption.IGNORE_CASE).containsMatchIn(u)) {
                        Store.proxy.toast.value = "为保护订阅内容，只支持 HTTPS 公网链接"
                        return@CouiButton
                    }
                    scope.launch(Dispatchers.IO) {
                        val text = runCatching { Http(null).getPublicHttpsText(u, maxBytes = 1_048_576L) }
                            .onFailure { Store.db.addProxyLog("错误", "HTTPS 公网订阅拉取失败：${it.message}") }
                            .getOrNull()
                        if (text == null) {
                            Store.proxy.toast.value = "HTTPS 公网订阅拉取失败：网络不可达或地址被安全策略拒绝"
                        } else if (text.isBlank()) {
                            Store.proxy.toast.value = "下载配置为空"
                        } else {
                            Store.proxy.importClash(text)
                        }
                    }
                }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
