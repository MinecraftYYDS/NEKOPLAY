package cc.catsuki.nekoplay

/**
 * URL 主机名的规范化和内网判定（插件网络门控用）。
 *
 * 门控看的主机必须和 OkHttp 真正连接的主机一致，所以切分规则照 OkHttp（WHATWG）来：
 * 协议后的 / 和 \ 都跳过，主机部分到第一个 / \ ? # 为止，账号取最后一个 @ 之后，主机名做百分号解码。
 * 字面地址按系统解析器的口径识别：127.1、2130706433、0x7f.1、0177.0.0.1、补零或展开的 IPv6 都认得出来。
 * 认不出来但看起来是数字地址的一律当内网（宁可多要一个 lan 权限，也不放过去）。
 */
internal object NetAddr {
    /**
     * OkHttp 会连接的主机名：小写、去掉 IPv6 方括号、IPv6 规范成压缩写法、映射的 IPv4 写成点分。
     * 主机名里有非 ASCII 字符（国际化域名、全角数字）时返回 null：这类名字解析前会被归一化，这里判断不了。
     */
    fun host(url: String): String? {
        val i = url.indexOf("://").takeIf { it >= 0 } ?: return null
        val rest = url.substring(i + 3).trimStart('/', '\\')
        val end = rest.indexOfFirst { it == '/' || it == '\\' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val hostPort = rest.substring(0, end).substringAfterLast('@')
        if (hostPort.startsWith("[")) {
            val v6 = hostPort.substring(1).substringBefore(']')
            val g = ipv6(v6) ?: return v6.lowercase()
            return v4Mapped(g)?.let { v4Text(it) } ?: v6Text(g)
        }
        val raw = percentDecode(hostPort.substringBefore(':')) ?: return null
        if (raw.any { it.code !in 0x21..0x7e }) return null
        return raw.lowercase()
    }

    /** 本机 / 局域网 / 链路本地 / 运营商级 NAT 地址，以及只在本地解析的名字 */
    fun isPrivate(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".lan")) return true
        if (':' in h) {
            val g = ipv6(h.removePrefix("[").removeSuffix("]")) ?: return true
            return v6Private(g)
        }
        if (!endsInNumber(h)) return false
        return ipv4(h)?.let { v4Private(it) } ?: true
    }

    /** 最后一段是数字（或 0x 开头的十六进制）时，系统解析器会把整个名字当 IPv4 字面量 */
    private fun endsInNumber(h: String): Boolean {
        val last = h.split('.').let { p -> if (p.size > 1 && p.last().isEmpty()) p[p.size - 2] else p.last() }
        if (last.isEmpty()) return false
        if (last.all { it in '0'..'9' }) return true
        return (last.startsWith("0x")) && last.drop(2).all { it in '0'..'9' || it in 'a'..'f' }
    }

    /** inet_aton 口径：1~4 段，每段十进制、0 开头八进制或 0x 开头十六进制；前几段每段一个字节，最后一段占剩下的字节 */
    fun ipv4(h: String): Long? {
        val parts = h.split('.').let { if (it.size > 1 && it.last().isEmpty()) it.dropLast(1) else it }
        if (parts.isEmpty() || parts.size > 4) return null
        val nums = parts.map { p ->
            when {
                p.startsWith("0x") || p.startsWith("0X") -> if (p.length == 2) 0L else p.substring(2).takeIf { it.length <= 8 }?.toLongOrNull(16)
                p.length > 1 && p.startsWith("0") -> p.substring(1).takeIf { it.length <= 11 && it.all { c -> c in '0'..'7' } }?.toLongOrNull(8)
                else -> p.takeIf { it.isNotEmpty() && it.length <= 10 && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
            } ?: return null
        }
        var v = 0L
        for (k in 0 until nums.size - 1) { if (nums[k] > 255) return null; v = v or (nums[k] shl (8 * (3 - k))) }
        val last = nums.last()
        if (last >= (1L shl (8 * (5 - nums.size)))) return null
        return v or last
    }

    /** 解析 IPv6 文本成 8 段；支持 ::、末尾嵌入的点分 IPv4、% 区域标识；格式不对返回 null */
    fun ipv6(text: String): IntArray? {
        val s = text.substringBefore('%').lowercase()
        if (s.isEmpty() || s.count { it == ':' } < 2) return null
        val halves = s.split("::")
        if (halves.size > 2) return null
        fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val out = ArrayList<Int>()
            val items = part.split(':')
            for ((n, it) in items.withIndex()) {
                if (n == items.lastIndex && '.' in it) {
                    val v4 = it.split('.').takeIf { p -> p.size == 4 }?.map { o -> o.toIntOrNull()?.takeIf { x -> x in 0..255 && o.length in 1..3 } ?: return null } ?: return null
                    out += (v4[0] shl 8) or v4[1]; out += (v4[2] shl 8) or v4[3]
                } else {
                    if (it.isEmpty() || it.length > 4 || !it.all { c -> c in '0'..'9' || c in 'a'..'f' }) return null
                    out += it.toInt(16)
                }
            }
            return out
        }
        val head = groups(halves[0]) ?: return null
        if (halves.size == 1) return head.takeIf { it.size == 8 }?.toIntArray()
        val tail = groups(halves[1]) ?: return null
        if (head.size + tail.size > 7) return null
        return (head + List(8 - head.size - tail.size) { 0 } + tail).toIntArray()
    }

    private fun v4Of(g: IntArray) = (g[6].toLong() shl 16) or g[7].toLong()
    /** ::ffff:a.b.c.d 映射地址里的 IPv4；不是映射地址返回 null */
    private fun v4Mapped(g: IntArray): Long? = if ((0..4).all { g[it] == 0 } && g[5] == 0xffff) v4Of(g) else null

    private fun v4Private(v: Long): Boolean {
        val a = (v shr 24).toInt(); val b = ((v shr 16) and 0xff).toInt()
        return a == 10 || a == 127 || a == 0 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)
    }

    private fun v6Private(g: IntArray): Boolean {
        val zeros6 = (0..5).all { g[it] == 0 }
        return when {
            zeros6 && g[6] == 0 && g[7] <= 1 -> true                                 // :: 和 ::1
            (g[0] and 0xfe00) == 0xfc00 -> true                                         // fc00::/7 唯一本地
            (g[0] and 0xffc0) == 0xfe80 || (g[0] and 0xffc0) == 0xfec0 -> true          // 链路本地、旧的站点本地
            v4Mapped(g) != null -> v4Private(v4Of(g))                                   // ::ffff:a.b.c.d
            zeros6 -> v4Private(v4Of(g))                                                // 已废弃的 ::a.b.c.d
            g[0] == 0x64 && g[1] == 0xff9b && (2..5).all { g[it] == 0 } -> v4Private(v4Of(g)) // NAT64
            else -> false
        }
    }

    private fun v4Text(v: Long) = "${v shr 24}.${(v shr 16) and 0xff}.${(v shr 8) and 0xff}.${v and 0xff}"

    /** RFC 5952 压缩写法（和 OkHttp 一致）：最长的一串（至少两段）0 写成 :: */
    private fun v6Text(g: IntArray): String {
        var bestAt = -1; var bestLen = 0; var i = 0
        while (i < 8) {
            if (g[i] == 0) { var j = i; while (j < 8 && g[j] == 0) j++; if (j - i > bestLen && j - i >= 2) { bestAt = i; bestLen = j - i }; i = j } else i++
        }
        if (bestAt < 0) return g.joinToString(":") { it.toString(16) }
        val left = (0 until bestAt).joinToString(":") { g[it].toString(16) }
        val right = (bestAt + bestLen until 8).joinToString(":") { g[it].toString(16) }
        return "$left::$right"
    }

    /** 百分号解码成 UTF-8；有坏掉的 %XX 返回 null */
    private fun percentDecode(s: String): String? {
        if ('%' !in s) return s
        val out = ArrayList<Byte>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                val b = s.substring(i + 1, minOf(i + 3, s.length)).takeIf { it.length == 2 }?.toIntOrNull(16) ?: return null
                out += b.toByte(); i += 3
            } else { c.toString().encodeToByteArray().forEach { out += it }; i++ }
        }
        return out.toByteArray().decodeToString()
    }
}
