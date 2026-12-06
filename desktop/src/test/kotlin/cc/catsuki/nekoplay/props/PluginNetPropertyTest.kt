package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Debug
import cc.catsuki.nekoplay.PluginNet
import cc.catsuki.nekoplay.Plugins
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.importAll
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody
import okhttp3.mockwebserver.Dispatcher
import okio.Buffer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 插件网络请求的属性测试。
 * - 0.6.8「插件无 body 的 POST 请求异常」：POST / PUT / PATCH 没传 body 时 OkHttp 报 method POST must have a request body
 * - 0.6.8（8d71fd9）「调试日志里的凭据打码」：token、Cookie、Authorization 等字段的值不能原样出现在调试面板里
 * - 0.6.8（8d71fd9）「响应体上限」：声明长度、分块传输（长度未知）、声明长度偏小时都不能读超过上限
 */
class PluginNetPropertyTest {
    private val alnum = ('a'..'z') + ('A'..'Z') + ('0'..'9')
    private val secretValue = Arb.list(Arb.element(alnum), 5..40).map { it.joinToString("") }

    @Test fun anyMethodWithOrWithoutABodyIsSentAsWritten() = runBlocking<Unit> {
        TestEnv.init()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody("ok") }
            start()
        }
        val s = Plugins.importAll("""
            // @id _prop_http
            // @name _prop_http
            // @type feature
            // @version 1.0.0
            // @api 3
            // @permissions lan
            nk.registerFeature({});
        """.trimIndent())
        try {
            // 输入空间只有 6 × 4 × 2 = 48 种，全部跑一遍（穷举）
            for (method in listOf("post", "POST", "Put", "PATCH", "patch", "DELETE")) for (kind in listOf("none", "body", "form", "json")) for (withType in listOf(false, true)) {
                val o = JSONObject().put("url", server.url("/p").toString()).put("method", method)
                if (withType) o.put("headers", JSONObject().put("Content-Type", "text/plain"))
                when (kind) {
                    "body" -> o.put("body", "x=1")
                    "form" -> o.put("form", JSONObject().put("x", "1"))
                    "json" -> o.put("json", JSONObject().put("x", 1))
                }
                val r = PluginNet.http(s, o)
                assertEquals(200, r.getInt("status"), "$method + $kind 请求失败：$r")
                val got = server.takeRequest()
                assertEquals(method.uppercase(), got.method)
                if (kind != "none") assertTrue(got.body.size > 0, "$method + $kind 的请求体丢了")
            }
        } finally { Plugins.delete(s.id); server.shutdown() }
    }

    @Test fun responsesAreReadWholeUpToTheCapAndRefusedBeyondIt() = runBlocking<Unit> {
        // declared：0 = 如实声明长度，1 = 未知（分块传输），2 = 声明得比实际小
        // 一半用例让大小贴着上限（差 -2..2 字节），边界最容易写错
        checkAll(2000, Arb.int(0..300_000), Arb.int(1..200_000), Arb.int(0..2), Arb.int(-3..2)) { n0, max, declared, edge ->
            val n = if (edge >= -2) (max + edge).coerceAtLeast(0) else n0
            val data = ByteArray(n) { (it * 31 + 7).toByte() }
            val body = object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = when (declared) { 0 -> n.toLong(); 1 -> -1L; else -> n / 2L }
                override fun source() = Buffer().write(data)
            }
            val r = runCatching { PluginNet.readCapped(body, max.toLong()) }
            if (n <= max) assertTrue(r.getOrNull()?.contentEquals(data) == true, "$n 字节、上限 $max（声明方式 $declared）没有完整读到：$r")
            else assertTrue(r.isFailure, "$n 字节超过上限 $max（声明方式 $declared）却读进来了")
        }
    }

    private val secretKeys = Arb.element(
        "token", "access_token", "refresh_token", "csrf_token", "cookie", "set-cookie", "authorization", "password", "passwd", "secret",
        "session", "sessionid", "sid", "csrf", "ticket", "music_u", "musicu", "uin",
    ).let { k -> Arb.bind(k, Arb.boolean()) { key, upper -> if (upper) key.uppercase() else key } }

    @Test fun knownCredentialFieldsNeverReachTheDebugLogVerbatim() = runBlocking<Unit> {
        val shapes = Arb.element("json", "query", "header", "form")
        val noise = Arb.list(Arb.element(alnum + listOf(' ', ',', '{', '}', '\n')), 0..30).map { it.joinToString("") }
        checkAll(3000, secretKeys, secretValue, shapes, noise, noise) { key, value, shape, before, after ->
            val field = when (shape) {
                "json" -> "{\"$key\": \"$value\", \"n\": 1}"
                "query" -> "https://x.com/api?a=1&$key=$value&b=2"
                "header" -> "$key: $value"
                else -> "$key=$value"
            }
            val out = Debug.redact("$before $field $after")
            assertFalse(value in out, "「$key」的值原样出现在调试日志里：$out")
        }
    }
}
