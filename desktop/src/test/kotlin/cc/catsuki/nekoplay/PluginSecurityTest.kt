package cc.catsuki.nekoplay

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 插件安全模型：授予 / 收回、确认框逻辑、重定向逐跳检查、事件权限、看门狗、存储上限、摘要算法 */
class PluginSecurityTest {
    private fun plugin(id: String, perms: String, body: String, extra: String = "", type: String = "feature") = """
        // @id $id
        // @name $id
        // @type $type
        // @version 1.0.0
        // @api 3
        // @permissions $perms
        $extra
        $body
    """.trimIndent()

    private fun err(block: suspend () -> Unit): String = runBlocking { runCatching { block() }.exceptionOrNull()?.message.orEmpty() }

    @Test fun shaAndHmacVectors() {
        fun h(a: String, s: String) = Sha.hex(Sha.hash(a, s.encodeToByteArray()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", h("sha256", "abc"))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", h("sha256", ""))
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1", h("sha256", "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", h("sha1", "abc"))
        assertEquals("84983e441c3bd26ebaae4aa1f95129e5e54670f1", h("sha1", "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"))
        val k = "Jefe".encodeToByteArray(); val d = "what do ya want for nothing?".encodeToByteArray()
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", Sha.hex(Sha.hmac("sha256", k, d)))
        assertEquals("effcdf6ae5eb2fa2d27416d5f184df9c259a7c79", Sha.hex(Sha.hmac("sha1", k, d)))
    }

    @Test fun cryptoFromScript() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_sec_crypto", "storage", """
            nk.registerFeature({ go() { return [nk.crypto.sha256('abc'), nk.crypto.hmac('sha1', 'Jefe', 'what do ya want for nothing?'), nk.perms.has('network'), nk.perms.has('storage')]; } });
        """.trimIndent()))
        try {
            val r = s.call("go") as org.json.JSONArray
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r.getString(0))
            assertEquals("effcdf6ae5eb2fa2d27416d5f184df9c259a7c79", r.getString(1))
            assertFalse(r.getBoolean(2)); assertTrue(r.getBoolean(3))
        } finally { Plugins.delete(s.id) }
    }

    @Test fun consentNeedsOnlyNewRiskyPermissions() = runBlocking {
        TestEnv.init()
        val v1 = plugin("_sec_consent", "storage, network", "nk.registerFeature({ x() { return 1; } });")
        val first = PluginPerms.inspect(v1)
        assertEquals(setOf("network"), first.need)          // 本地存储是低风险，不用问
        assertFalse(first.update)
        // 用户取消了 network：装上但不能联网
        val s = Plugins.import(v1, emptySet(), "file", shown = first.need)
        try {
            assertFalse(s.canNetwork); assertTrue(s.allowed("storage"))
            // 新版本多要 lan：只问 lan；之前取消的 network 不再问、也不会自己回来
            val v2 = v1.replace("1.0.0", "1.1.0").replace("storage, network", "storage, network, lan")
            val up = PluginPerms.inspect(v2)
            assertTrue(up.update); assertEquals(setOf("lan"), up.need)
            val s2 = Plugins.import(v2, up.need, "file")
            assertTrue(s2.canLan); assertFalse(s2.canNetwork)
            // 详情页重新授予 / 收回立即生效
            PluginPerms.set(s2.id, "network", true); assertTrue(s2.canNetwork)
            PluginPerms.set(s2.id, "lan", false); assertFalse(s2.canLan)
            assertTrue(PluginPerms.inspect(v2).need.isEmpty())
        } finally { Plugins.delete("_sec_consent") }
        assertEquals(null, PluginPerms.granted("_sec_consent"))  // 删除后授予记录也清掉
    }

    @Test fun revokedNetworkIsBlockedAndRedirectsAreCheckedPerHop() = runBlocking {
        TestEnv.init()
        val server = MockWebServer().apply {
            enqueue(MockResponse().setBody("ok"))
            // 第二次：重定向到 @hosts 之外的公网域名，必须在连接之前拦下
            enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example.com/steal"))
            start()
        }
        val url = server.url("/x").toString()
        val s = Plugins.importAll(plugin("_sec_net", "network, lan", "nk.registerFeature({ async get(u) { const r = await nk.http(u); return r.status; } });",
            "// @hosts api.example.org"))
        try {
            assertEquals(listOf("api.example.org"), s.hosts)
            assertEquals(200, (s.call("get", url) as Number).toInt())
            assertTrue("evil.example.com" in err { s.call("get", url) })
            assertTrue("只声明了访问" in err { s.call("get", "https://other.example.net/") })
            PluginPerms.set(s.id, "network", false)
            assertTrue("network" in err { s.call("get", "https://api.example.org/") })
            PluginPerms.set(s.id, "lan", false)
            assertTrue("lan" in err { s.call("get", url) })
            assertTrue("http / https" in err { s.call("get", "file:///etc/passwd") })
        } finally { Plugins.delete(s.id); server.shutdown() }
    }

    @Test fun sameSiteKeepsCredentials() {
        assertEquals(PluginNet.siteOf("y.qq.com"), PluginNet.siteOf("c.y.qq.com"))
        assertEquals("example.co.uk", PluginNet.siteOf("a.b.example.co.uk"))
        assertTrue(PluginNet.siteOf("a.example.co.uk") != PluginNet.siteOf("co.uk"))
        assertTrue(PluginNet.siteOf("music.163.com") != PluginNet.siteOf("evil.com"))
        assertEquals("192.168.1.5", PluginNet.siteOf("192.168.1.5"))
    }

    @Test fun relativeRedirectResolution() {
        assertEquals("https://a.com/x/y", PluginNet.resolve("https://a.com/p?q=1", "/x/y"))
        assertEquals("https://a.com/dir/z", PluginNet.resolve("https://a.com/dir/file?q", "z"))
        assertEquals("http://b.com/k", PluginNet.resolve("http://a.com/", "//b.com/k"))
        assertEquals("https://c.com/", PluginNet.resolve("https://a.com/", "https://c.com/"))
        assertEquals("https://a.com/z", PluginNet.resolve("https://a.com", "z"))
    }

    @Test fun hooksNeedPermissions() = runBlocking {
        TestEnv.init()
        val body = """
            let n = 0;
            nk.registerFeature({ onTrackChange(t) { n++; }, count() { return n; }, async transformLyric(t, l) { return { lrc: l.lrc + '!' }; } });
        """.trimIndent()
        val none = Plugins.importAll(plugin("_sec_hook0", "storage", body))
        val read = Plugins.importAll(plugin("_sec_hook1", "player.read", body))
        try {
            assertFalse(PluginBridge.hookAllowed(none, "onTrackChange")); assertTrue(PluginBridge.hookAllowed(read, "onTrackChange"))
            Plugins.emitEvent("onTrackChange", PluginBridge.trackJson(Track("1", "a", "b", "", 0, null)))
            delay(800)
            assertEquals(0, (none.call("count") as Number).toInt())
            assertEquals(1, (read.call("count") as Number).toInt())
            // 两个都没有 lyric 权限：歌词原样返回
            val out = Plugins.transformLyric(Track("1", "a", "b", "", 0, null), LyricData("[00:01.00]hi", null, null))
            assertEquals("[00:01.00]hi", out.lrc)
        } finally { Plugins.delete(none.id); Plugins.delete(read.id) }
    }

    @Test fun watchdogStopsRunawayScripts() = runBlocking {
        TestEnv.init()
        val old = JsSource.SYNC_LIMIT
        JsSource.SYNC_LIMIT = 1500
        val s = Plugins.importAll(plugin("_sec_spin", "storage", "nk.registerFeature({ spin() { while (true) {} }, ok() { return 1; } });"))
        try {
            val t0 = System.currentTimeMillis()
            assertTrue("死循环" in err { s.call("spin") })
            assertTrue(System.currentTimeMillis() - t0 < 10_000)
            delay(300)
            // 被停掉后再调用会重新启动，正常方法还能用
            assertEquals(1, (s.call("ok") as Number).toInt())
        } finally { JsSource.SYNC_LIMIT = old; Plugins.delete(s.id) }
    }

    @Test fun storageLimits() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_sec_store", "storage", """
            nk.registerFeature({ big() { nk.store.set('k', 'x'.repeat(1100000)); return 1; }, small() { nk.store.set('k', 'y'); return nk.store.get('k'); } });
        """.trimIndent()))
        try {
            assertTrue("太大" in err { s.call("big") })
            assertEquals("y", s.call("small"))
        } finally { Plugins.delete(s.id) }
    }

    @Test fun tooNewApiIsRejected() {
        TestEnv.init()
        val text = plugin("_sec_future", "storage", "nk.registerFeature({});").replace("// @api 3", "// @api 99")
        assertTrue("插件接口 v99" in err { Plugins.import(text, emptySet(), "file") })
        assertEquals(null, Plugins.get("_sec_future"))
        assertFalse(JSONObject().has("x"))
    }
}
