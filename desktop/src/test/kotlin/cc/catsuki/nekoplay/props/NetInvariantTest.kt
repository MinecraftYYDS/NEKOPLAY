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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 插件网络的隐含不变量（第四条）。
 * - 门控看的主机和 OkHttp 真正连的主机必须是同一个
 * - JDK 会解析成本机 / 内网的字面地址，门控都要当内网
 * - 凭据头的值不能出现在调试日志里
 */
class NetInvariantTest {
    private val octet = Arb.int(0..255)

    /** JDK 认作本机 / 内网的地址（和 isPrivateHost 的范围一致：含 100.64/10） */
    private fun jdkPrivate(a: InetAddress): Boolean {
        val b = a.address
        val cgnat = b.size == 4 && (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
        // JDK 的 isSiteLocalAddress 只认旧的 fec0::/10，IPv6 唯一本地地址 fc00::/7 也是局域网
        val ula = b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc
        // 0.0.0.0/8「本网络」：JDK 只认 0.0.0.0，门控整段都拦（0.0.0.0 在 Linux 上会连到本机）
        val thisNet = b.size == 4 && b[0].toInt() == 0
        return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || cgnat || ula || thisNet
    }

    /** 同一个 IPv4 地址的各种字面写法：点分、a.b.c、a.b、单个十进制整数（JDK 和 glibc 都接受） */
    private val ipv4Forms = Arb.bind(octet, octet, octet, octet, Arb.int(0..3)) { a, b, c, d, form ->
        val n = (a.toLong() shl 24) or (b.toLong() shl 16) or (c.toLong() shl 8) or d.toLong()
        when (form) {
            0 -> "$a.$b.$c.$d"
            1 -> "$a.$b.${(c shl 8) or d}"
            2 -> "$a.${(b shl 16) or (c shl 8) or d}"
            else -> "$n"
        }
    }

    /** IPv6 的各种写法：完整八段、补零、大写、映射 IPv4 的完整写法 */
    private val ipv6Forms = Arb.bind(Arb.element("::1", "fe80::1", "fd00::5", "2001:db8::1", "::ffff:10.0.0.1", "::ffff:8.8.8.8"), Arb.int(0..2)) { base, form ->
        val full = InetAddress.getByName(base).let { if (it.address.size == 4) "0:0:0:0:0:ffff:" + it.hostAddress.split('.').map(String::toInt).let { p -> "%x:%x".format(p[0] shl 8 or p[1], p[2] shl 8 or p[3]) } else it.hostAddress }
        when (form) { 0 -> full; 1 -> full.split(':').joinToString(":") { it.padStart(4, '0') }; else -> full.uppercase() }
    }

    @Test fun everyLiteralTheJdkResolvesToAPrivateAddressIsTreatedAsPrivate() = runBlocking<Unit> {
        checkAll(3000, Arb.bind(ipv4Forms, ipv6Forms, Arb.boolean()) { v4, v6, six -> if (six) v6 else v4 }) { lit ->
            val addr = InetAddress.getByName(lit)
            val host = PluginNet.hostOf(if (':' in lit) "http://[$lit]/x" else "http://$lit/x")
            // 双向都要对：内网放过去是漏洞，公网拦下来是误伤
            assertEquals(jdkPrivate(addr), PluginNet.isPrivateHost(host), "$lit 实际连到 ${addr.hostAddress}，门控判断反了")
        }
    }

    /** 主机前后夹各种分隔符：反斜杠、@、#、?、端口、用户信息 */
    private val trickyUrls = Arb.bind(
        Arb.element("http://", "https://", "HTTP://", "http:///", "http://\\"),
        Arb.element("", "user@", "u:p@", "a@b@"),
        Arb.element(
            "127.0.0.1", "api.example.org", "evil.com", "[::1]", "LOCALHOST", "Api.Example.org", "%31%32%37.0.0.1", "127.1",
            "[0:0:0:0:0:0:0:1]", "[::ffff:127.0.0.1]", "[0000::0001]", "localhost.", "api.example.org.", "\uFF11\uFF12\uFF17.0.0.1", "api%2eexample.org",
        ),
        Arb.element("", "\\", "/", "?", "#", "@", ":8080", "\\@", "%40", ";", "%2f"),
        Arb.element("", "api.example.org", "127.0.0.1", "evil.com"),
        Arb.element("", "/x", "?q=1", "#f", "\\y"),
    ) { sc, ui, h, sep, h2, tail -> "$sc$ui$h$sep$h2$tail" }

    /** 只有 network 权限、只声明 api.example.org 的插件：门控放行的地址，OkHttp 真正连的主机也必须在放行范围里 */
    @Test fun whatTheGateLetsThroughIsWhereOkHttpConnects() = runBlocking<Unit> {
        fun allowed(h: String) = !PluginNet.isPrivateHost(h) && (h == "api.example.org" || h.endsWith(".api.example.org"))
        checkAll(5000, trickyUrls) { url ->
            val real = url.toHttpUrlOrNull()?.host ?: return@checkAll
            // 门控认不出来的主机直接拒绝，算安全
            val gate = cc.catsuki.nekoplay.NetAddr.host(url) ?: return@checkAll
            assertTrue(gate == real, "门控看的是 $gate，OkHttp 连的是 $real：$url")
            if (allowed(gate)) assertTrue(allowed(real), "门控看的是 $gate（放行），OkHttp 实际连 $real：$url")
        }
    }

    @Test fun networkOnlyPluginsCannotReachLoopbackThroughAlternateSpellings() = runBlocking<Unit> {
        TestEnv.init()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody("ok") }
            start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        }
        suspend fun plugin(id: String, hosts: String) = Plugins.importAll("""
            // @id $id
            // @name $id
            // @type feature
            // @version 1.0.0
            // @api 3
            // @permissions network
            $hosts
            nk.registerFeature({});
        """.trimIndent())
        val scoped = plugin("_inv_net_scoped", "// @hosts api.example.org")
        val open = plugin("_inv_net_open", "")
        try {
            val p = server.port
            val reached = mutableListOf<String>()
            val tries = listOf(
                scoped to "http://127.0.0.1:$p\\@api.example.org/",
                open to "http://127.1:$p/", open to "http://2130706433:$p/", open to "http://[0:0:0:0:0:0:0:1]:$p/", open to "http://127.0.0.1:$p\\@x.com/",
            )
            for ((s, u) in tries) {
                val before = server.requestCount
                runCatching { PluginNet.http(s, JSONObject().put("url", u)) }
                if (server.requestCount > before) reached += "${s.id}: $u"
            }
            assertTrue(reached.isEmpty(), "没有 lan 权限的插件连到了本机：\n" + reached.joinToString("\n"))
        } finally { Plugins.delete(scoped.id); Plugins.delete(open.id); server.shutdown() }
    }

    private val alnum = ('a'..'z') + ('A'..'Z') + ('0'..'9')
    private val secret = Arb.list(Arb.element(alnum), 8..40).map { it.joinToString("") }

    @Test fun credentialHeaderValuesNeverReachTheDebugLog() = runBlocking<Unit> {
        val shapes = Arb.element("bearer", "basic", "cookie-other", "cookie-second", "json-bearer")
        checkAll(2000, secret, shapes, Arb.element("ab", "MUSIC_A", "qm_keyst", "wxuin", "p_skey")) { v, shape, cname ->
            val line = when (shape) {
                "bearer" -> "Authorization: Bearer $v"
                "basic" -> "authorization: Basic $v"
                "cookie-other" -> "Cookie: $cname=$v"
                "cookie-second" -> "Cookie: uin=1; $cname=$v"
                else -> "{\"authorization\": \"Bearer $v\"}"
            }
            val out = Debug.redact(line)
            assertFalse(v in out, "凭据原样出现在调试日志里：$out")
        }
    }

    @Test fun anyMethodWithABodyEitherSendsOrFailsWithAPluginError() = runBlocking<Unit> {
        TestEnv.init()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody("ok") }
            start()
        }
        val s = Plugins.importAll("""
            // @id _inv_method
            // @name _inv_method
            // @type feature
            // @version 1.0.0
            // @api 3
            // @permissions lan
            nk.registerFeature({});
        """.trimIndent())
        try {
            val bad = mutableListOf<String>()
            for (m in listOf("GET", "HEAD", "OPTIONS", "DELETE")) for (kind in listOf("body", "form", "json")) {
                val o = JSONObject().put("url", server.url("/p").toString()).put("method", m)
                when (kind) { "body" -> o.put("body", "x"); "form" -> o.put("form", JSONObject().put("x", "1")); else -> o.put("json", JSONObject()) }
                val e = runCatching { PluginNet.http(s, o) }.exceptionOrNull()
                if (e != null && e !is cc.catsuki.nekoplay.SourceError) bad += "$m + $kind → ${e::class.simpleName}: ${e.message}"
            }
            assertTrue(bad.isEmpty(), "这些组合抛出了插件看不懂的内部异常：\n" + bad.joinToString("\n"))
        } finally { Plugins.delete(s.id); server.shutdown() }
    }
}
