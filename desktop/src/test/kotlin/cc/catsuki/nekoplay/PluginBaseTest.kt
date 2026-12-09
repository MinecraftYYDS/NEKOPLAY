package cc.catsuki.nekoplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 插件底座 · 播放（#55）：快照与变更事件、跨设备曲目引用、播放接力 */
class PluginBaseTest {
    /** 假音频内核：打开、播放、暂停立刻生效并回报，像真的播放器那样通知引擎 */
    private class FakeAudio : Audio {
        override var listener: Audio.Listener? = null
        val opened = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
        @Volatile var playing = false
        @Volatile var open = false
        override fun open(url: String?, cacheKey: String, startMs: Long, autoplay: Boolean, meta: Track) {
            opened += meta.id to startMs; open = true; pos = startMs; if (autoplay) play() else playing = false
        }
        override fun play() { playing = true; listener?.onPlaying(true) }
        override fun pause() { if (playing) { playing = false; listener?.onPlaying(false) } }
        override fun seek(ms: Long) { pos = ms }
        override val isPlaying get() = playing
        override val idle get() = !open
        @Volatile var pos = 0L
        override val position get() = pos
        override val buffered = 0L
        override fun isCached(key: String) = false
        override fun cacheBytes() = 0L
        override fun clearCache() {}
        override var volume = 1f
        override fun applyFx(fx: Fx) {}
    }

    private lateinit var real: PlatImpl
    private val fake = FakeAudio()

    @BeforeTest fun setUp() {
        TestEnv.init()
        real = Plat.impl
        Plat.impl = object : PlatImpl by real { override val audio: Audio = fake }
        Store.init(); Engine.init()
    }
    @AfterTest fun tearDown() {
        listOf("_b55_feat", "_b55_src", "_b55_read").forEach { Plugins.delete(it) }
        Plat.impl = real
    }

    private fun plugin(id: String, perms: String, type: String, body: String) = """
        // @id $id
        // @name $id
        // @type $type
        // @version 1.0.0
        // @api 4
        // @permissions $perms
        $body
    """.trimIndent()

    private fun tracks(n: Int) = (0 until n).map { Track("loc55_$it", "T$it", "A", "Al", 180_000, null, src = "file:///nonexistent/55_$it.mp3") }

    private val feature = plugin("_b55_feat", "storage, player.control", "feature", """
        const seen = [];
        nk.on('onPlayerChange', (e) => { seen.push(e); });
        nk.registerFeature({
          snap(q) { return nk.player.snapshot({ queue: q }); },
          events() { return seen; },
          clear() { seen.length = 0; return true; },
          ref(t) { return nk.player.refOf(t); },
          async resolve(r) { return await nk.player.resolveTrack(r); },
          async prepare(o) { return await nk.player.handoff.prepare(o); },
          async release() { return await nk.player.handoff.release(); },
          async start(o) { return await nk.player.handoff.start(o); },
          mode(m) { nk.player.setMode(m); return true; },
          has() { return ['player.snapshot', 'events.player', 'player.resolveTrack', 'player.handoff', 'player.mode', 'events.on'].map(f => nk.host.has(f)); },
        });
    """.trimIndent())

    private suspend fun events(s: JsSource): List<JSONObject> = (s.call("events") as JSONArray).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private suspend fun waitEvent(s: JsSource, change: String): JSONObject = withTimeout(5_000) {
        while (true) { events(s).lastOrNull { e -> e.getJSONArray("changes").let { c -> (0 until c.length()).any { c.getString(it) == change } } }?.let { return@withTimeout it }; delay(30) }
        @Suppress("UNREACHABLE_CODE") JSONObject()
    }

