package com.local.bambi.admin

/**
 * 本机无线调试端点规则（纯逻辑，JVM 单测覆盖）。
 *
 * 关键事实：无线调试的 adbd 就跑在装了本 App 的这台手机上。部分网络（AP 隔离、
 * 禁止客户端互访、丢 mDNS 广播、解析不了本机地址）里，连界面显示的「Wi-Fi IP:端口」
 * 或等 mDNS 发现都会失败；环回地址则永远指向本机 adbd。
 * 所以端口照旧从界面 / 手动输入 / mDNS 拿，主机一律改写为 localhost（失败再试 127.0.0.1）。
 */
internal object AdbEndpointPolicy {

    const val LOOPBACK = "localhost"

    /** 环回候选：个别 ROM 上 localhost 先解析到 ::1，再试一次 IPv4 字面量更稳。 */
    val LOOPBACK_CANDIDATES: List<String> = listOf("localhost", "127.0.0.1")

    data class Endpoint(val host: String, val port: Int)

    /** 环回端点（显示 / 传给 [WirelessAdb] 用）。 */
    fun loopback(port: Int): Endpoint = Endpoint(LOOPBACK, port)

    fun format(ep: Endpoint): String = "${ep.host}:${ep.port}"

    /**
     * 解析手动填写的地址：
     *   - `IP:端口`（如 192.168.1.5:45145）或 `localhost:端口`；
     *   - `[IPv6]:端口`；
     *   - 只填端口（如 45145）→ 视为 `localhost:45145`。
     * 只做格式校验（端口 1..65535），不校验连通性。
     */
    fun parse(raw: String?): Endpoint? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (s.all { it.isDigit() }) {
            val port = s.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return loopback(port)
        }
        val host: String
        val portText: String
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close <= 1 || close + 2 > s.length || s[close + 1] != ':') return null
            host = s.substring(1, close)
            portText = s.substring(close + 2)
        } else {
            val i = s.lastIndexOf(':')
            if (i <= 0) return null
            host = s.substring(0, i)
            portText = s.substring(i + 1)
            // 非 [IPv6] 写法只能有一个冒号；多余的冒号 / 方括号一律视为格式错误。
            if (host.any { it == ':' || it == '[' || it == ']' }) return null
        }
        if (host.isBlank() || host.any { it.isWhitespace() }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return Endpoint(host, port)
    }

    private val IPV4_PORT =
        Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):(\d{1,5})(?!\d)""")
    private val BRACKET_V6_PORT = Regex("""\[([0-9A-Fa-f:.]+(?:%[A-Za-z0-9_]+)?)\]:(\d{1,5})""")
    private val LOCALHOST_PORT =
        Regex("""(?<![A-Za-z0-9_.-])(?:localhost|127\.0\.0\.1):(\d{1,5})(?!\d)""", RegexOption.IGNORE_CASE)

    /**
     * 从任意一段屏幕文字里提取无线调试页面显示的端口。
     * 例："192.168.1.5:45145"、"IP address & Port 192.168.1.5:45145"、"IP 地址和端口 10.0.0.2:37123"。
     * 只认合法 IPv4（或 [IPv6] / localhost）端口，避免把时间、版本号之类当成端口。
     */
    fun portFromText(raw: String?): Int? {
        if (raw.isNullOrEmpty()) return null
        for (m in IPV4_PORT.findAll(raw)) {
            val octets = (1..4).map { m.groupValues[it].toInt() }
            if (octets.any { it !in 0..255 }) continue
            val port = m.groupValues[5].toIntOrNull() ?: continue
            if (port in 1..65535) return port
        }
        for (m in BRACKET_V6_PORT.findAll(raw)) {
            val port = m.groupValues[2].toIntOrNull() ?: continue
            if (port in 1..65535) return port
        }
        for (m in LOCALHOST_PORT.findAll(raw)) {
            val port = m.groupValues[1].toIntOrNull() ?: continue
            if (port in 1..65535) return port
        }
        return null
    }

    fun portFromTexts(texts: Iterable<String>): Int? {
        for (t in texts) portFromText(t)?.let { return it }
        return null
    }
}
