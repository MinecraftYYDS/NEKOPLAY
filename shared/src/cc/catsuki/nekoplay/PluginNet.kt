package cc.catsuki.nekoplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 插件网络与加解密（nk.http / nk.aes）。
 *
 * 守门在每一跳都做：重定向由这里自己跟（最多 8 次），每个新地址都重新检查 network 权限、lan 权限和 @hosts 白名单，
 * 防止「公网地址 302 到 127.0.0.1」这类绕过；换了域名时不带上 Authorization / Cookie。
 */
object PluginNet {
    /** 插件网络响应上限：防止插件把整个大文件读进内存撑爆手机 */
    const val MAX_TEXT = 8L shl 20
    const val MAX_BINARY = 32L shl 20
    private const val MAX_HOPS = 8
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    private val noRedirect: OkHttpClient by lazy { SourceApi.http.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    /** 取 URL 的主机名（去掉协议、账号、端口、IPv6 方括号），解析失败返回空串 */
    fun hostOf(url: String): String {
        val rest = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        return if (rest.startsWith("[")) rest.substringAfter('[').substringBefore(']').lowercase() else rest.substringBefore(':').lowercase()
    }
    /**
     * 本机 / 局域网 / 链路本地地址（只看字面：主机名与 IP 字面量）。
     * 说明：不做 DNS 解析，指向内网的公网域名拦不住，这里只防插件直接写内网地址（包括重定向过去的）。
     */
    fun isPrivateHost(h: String): Boolean {
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".lan")) return true
        if (':' in h) {
            if (h.startsWith("::ffff:")) {
                val mapped = h.removePrefix("::ffff:")
                if ('.' in mapped) return isPrivateHost(mapped)
                val hex = mapped.split(':').map { it.toIntOrNull(16) ?: return true }
                if (hex.size == 2) return isPrivateHost("${hex[0] shr 8}.${hex[0] and 0xff}.${hex[1] shr 8}.${hex[1] and 0xff}")
                return true
            }
            return h == "::1" || h == "::" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")
        }
        val p = h.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 169 && p[1] == 254) || (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 192 && p[1] == 168) || (p[0] == 100 && p[1] in 64..127)
    }
    /** 主机所属站点：取注册域名（a.b.example.com → example.com，x.example.co.uk → example.co.uk）；IP 地址原样返回 */
    fun siteOf(host: String): String {
        if (':' in host || host.all { it.isDigit() || it == '.' }) return host
        val l = host.split('.')
        if (l.size <= 2) return host
        val twoLevel = l[l.size - 1].length == 2 && l[l.size - 2] in setOf("com", "net", "org", "gov", "edu", "co", "ac", "or", "ne", "go")
        return l.takeLast(if (twoLevel) 3 else 2).joinToString(".")
    }
    /** 相对地址补全（重定向的 Location） */
    fun resolve(base: String, loc: String): String {
        val scheme = base.substringBefore("://")
        val origin = scheme + "://" + base.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        return when {
            loc.startsWith("http://") || loc.startsWith("https://") -> loc
            loc.startsWith("//") -> "$scheme:$loc"
            loc.startsWith("/") -> origin + loc
            else -> base.substringBefore('?').substringBefore('#').let { it.substring(0, it.lastIndexOf('/').coerceAtLeast(origin.length)) } + "/" + loc
        }
    }
    /** 按上限读响应体；声明的长度或实际读到的超过上限就报错，不再继续读 */
    fun readCapped(body: okhttp3.ResponseBody, max: Long): ByteArray {
        val len = body.contentLength()
        if (len > max) throw SourceError("响应过大（${len shr 20}MB，上限 ${max shr 20}MB）")
        val chunks = ArrayList<ByteArray>(); var total = 0L
        body.byteStream().use { ins ->
            while (true) {
                val b = ByteArray(64 * 1024); val n = ins.read(b, 0, b.size); if (n < 0) break
                total += n; if (total > max) throw SourceError("响应过大（超过 ${max shr 20}MB 上限）")
                chunks += if (n == b.size) b else b.copyOf(n)
            }
        }
        val out = ByteArray(total.toInt()); var at = 0
        chunks.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    /** 这个插件能不能访问这个地址；不能就抛出说明原因的错误 */
    fun check(s: JsSource, url: String) {
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) throw SourceError("插件只能访问 http / https 地址")
        val h = hostOf(url)
        if (isPrivateHost(h)) {
            if (!s.canLan) throw SourceError("插件「${s.name}」没有 lan 权限，已拦截访问本机 / 局域网地址")
        } else {
            if (!s.canNetwork) throw SourceError("插件「${s.name}」没有 network 权限，已拦截网络请求")
            if (!PluginPerms.hostAllowed(h, s.hosts)) throw SourceError("插件「${s.name}」只声明了访问 ${s.hosts.joinToString()}，已拦截 $h")
        }
    }

    /** {url, method, headers{}, body(字符串), form{}, json(对象), redirect:false, binary:true, timeout(秒)} → {status, url, headers{小写名:[值]}, body | bodyBase64} */
    @OptIn(ExperimentalEncodingApi::class)
    suspend fun http(s: JsSource, o: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        var url = o.getString("url")
        check(s, url)
        val hs = o.optJSONObject("headers") ?: JSONObject()
        val ctype = hs.optString("Content-Type").ifEmpty { hs.optString("content-type") }
        var method = o.optString("method", "").uppercase().ifEmpty { if (o.has("body") || o.has("form") || o.has("json")) "POST" else "GET" }
        var body: RequestBody? = when {
            o.has("form") -> FormBody.Builder().apply { val f = o.getJSONObject("form"); f.keys().forEach { k -> add(k, f.optString(k)) } }.build()
            o.has("json") -> o.get("json").toString().toRequestBody("application/json".toMediaType())
            o.has("body") -> o.getString("body").toRequestBody((ctype.ifEmpty { "text/plain" }).toMediaType())
            method == "POST" || method == "PUT" || method == "PATCH" -> "".toRequestBody((ctype.ifEmpty { "application/x-www-form-urlencoded" }).toMediaType())
            else -> null
        }
        val follow = o.optBoolean("redirect", true)
        // timeout：秒，长轮询（微信扫码状态）要等得久一点
        val client = o.optInt("timeout", 0).takeIf { it > 0 }?.let { t -> noRedirect.newBuilder().readTimeout(t.toLong(), java.util.concurrent.TimeUnit.SECONDS).build() } ?: noRedirect
        val firstHost = hostOf(url)
        var hops = 0
        while (true) {
            val b = Request.Builder().url(url)
            val curHost = hostOf(url)
            // 同一站点（同一个注册域名，如 y.qq.com 和 c.y.qq.com）之间保留凭据；换了站点就去掉
            val crossHost = siteOf(curHost) != siteOf(firstHost)
            var hasUa = false
            hs.keys().forEach { k ->
                if (k.equals("User-Agent", true)) hasUa = true
                if (!(crossHost && (k.equals("Authorization", true) || k.equals("Cookie", true)))) b.header(k, hs.optString(k))
            }
            if (!hasUa) b.header("User-Agent", UA)
            b.method(method, body)
            val call = client.newCall(b.build())
            // 调用方取消（比如退出登录页）时把连接也断掉，不让长轮询挂着
            val r = try { coroutineScope { val job = async { call.execute() }; try { job.await() } catch (e: kotlinx.coroutines.CancellationException) { call.cancel(); throw e } } }
                catch (e: java.io.IOException) { throw SourceError("网络错误：${e.message}") }
            val loc = r.header("Location")
            if (follow && r.code in listOf(301, 302, 303, 307, 308) && !loc.isNullOrEmpty()) {
                r.close()
                if (++hops > MAX_HOPS) throw SourceError("重定向次数过多")
                url = resolve(url, loc)
                check(s, url)
                if (r.code == 303 || ((r.code == 301 || r.code == 302) && method == "POST")) { method = "GET"; body = null }
                continue
            }
            return@withContext r.use {
                val out = JSONObject()
                r.headers.names().forEach { n -> out.put(n.lowercase(), JSONArray(r.headers(n))) }
                val res = JSONObject().put("status", r.code).put("url", url).put("headers", out)
                val bin = o.optBoolean("binary")
                val bytes = r.body?.let { readCapped(it, if (bin) MAX_BINARY else MAX_TEXT) } ?: ByteArray(0)
                if (bin) res.put("bodyBase64", Base64.encode(bytes)) else res.put("body", bytes.decodeToString())
                res
            }
        }
        @Suppress("UNREACHABLE_CODE") JSONObject()
    }

    /** {data(文本) | dataBase64, key, iv?, mode: cbc|ecb, padding: true, decrypt: false} → base64 */
    @OptIn(ExperimentalEncodingApi::class)
    fun aes(o: JSONObject): String {
        val data = if (o.has("dataBase64")) Base64.decode(o.getString("dataBase64")) else o.getString("data").encodeToByteArray()
        val ecb = o.optString("mode", "cbc").lowercase() == "ecb"
        val c = Cipher.getInstance("AES/${if (ecb) "ECB" else "CBC"}/${if (o.optBoolean("padding", true)) "PKCS5Padding" else "NoPadding"}")
        val key = SecretKeySpec(o.getString("key").encodeToByteArray(), "AES")
        val mode = if (o.optBoolean("decrypt")) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE
        if (ecb) c.init(mode, key) else c.init(mode, key, IvParameterSpec(o.optString("iv", "0000000000000000").encodeToByteArray()))
        return Base64.encode(c.doFinal(data))
    }
}
