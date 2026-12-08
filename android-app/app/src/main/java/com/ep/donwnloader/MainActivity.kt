package com.ep.donwnloader

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val notifPerm = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    private var lastClip: String? = null

    /** App foreground state used by notification fallback. */
    companion object {
        @Volatile var isForeground = false
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        // Foreground clipboard capture remains supported; URL expansion runs off the main thread.
        try {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            val text = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: return
            if (text == lastClip || text == Store.draftInput.value) return
            if (!ShareIn.hasSupportedLink(text)) return
            lastClip = text
            Store.scope.launch(Dispatchers.IO) {
                val links = ShareIn.extractLinks(text)
                if (links.isEmpty()) return@launch
                val result = Store.tasks.capture(links)
                if (result.added > 0) {
                    Store.tasks.toast.value = "检测到剪贴板链接，已捕获到收件箱"
                    Store.tasks.refreshInbox()
                }
            }
        } catch (_: Exception) { }
    }

    override fun onStop() {
        super.onStop()
        isForeground = false
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.init(this)
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { DownloaderApp() }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun DownloaderApp() {
    val context = LocalContext.current
    // 该项目当前按 COUI-Kit 日间规范统一使用浅色与蓝色强调色。
    val dark = false
    val colors = EqTheme.resolve(dark, Color(0xFF0080FF))

    LaunchedEffect(dark) {
        runCatching {
            val window = (context as android.app.Activity).window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    LaunchedEffect(Unit) {
        Store.tasks.toast.collect { message ->
            if (message != null) {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                Store.tasks.toast.value = null
            }
        }
    }
    LaunchedEffect(Unit) {
        Store.proxy.toast.collect { message ->
            if (message != null) {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                Store.proxy.toast.value = null
            }
        }
    }

    CompositionLocalProvider(LocalEq provides colors) {
        MaterialTheme(colorScheme = eqScheme(colors)) {
            val selectedTab = Store.selectedTab.coerceIn(0, 3)
            val inbox by Store.tasks.inbox.collectAsState()
            val labels = listOf("首页", "素材库", "代理", "设置")
            Column(Modifier.fillMaxSize().background(colors.bg)) {
                Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
                    when (selectedTab) {
                        0 -> DownloadScreen()
                        1 -> LibraryScreen()
                        2 -> ProxyScreen()
                        else -> SettingsScreen()
                    }
                }
                // Fixed opaque system bar: page lists occupy only the weighted content area.
                Box(Modifier.fillMaxWidth().background(colors.bg).navigationBarsPadding()) {
                    CouiNavigationBar(
                        labels = labels,
                        selected = selectedTab,
                        modifier = Modifier.fillMaxWidth(),
                        badgeCount = inbox.count { it.status == "captured" || it.status == "failed" },
                        onSelect = { Store.selectedTab = it },
                    )
                }
            }
        }
    }
}
