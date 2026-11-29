package cc.catsuki.nekoplay

/** 纯 Kotlin 的 SHA-1 / SHA-256 / HMAC（iOS 也能用）：插件 nk.crypto 和订阅脚本校验用 */
object Sha {
    private fun pad(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8
        val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
        val msg = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(msg); msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[msg.size - 1 - i] = (bitLen ushr (8 * i)).toByte()
        return msg
    }
    private fun word(b: ByteArray, at: Int) = ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)
    private fun out(h: IntArray) = ByteArray(h.size * 4) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }

    /** 前 64 个质数立方根的小数部分（SHA-256 标准常量，算出来避免手抄出错） */
    private val K256: IntArray = run {
        val primes = generateSequence(2) { it + 1 }.filter { n -> (2 until n).none { n % it == 0 } }.take(64).toList()
        IntArray(64) { val r = kotlin.math.cbrt(primes[it].toDouble()); ((r - kotlin.math.floor(r)) * 4294967296.0).toLong().toInt() }
    }
    fun sha256(input: ByteArray): ByteArray {
        val m = pad(input)
        val h = intArrayOf(0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19)
        val w = IntArray(64)
        for (off in m.indices step 64) {
            for (i in 0 until 16) w[i] = word(m, off + i * 4)
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (i in 0 until 64) {
                val t1 = hh + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + ((e and f) xor (e.inv() and g)) + K256[i] + w[i]
                val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + ((a and b) xor (a and c) xor (b and c))
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        return out(h)
    }
    fun sha1(input: ByteArray): ByteArray {
        val m = pad(input)
        val h = intArrayOf(0x67452301, -0x10325477, -0x67452302, 0x10325476, -0x3c2d1e10)
        val w = IntArray(80)
        for (off in m.indices step 64) {
            for (i in 0 until 16) w[i] = word(m, off + i * 4)
            for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]
            for (i in 0 until 80) {
                val (f, k) = when (i / 20) {
                    0 -> ((b and c) or (b.inv() and d)) to 0x5a827999
                    1 -> (b xor c xor d) to 0x6ed9eba1
                    2 -> ((b and c) or (b and d) or (c and d)) to -0x70e44324
                    else -> (b xor c xor d) to -0x359d3e2a
                }
                val t = a.rotateLeft(5) + f + e + k + w[i]
                e = d; d = c; c = b.rotateLeft(30); b = a; a = t
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e
        }
        return out(h)
    }
    fun hash(alg: String, data: ByteArray): ByteArray = when (alg.lowercase().replace("-", "")) {
        "sha256" -> sha256(data); "sha1" -> sha1(data)
        else -> throw SourceError("不支持的摘要算法：$alg（可用 sha1 / sha256）")
    }
    fun hmac(alg: String, key: ByteArray, data: ByteArray): ByteArray {
        val k = (if (key.size > 64) hash(alg, key) else key).copyOf(64)
        val ipad = ByteArray(64) { (k[it].toInt() xor 0x36).toByte() }
        val opad = ByteArray(64) { (k[it].toInt() xor 0x5c).toByte() }
        return hash(alg, opad + hash(alg, ipad + data))
    }
    fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
