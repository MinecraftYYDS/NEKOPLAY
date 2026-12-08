package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** #46 局域网投放：开地址、Range、收回、权限、SSDP */
class LanServerTest {
    private val dir = File(System.getProperty("user.home"), "lan-serve").apply { mkdirs() }
    private val bytes = Random(7).nextBytes(300_000)
    private fun localTrack(name: String = "song.mp3"): Track {
        val f = File(dir, name).apply { writeBytes(bytes) }
        val t = Track("local:" + name.hashCode().toString(16), "我的 歌/1", "歌手", "专辑", 180_000, null, emptyList(), "", f.toURI().toString())
        LocalMusic.list.value = LocalMusic.list.value.filter { it.id != t.id } + t
        return t
    }
    private fun plugin(id: String, perms: String) = """
        // @id $id
        // @name $id
        // @type feature
        // @version 1.0.0
        // @api 4
        // @permissions $perms
        nk.registerFeature({
          serve(t) { return nk.lan.serve(t, { peer: '127.0.0.1' }); },
          stop(u) { return nk.lan.stop(u); },
          async find() { return await nk.lan.discover({ st: 'urn:schemas-upnp-org:device:MediaRenderer:1', timeout: 800 }); },
          has() { return [nk.host.has('lan.serve'), nk.host.has('lan.discover')]; },
        });
    """.trimIndent()