    @Test fun snapshotIsConsistentAndChangesArriveOnlyWhenSomethingHappens() = runBlocking<Unit> {
        val s = Plugins.importAll(feature)
        assertEquals(List(6) { true }, (s.call("has") as JSONArray).let { a -> (0 until a.length()).map { a.getBoolean(it) } })
        assertTrue(s.has("onPlayerChange"), "nk.on 订阅的事件要算进插件能接的事件")
        val list = tracks(3)
        withContext(Dispatchers.Main) { Engine.playList(list, 1) }
        val play = waitEvent(s, "track")
        assertTrue(play.getJSONObject("snapshot").has("queueSize")); assertFalse(play.getJSONObject("snapshot").has("queue"), "事件里不带整条队列")

        val snap = s.call("snap", true) as JSONObject
        assertEquals(1, snap.getInt("index")); assertEquals("loc55_1", snap.getJSONObject("track").getString("id"))
        assertEquals(3, snap.getJSONArray("queue").length()); assertEquals(3, snap.getInt("queueSize"))
        assertTrue(snap.getBoolean("playing")); assertEquals("loop_all", snap.getString("mode"))
        val rev0 = snap.getLong("rev")

        // 什么都没变：修订号不动，也没有新事件
        s.call("clear"); delay(PlayerSnapshot.DEBOUNCE_MS * 3)
        assertEquals(rev0, (s.call("snap", false) as JSONObject).getLong("rev"))
        assertTrue(events(s).isEmpty(), "没变化不应该通知：${events(s)}")

        withContext(Dispatchers.Main) { Engine.seek(42_000) }
        val seek = waitEvent(s, "seek")
        assertEquals(42_000, seek.getJSONObject("snapshot").getLong("position"))
        assertTrue(seek.getLong("rev") > rev0)

        s.call("mode", "shuffle"); waitEvent(s, "mode")
        assertEquals("shuffle", (s.call("snap", false) as JSONObject).getString("mode"))
        val qrev = (s.call("snap", false) as JSONObject).getLong("queueRev")
        withContext(Dispatchers.Main) { Engine.enqueue(Track("loc55_x", "X", "A", "", 1000, null, src = "file:///nonexistent/x.mp3")) }
        waitEvent(s, "queue")
        assertEquals(qrev + 1, (s.call("snap", false) as JSONObject).getLong("queueRev"))
        withContext(Dispatchers.Main) { Engine.pause() }
        waitEvent(s, "play")
    }

    @Test fun trackRefsResolveAndSayWhyNot() = runBlocking {
        val src = Plugins.importAll(plugin("_b55_src", "storage", "source", """
            nk.register({
              search() { return []; }, stream() { return { url: '' }; },
              track(id) { if (id === 'a') return { id: 'a', title: '真名', artist: '歌手', duration: 1000 }; if (id === 'c') return { error: 'login' }; return null; },
            });
        """.trimIndent()))
        val s = Plugins.importAll(feature)
        val ref = s.call("ref", PluginBridge.trackJson(Track("@_b55_src:a", "旧名", "歌手", "专辑", 1000, "https://img.example/a.jpg"))) as JSONObject
        assertEquals("plugin", ref.getString("kind")); assertEquals("_b55_src", ref.getString("plugin")); assertEquals("a", ref.getString("id"))
        assertEquals("https://img.example/a.jpg", ref.getString("cover"))
        assertFalse(ref.toString().contains("file:"), "引用里不能有本地路径")
        assertNull(s.call("ref", PluginBridge.trackJson(Track("local:1", "本地", "A", "", 0, null, src = "file:///home/me/a.mp3"))), "本地文件第一版不给引用")

        val ok = s.call("resolve", ref) as JSONObject
        assertTrue(ok.getBoolean("ok")); assertTrue(ok.getBoolean("verified"))
        assertEquals("@_b55_src:a", ok.getJSONObject("track").getString("id")); assertEquals("真名", ok.getJSONObject("track").getString("title"))
        fun reason(r: JSONObject) = (kotlinx.coroutines.runBlocking { s.call("resolve", r) } as JSONObject).let { assertFalse(it.getBoolean("ok")); it.getString("reason") }
        assertEquals("not_found", reason(JSONObject(ref.toString()).put("id", "b")))
        assertEquals("login_required", reason(JSONObject(ref.toString()).put("id", "c")))
        assertEquals("plugin_missing", reason(JSONObject(ref.toString()).put("plugin", "_b55_nope")))
        assertEquals("invalid_ref", reason(JSONObject().put("kind", "plugin")))
        assertEquals("unsupported", reason(JSONObject().put("kind", "local").put("path", "/home/me/a.mp3")))
        assertEquals("invalid_ref", reason(JSONObject().put("kind", "webdav").put("library", "x").put("path", "../etc/passwd")))
        assertEquals("library_missing", reason(JSONObject().put("kind", "webdav").put("library", "someone-else").put("path", "music/a.mp3")))
        Plugins.set(src.id, false)
        assertEquals("plugin_off", reason(ref))
    }

