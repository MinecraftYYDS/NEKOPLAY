package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Plugin API v3：能力探测、入口 / 动作声明、定时器、权限守门 */
class PluginApiV3Test {
    private fun plugin(id: String, perms: String, body: String, extra: String = "") = """
        // @id $id
        // @name $id
        // @type feature
        // @version 1.0.0
        // @api 3
        // @permissions $perms
        $extra
        $body
    """.trimIndent()

    @Test fun hostFeaturesAndContributions() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_v3_contrib", "storage", """
            nk.registerFeature({
              entries: [{ id: 'main', title: '我的工具', icon: 'chart', where: ['nav', 'home'] }, { id: 'x' }, { title: '没有 id 的会被忽略' }],
              actions: [{ id: 'share', title: '分享这首' }],
              info() { return { api: nk.host.api, timer: nk.host.has('timer'), nope: nk.host.has('nope'), n: nk.host.features.length }; },
              async onAction(a, p) { return { toast: a + ':' + (p.track ? p.track.title : '') }; },
            });
        """.trimIndent()))
        try {
            val info = s.call("info") as JSONObject
            assertEquals(PluginBridge.API, info.getInt("api"))
            assertTrue(info.getBoolean("timer")); assertFalse(info.getBoolean("nope"))
            assertEquals(PluginBridge.features().size, info.getInt("n"))

            val es = PluginBridge.entriesOf(s)
            assertEquals(listOf("main", "x"), es.map { it.id })
            assertEquals(setOf("nav", "home"), es[0].where); assertEquals("main", es[0].route); assertEquals("chart", es[0].icon)
            assertEquals(setOf("nav"), es[1].where); assertEquals("_v3_contrib", es[1].title)
            assertTrue(PluginBridge.entries("home").any { it.pid == s.id && it.id == "main" })
            val acts = PluginBridge.actionsOf(s)
            assertEquals(1, acts.size); assertEquals(setOf("track"), acts[0].where)

            val r = Plugins.dispatchPageAction(s.id, "share", JSONObject().put("track", PluginBridge.trackJson(Track("@x:1", "歌名", "歌手", "", 1000, null))))
            assertEquals("share:歌名", r?.optString("toast"))
        } finally { Plugins.delete(s.id) }
    }

    @Test fun timersRunAndCanBeCleared() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_v3_timer", "storage", """
            let n = 0, iv = 0;
            nk.registerFeature({
              async sleepy() { const t0 = Date.now(); await nk.sleep(120); return Date.now() - t0; },
              startTick() { iv = setInterval(() => { n++; }, 1000); return iv > 0; },
              stopTick() { clearInterval(iv); return n; },
              once() { let hit = false; const id = setTimeout(() => { hit = true; }, 60); clearTimeout(id); return id > 0; },
            });
        """.trimIndent()))
        try {
            assertTrue((s.call("sleepy") as Number).toLong() >= 100)
            assertEquals(true, s.call("once"))
            assertEquals(true, s.call("startTick"))
            assertTrue(s.hasTimers)
            kotlinx.coroutines.delay(2300)
            val n = (s.call("stopTick") as Number).toInt()
            assertTrue(n >= 2, "interval fired $n times")
            assertFalse(s.hasTimers)
        } finally { Plugins.delete(s.id) }
    }

    @Test fun playerAndLibraryNeedPermissions() = runBlocking {
        TestEnv.init()
        val body = """
            nk.registerFeature({
              state() { return nk.player.state(); },
              liked() { return nk.library.likedIds(); },
              skip() { nk.player.next(); return true; },
            });
        """.trimIndent()
        val none = Plugins.importAll(plugin("_v3_noperm", "storage", body))
        val read = Plugins.importAll(plugin("_v3_read", "player.read, library.read", body))
        try {
            assertTrue(runCatching { none.call("state") }.exceptionOrNull()?.message?.contains("player.read") == true)
            assertTrue(runCatching { none.call("liked") }.exceptionOrNull()?.message?.contains("library.read") == true)
            val st = read.call("state") as JSONObject
            assertTrue(st.has("playing") && st.has("queueSize") && st.has("position"))
            assertTrue(read.call("liked") is org.json.JSONArray)
            // 只能读不能控：切歌要 player.control
            assertTrue(runCatching { read.call("skip") }.exceptionOrNull()?.message?.contains("player.control") == true)
        } finally { Plugins.delete(none.id); Plugins.delete(read.id) }
    }
}