    private class Resp(val code: Int, val headers: Map<String, String>, val body: ByteArray)
    private fun get(url: String, method: String = "GET", range: String? = null): Resp {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; range?.let { c.setRequestProperty("Range", it) }
        val code = c.responseCode
        val body = runCatching { (if (code >= 400) c.errorStream else c.inputStream)?.readBytes() }.getOrNull() ?: ByteArray(0)
        val hs = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.first() }
        c.disconnect()
        return Resp(code, hs, body)
    }

    @Test fun aServedTrackCanBeFetchedWholeOrInPartsUntilStopped() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_lan_ok", "lan.serve"))
        try {
            val t = localTrack()
            val r = s.call("serve", PluginBridge.trackJson(t)) as JSONObject
            val url = r.getString("url")
            assertTrue(url.startsWith("http://127.0.0.1:"), url)
            assertTrue(url.endsWith("/%E6%88%91%E7%9A%84_%E6%AD%8C_1.mp3"), url)
            assertEquals("audio/mpeg", r.getString("mime")); assertEquals(bytes.size.toLong(), r.getLong("size"))
            assertEquals("我的 歌/1", r.getString("title")); assertEquals(180_000L, r.getLong("duration"))

            val all = get(url)
            assertEquals(200, all.code); assertContentEquals(bytes, all.body)
            assertEquals("bytes", all.headers["accept-ranges"]); assertEquals("audio/mpeg", all.headers["content-type"])
            assertTrue(all.headers["contentfeatures.dlna.org"].orEmpty().contains("DLNA.ORG_OP=01"))

            val part = get(url, range = "bytes=1000-1999")
            assertEquals(206, part.code); assertContentEquals(bytes.copyOfRange(1000, 2000), part.body)
            assertEquals("bytes 1000-1999/${bytes.size}", part.headers["content-range"])
            assertContentEquals(bytes.copyOfRange(bytes.size - 10, bytes.size), get(url, range = "bytes=-10").body)
            assertEquals(416, get(url, range = "bytes=${bytes.size}-").code)

            val head = get(url, "HEAD")
            assertEquals(200, head.code); assertEquals("${bytes.size}", head.headers["content-length"]); assertEquals(0, head.body.size)
            assertEquals(405, get(url, "POST").code)
            // 令牌不对拿不到
            assertEquals(404, get(url.replaceAfterLast(":", "") + url.substringAfterLast(":").substringBefore("/") + "/0123/x.mp3").code)

            assertEquals(1, (s.call("stop", url) as Number).toInt())
            assertEquals(0, LanServer.active()); assertEquals(0, LanServer.port, "全部收回后端口关掉")
            assertTrue(runCatching { get(url).code }.let { it.isFailure || it.getOrNull() == 404 })
        } finally { Plugins.delete(s.id) }
    }

    @Test fun stoppingCutsAStreamInProgress() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_lan_cut", "lan.serve"))
        try {
            val big = File(dir, "big.flac").apply { writeBytes(ByteArray(64 shl 20)) }
            val t = Track("local:big", "大", "a", "b", 1, null, emptyList(), "", big.toURI().toString())
            LocalMusic.list.value = LocalMusic.list.value + t
            val url = (s.call("serve", PluginBridge.trackJson(t)) as JSONObject).getString("url")
            val c = URL(url).openConnection() as HttpURLConnection
            val ins = c.inputStream
            val first = ins.read(ByteArray(1024)).toLong()
            s.call("stop", "")
            val read = runCatching { var n = first; val b = ByteArray(1 shl 16); while (true) { val k = ins.read(b); if (k < 0) break; n += k }; n }
            assertTrue(read.isFailure || read.getOrThrow() < big.length(), "收回后还把整个文件传完了：$read")
            c.disconnect()
        } finally { Plugins.delete(s.id) }
    }

    @Test fun onlyLocalOrDownloadedTracksWithPermission() = runBlocking {
        TestEnv.init()
        val no = Plugins.importAll(plugin("_lan_noperm", "lan"))
        val s = Plugins.importAll(plugin("_lan_rules", "lan.serve"))
        try {
            val t = localTrack("a.mp3")
            assertTrue(runCatching { no.call("serve", PluginBridge.trackJson(t)) }.exceptionOrNull()?.message.orEmpty().contains("lan.serve"))
            val online = Track("@x:1", "在线", "a", "b", 1, null)
            assertTrue(runCatching { s.call("serve", PluginBridge.trackJson(online)) }.exceptionOrNull()?.message.orEmpty().contains("本地歌或已下载"))
            val txt = localTrack("note.txt")
            assertTrue(runCatching { s.call("serve", PluginBridge.trackJson(txt)) }.exceptionOrNull()?.message.orEmpty().contains(".txt"))
            assertEquals(JSONArray("[true,true]").toString(), (s.call("has") as JSONArray).toString())
            // 一个插件最多同时开 8 个，多的挤掉最早的
            repeat(LanServer.MAX_PER_OWNER + 3) { s.call("serve", PluginBridge.trackJson(t)) }
            assertEquals(LanServer.MAX_PER_OWNER, LanServer.active())
            // 收回权限也收回地址
            PluginPerms.set(s.id, "lan.serve", false); assertEquals(0, LanServer.active())
            PluginPerms.set(s.id, "lan.serve", true)
            // 关掉插件就收回它开的地址
            s.call("serve", PluginBridge.trackJson(t)); assertEquals(1, LanServer.active())
            Plugins.set(s.id, false); assertEquals(0, LanServer.active())
        } finally { Plugins.delete(s.id); Plugins.delete(no.id) }
    }

    @Test fun onlyLanPeersAreAnswered() {
        assertTrue(LanServer.isLanPeer(InetAddress.getByName("192.168.1.20")))
        assertTrue(LanServer.isLanPeer(InetAddress.getByName("10.0.0.3")))
        assertTrue(LanServer.isLanPeer(InetAddress.getByName("127.0.0.1")))
        assertTrue(LanServer.isLanPeer(InetAddress.getByName("100.70.1.1")))
        assertFalse(LanServer.isLanPeer(InetAddress.getByName("8.8.8.8")))
        assertFalse(LanServer.isLanPeer(InetAddress.getByName("2001:4860::8888")))
    }

    @Test fun rangeHeaders() {
        fun p(h: String?, size: Long = 100) = LanServer.parseRange(h, size)
        assertIs<LanServer.RangeResult.Whole>(p(null)); assertIs<LanServer.RangeResult.Whole>(p("items=1-2"))
        assertIs<LanServer.RangeResult.Whole>(p("bytes=1-2,5-6")); assertIs<LanServer.RangeResult.Whole>(p("bytes=5-2"))
        assertIs<LanServer.RangeResult.Whole>(p("bytes=x-")); assertIs<LanServer.RangeResult.Whole>(p("bytes=7"))
        (p("bytes=10-") as LanServer.RangeResult.Part).let { assertEquals(10L to 99L, it.from to it.to) }
        (p("bytes=90-500") as LanServer.RangeResult.Part).let { assertEquals(90L to 99L, it.from to it.to) }
        (p("bytes=-500") as LanServer.RangeResult.Part).let { assertEquals(0L to 99L, it.from to it.to) }
        assertIs<LanServer.RangeResult.Bad>(p("bytes=100-")); assertIs<LanServer.RangeResult.Bad>(p("bytes=-0"))
        assertIs<LanServer.RangeResult.Bad>(p("bytes=0-", 0))
    }

    @Test fun discoveryCollectsRenderersOnTheLan() = runBlocking {
        TestEnv.init()
        val responder = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val old = LanServer.ssdpTarget
        LanServer.ssdpTarget = InetSocketAddress(InetAddress.getLoopbackAddress(), responder.localPort)
        val got = StringBuilder()
        val t = thread(isDaemon = true) {
            val buf = ByteArray(2048); val p = DatagramPacket(buf, buf.size)
            runCatching { responder.receive(p) }
            got.append(String(p.data, 0, p.length))
            fun send(s: String) = responder.send(DatagramPacket(s.toByteArray(), s.length, p.socketAddress))
            val st = "urn:schemas-upnp-org:device:MediaRenderer:1"
            send("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.8:8200/desc.xml\r\nST: $st\r\nUSN: uuid:spk::$st\r\nSERVER: MiAir/1\r\n\r\n")
            send("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.8:8200/desc.xml\r\nST: $st\r\nUSN: uuid:spk::$st\r\n\r\n")
            send("HTTP/1.1 200 OK\r\nLOCATION: http://example.com/desc.xml\r\nST: $st\r\nUSN: uuid:far\r\n\r\n")
            send("garbage")
        }
        val s = Plugins.importAll(plugin("_lan_find", "lan"))
        try {
            val l = s.call("find") as JSONArray
            t.join(2000)
            assertTrue(got.startsWith("M-SEARCH * HTTP/1.1\r\n") && "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" in got, got.toString())
            assertEquals(1, l.length(), l.toString())
            l.getJSONObject(0).let { assertEquals("http://192.168.1.8:8200/desc.xml", it.getString("location")); assertEquals("MiAir/1", it.getString("server")) }
        } finally { LanServer.ssdpTarget = old; responder.close(); Plugins.delete(s.id) }
    }
}
