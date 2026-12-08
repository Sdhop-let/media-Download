package com.ep.donwnloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** 从系统分享文本中提取平台链接（X / Instagram / Bluesky）。 */
object ShareIn {
    private val URL_RE = Regex("https?://[^\\s\\u4e00-\\u9fff]+", RegexOption.IGNORE_CASE)

    /** 只解析受信任的 t.co 主机；不得用后缀匹配接受 evil-t.co。 */
    private val SHORT_HOSTS = setOf("t.co", "www.t.co")
    private const val MAX_TEXT_CHARS = 65_536
    private const val MAX_LINKS = 20
    private const val MAX_SHORT_LINKS = 5

    fun hasShortLink(text: String): Boolean = text.length <= MAX_TEXT_CHARS && URL_RE.findAll(text).any { match ->
        host(clean(match.value)) in SHORT_HOSTS
    }

    fun hasSupportedLink(text: String): Boolean {
        if (text.length > MAX_TEXT_CHARS) return false
        if (URL_RE.findAll(text).take(MAX_LINKS).any { match ->
                val candidate = clean(match.value)
                Extractors.detect(candidate) != null || host(candidate) in SHORT_HOSTS
            }) return true
        return text.split(Regex("[\\s\\u4e00-\\u9fff、，。！？]+"))
            .take(MAX_LINKS).any { Extractors.detect(clean(it)) != null }
    }

    /**
     * 提取直接链接，并在 IO 线程最多跟随一次 t.co Location。
     * 调用方须处于协程上下文；网络跳转不再阻塞 UI/Activity 主线程。
     */
    suspend fun extractLinks(text: String): List<String> = withContext(Dispatchers.IO) {
        if (text.isBlank() || text.length > MAX_TEXT_CHARS) return@withContext emptyList()
        val urls = URL_RE.findAll(text).map { clean(it.value) }
            .filter { it.isNotBlank() }.distinct().take(MAX_LINKS).toList()
        val direct = urls.filter { Extractors.detect(it) != null }
        val bare = text.split(Regex("[\\s\\u4e00-\\u9fff、，。！？]+"))
            .map { clean(it) }
            .filter { Extractors.detect(it) != null }

        val shortLinks = urls.asSequence().filter { host(it) in SHORT_HOSTS }
            .take(minOf(MAX_SHORT_LINKS, (MAX_LINKS - direct.size).coerceAtLeast(0))).toList()
        val resolved = shortLinks.mapNotNull { resolveRedirect(it) }
            .filter { Extractors.detect(it) != null }
        (direct + bare + resolved).distinct().take(MAX_LINKS)
    }

    private fun host(raw: String): String? = runCatching {
        val uri = java.net.URI(raw)
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) null
        else uri.host?.lowercase()
    }.getOrNull()

    /** 去掉 URL 尾部被一并带上的标点。 */
    private fun clean(u: String): String =
        u.trim().trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '》', '」', '』', '）', '…',
            '、', '。', '！', '？', '"', '\'', '”', '’')

    /** 不跟随跳转请求一次，取 Location 头；仅接纳 http(s) 且再次经过平台 host 校验。 */
    private fun resolveRedirect(url: String): String? = runCatching {
        val client = Net.client(Store.proxy.currentRoute())
            .newBuilder()
            .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", Http.UA).get().build()
        client.newCall(req).execute().use { resp ->
            val loc = resp.header("location")?.trim().orEmpty()
            val resolved = java.net.URI(url).resolve(loc).toString()
            val uri = java.net.URI(resolved)
            if (uri.scheme?.lowercase() in setOf("http", "https") && uri.rawUserInfo == null &&
                Extractors.detect(resolved) != null) resolved else null
        }
    }.getOrNull()
}
