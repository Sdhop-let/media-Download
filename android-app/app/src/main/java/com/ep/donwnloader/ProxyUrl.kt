package com.ep.donwnloader

import java.net.URLEncoder

internal fun formatProxyHost(host: String): String =
    if (host.contains(':') && !host.startsWith('[')) "[$host]" else host

/** 统一代理链接解析 / 校验 / 规范化。
 * 支持 HTTP 与 SOCKS5 代理、IPv6 方括号地址和可选认证；认证地址仅允许 HTTP 代理使用。
 * 无 scheme 时按 HTTP 处理（requireScheme=true 的订阅行除外）。
 * 解析失败返回 null——调用方必须给出明确错误提示，不再静默丢弃。 */
object ProxyUrl {

    data class Parsed(
        val scheme: String,     // 规范化后："http" 或 "socks5"
        val host: String,       // 不含方括号
        val port: Int,
        val user: String = "",
        val pass: String = "",
        val rawScheme: String = "",  // 用户原始 scheme（未识别时为 ""），日志用
    ) {
        /** Java Proxy 只分 SOCKS / HTTP；https 代理（CONNECT 隧道）同样走 HTTP 类型。 */
        val isSocks: Boolean get() = scheme == "socks5"

        /** 对外展示（不泄露认证信息）。 */
        fun display(): String = "$scheme://${formatProxyHost(host)}:$port"

        /** 完整链接（含 URL 编码后的认证，仅用于实际连接）。 */
        fun url(): String {
            if (user.isBlank()) return display()
            val cred = buildString {
                append(URLEncoder.encode(user, "UTF-8").replace("+", "%20"))
                if (pass.isNotBlank()) append(":").append(URLEncoder.encode(pass, "UTF-8").replace("+", "%20"))
            }
            return "$scheme://$cred@${formatProxyHost(host)}:$port"
        }
    }

    private val SCHEME_RE = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")
    private val SUPPORTED = mapOf(
        "http" to "http",
        "socks5" to "socks5", "socks5h" to "socks5", "socks" to "socks5",
    )
    private val DEFAULT_PORTS = mapOf("http" to 80, "socks5" to 1080)
    private val URI_CREDENTIALS = Regex("(?i)\\b(https?|socks5h?|socks)://[^\\s/]*@")
    private val BARE_CREDENTIALS = Regex("(?<![\\w./-])[^@\\s/:]+:[^@\\s/]*@(?=[^/\\s]+:\\d+)")

    /** Mask proxy userinfo in editable UI while preserving text/cursor offsets. */
    fun maskCredentials(value: String): String {
        val scheme = SCHEME_RE.find(value)
        val start = scheme?.range?.last?.plus(1) ?: 0
        val at = value.lastIndexOf('@')
        if (at <= start) return value
        return buildString(value.length) {
            append(value, 0, start)
            repeat(at - start) { append('•') }
            append(value, at, value.length)
        }
    }

    /** Strip proxy userinfo before a URI is persisted in logs or displayed as an error. */
    fun redact(value: String): String = BARE_CREDENTIALS.replace(
        URI_CREDENTIALS.replace(value) { "${it.groupValues[1]}://[credentials]@" },
        "[credentials]@"
    )

    const val HINT = "示例：http://127.0.0.1:7897 · socks5://1.2.3.4:1080 · 认证信息请单独保管并正确 URL 编码 · IPv6 用 [::1]:7890"

    /**
     * @param requireScheme true 时无 scheme 直接判无效（用于逐行解析订阅 / 配置，
     *                      避免把 "proxies:"、"port: 1080" 这类普通行误判成代理链接）
     */
    fun parse(raw: String?, requireScheme: Boolean = false): Parsed? {
        if (raw.isNullOrBlank()) return null
        var t = raw.trim().trim('"', '\'', '<', '>')
        if (t.isBlank()) return null

        val sm = SCHEME_RE.find(t)
        val rawScheme = sm?.groupValues?.get(1)?.lowercase() ?: ""
        if (sm == null && requireScheme) return null
        val scheme = SUPPORTED[rawScheme] ?: if (rawScheme.isBlank()) "http" else return null
        var rest = if (sm != null) t.substring(sm.value.length) else t
        rest = rest.substringBefore('/')   // 去路径与尾斜杠

        // 认证段：取最后一个 @，密码里含 @ 也不拆错
        var user = ""
        var pass = ""
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            val cred = rest.substring(0, at)
            rest = rest.substring(at + 1)
            val ci = cred.indexOf(':')
            fun decode(part: String): String = runCatching {
                java.net.URLDecoder.decode(part.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(part)
            if (ci >= 0) { user = decode(cred.substring(0, ci)); pass = decode(cred.substring(ci + 1)) }
            else user = decode(cred)
        }

        // host / port：IPv6 方括号优先，普通 host:port 用最后一个冒号拆
        val host: String
        val port: Int?
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0) return null
            host = rest.substring(1, close)
            val after = rest.substring(close + 1)
            port = if (after.startsWith(":")) after.substring(1).toIntOrNull() else null
        } else {
            val ci = rest.lastIndexOf(':')
            if (ci >= 0) { host = rest.substring(0, ci); port = rest.substring(ci + 1).toIntOrNull() }
            else { host = rest; port = null }
        }
        if (host.isBlank()) return null
        if (scheme == "socks5" && user.isNotBlank()) return null
        val p = port ?: DEFAULT_PORTS[scheme] ?: return null
        if (p !in 1..65535) return null
        return Parsed(scheme, host, p, user.trim(), pass, rawScheme)
    }
}