    @Test fun handoffPreparesSilentlyThenReleasesAndStarts() = runBlocking {
        val s = Plugins.importAll(feature)
        val list = tracks(4)
        // 测试用的歌没有进本机曲库：先放进队列，宿主才认得出它们的文件地址
        withContext(Dispatchers.Main) { Engine.playList(list, 0); Engine.pause() }
        val prep = s.call("prepare", JSONObject().put("tracks", PluginBridge.tracksJson(list)).put("index", 2).put("position", 61_000).put("mode", "loop_one")) as JSONObject
        assertTrue(prep.getBoolean("ok"), prep.toString())
        val snap = prep.getJSONObject("snapshot")
        assertFalse(snap.getBoolean("playing"), "准备阶段不能出声"); assertTrue(snap.getBoolean("ready"))
        assertEquals(2, snap.getInt("index")); assertEquals(61_000, snap.getLong("position")); assertEquals("loop_one", snap.getString("mode"))
        assertEquals("loc55_2" to 61_000L, fake.opened.last()); assertFalse(fake.playing)

        val started = s.call("start", JSONObject().put("position", 62_500)) as JSONObject
        assertTrue(started.getBoolean("ok"), started.toString()); assertTrue(fake.playing)
        assertEquals(62_500, started.getJSONObject("snapshot").getLong("position"))

        val rel = s.call("release") as JSONObject
        assertTrue(rel.getBoolean("ok")); assertFalse(fake.playing); assertFalse(rel.getJSONObject("snapshot").getBoolean("playing"))

        val bad = s.call("prepare", JSONObject().put("tracks", JSONArray().put(JSONObject().put("kind", "plugin").put("plugin", "_b55_nope").put("id", "1"))).put("index", 0)) as JSONObject
        assertFalse(bad.getBoolean("ok")); assertEquals("plugin_missing", bad.getString("reason"))
    }

    @Test fun handoffNeedsPlayerControl() = runBlocking {
        val s = Plugins.importAll(plugin("_b55_read", "storage, player.read", "feature", """
            nk.registerFeature({
              snap() { return nk.player.snapshot().rev >= 0; },
              async prep() { try { await nk.player.handoff.prepare({ tracks: [] }); return 'ran'; } catch (e) { return String(e.message || e); } },
              mode() { try { nk.player.setMode('shuffle'); return 'ran'; } catch (e) { return String(e.message || e); } },
            });
        """.trimIndent()))
        assertEquals(true, s.call("snap"))
        assertTrue((s.call("prep") as String).contains("player.control"))
        assertTrue((s.call("mode") as String).contains("player.control"))
        PluginPerms.set(s.id, "player.read", false)
        assertTrue(runCatching { s.call("snap") }.exceptionOrNull()?.message.orEmpty().contains("player.read"))
    }

    @Test fun webdavPathsCannotClimbOut() {
        assertEquals("a/b.mp3", TrackRefs.safeRel("a/b.mp3"))
        listOf("", "/abs.mp3", "../x", "a/../../x", "a/./b", "a\\..\\b", "%2E%2E/x").forEach { assertNull(TrackRefs.safeRel(it), it) }
    }
}
