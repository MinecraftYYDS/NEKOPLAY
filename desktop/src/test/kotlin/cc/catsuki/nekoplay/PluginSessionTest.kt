package cc.catsuki.nekoplay

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 插件底座 · 本体弹窗与长连接（#55）：nk.ui.confirm / prompt / choose、nk.net.pair / session */
class PluginSessionTest {
    private val server = MockWebServer()
    private val backoff0 = PluginSessions.backoff
    private val grace0 = PluginSessions.graceMs

    @BeforeTest fun setUp() { TestEnv.init(); PluginSessions.backoff = { 50L } }
    @AfterTest fun tearDown() {
        Plugins.delete("_s55")
        PluginSessions.backoff = backoff0; PluginSessions.graceMs = grace0; AppLife.foreground.value = true
        server.shutdown()
    }

    private val script = """
        // @id _s55
        // @name 会话测试
        // @type feature
        // @version 1.0.0
        // @api 4
        // @permissions storage, network, lan
        const log = [], W = {};
        nk.registerFeature({
          async confirm() { return await nk.ui.confirm('删除记录？', '删了就没了', { danger: true, ok: '删除' }); },
          async prompt() { return await nk.ui.prompt('起个名字', { value: 'a', hint: '名字' }); },
          async choose(multi) { return await nk.ui.choose('选一个', [{ id: 'x', label: 'X' }, 'y'], { multi, selected: ['y'] }); },
          async pair(u) { return await nk.net.pair(u); },
          paired() { return nk.net.paired(); },
          unpair(u) { nk.net.unpair(u); return true; },
          open(u) {
            const w = nk.net.session(u, { protocols: ['nk1'] });
            w.onOpen = () => log.push('open');
            w.onMessage = (d) => { log.push('msg:' + d); w.send('echo:' + d); };
            w.onClose = (c) => log.push('close:' + c.code + ':' + c.willRetry);
            w.onState = (s) => log.push('state:' + s);
            W[w.id] = w; return w.id;
          },
          log() { return log; },
          state(id) { return W[id].state; },
        });
    """.trimIndent()

    private suspend fun waitAsk(pid: String): HostAsk.Req = withTimeout(5000) {
        while (true) { HostAsk.queue.firstOrNull { it.pid == pid }?.let { return@withTimeout it }; delay(10) }
        @Suppress("UNREACHABLE_CODE") error("")
    }
    private suspend fun until(what: String, cond: suspend () -> Boolean) {
        try { withTimeout(8000) { while (!cond()) delay(20) } } catch (e: Throwable) { throw AssertionError("等不到：$what", e) }
    }
    private suspend fun log(s: JsSource): List<String> = (s.call("log") as JSONArray).let { a -> (0 until a.length()).map { a.getString(it) } }
    private fun wsUrl() = server.url("/sync").toString().replaceFirst("http", "ws")

    /** 服务器：连上就发一句 [hello]，收到的都放进 [got] */
    private fun upgrade(hello: String, got: LinkedBlockingQueue<String>, sock: LinkedBlockingQueue<WebSocket>? = null) =
        MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { sock?.add(webSocket); webSocket.send(hello) }
            override fun onMessage(webSocket: WebSocket, text: String) { got.add(text) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { got.add("closed:$code"); webSocket.close(code, null) }
        })

    @Test fun dialogsAnswerThePlugin() = runBlocking<Unit> {
        val s = Plugins.importAll(script)
        val c = async { s.call("confirm") }
        val q = waitAsk(s.id)
        assertEquals("删除记录？", q.title); assertEquals("删了就没了", q.text); assertTrue(q.danger); assertEquals("会话测试", q.from)
        HostAsk.submit(q, JSONObject())
        assertEquals(true, c.await())
        // 同一个插件同时只能有一个弹窗
        val c2 = async { s.call("confirm") }
        val q2 = waitAsk(s.id)
        assertFailsWith<SourceError> { s.call("confirm") }
        HostAsk.cancel(q2)
        assertEquals(false, c2.await())

        val p = async { s.call("prompt") }
        val qp = waitAsk(s.id)
        assertEquals("a", qp.fields.single().value)
        HostAsk.submit(qp, JSONObject().put("v", "喵喵"))
        assertEquals("喵喵", p.await())

        val one = async { s.call("choose", false) }
        val q1 = waitAsk(s.id)
        assertEquals("y", q1.fields.single().value)
        HostAsk.submit(q1, JSONObject().put("choice", "x"))
        assertEquals("x", one.await())

        val many = async { s.call("choose", true) }
        val qm = waitAsk(s.id)
        assertEquals(listOf(false, true), qm.fields.map { it.on })
        HostAsk.submit(qm, JSONObject().put("x", true).put("y", false))
        assertEquals(listOf("x"), (many.await() as JSONArray).let { a -> (0 until a.length()).map { a.getString(it) } })

        // 关掉插件：等着的弹窗一起取消
        val dangling = async { runCatching { s.call("confirm") } }
        waitAsk(s.id); s.close().join()
        assertTrue(HostAsk.queue.none { it.pid == s.id })
        dangling.await()
    }

    @Test fun sessionNeedsPairingAndReconnects() = runBlocking<Unit> {
        val got = LinkedBlockingQueue<String>(); val socks = LinkedBlockingQueue<WebSocket>()
        server.enqueue(upgrade("hi", got, socks)); server.enqueue(upgrade("again", got, socks))
        server.start()
        val s = Plugins.importAll(script)
        assertFailsWith<SourceError> { s.call("open", wsUrl()) }.also { assertTrue("配对" in it.message!!, it.message) }

        // 配对：用户拒绝 → false，同意 → true 且记下 ws://host:port
        val no = async { s.call("pair", wsUrl()) }; HostAsk.cancel(waitAsk(s.id)); assertEquals(false, no.await())
        val yes = async { s.call("pair", wsUrl()) }
        val q = waitAsk(s.id)
        assertTrue(server.port.toString() in q.text)
        HostAsk.submit(q, JSONObject()); assertEquals(true, yes.await())
        val origin = PluginSessions.originOf(wsUrl())!!
        assertEquals(listOf(origin), (s.call("paired") as JSONArray).let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals(true, s.call("pair", wsUrl()))  // 已配对不再弹窗

        val id = (s.call("open", wsUrl()) as Number).toLong()
        assertEquals("echo:hi", got.poll(8, TimeUnit.SECONDS))
        assertEquals("nk1", server.takeRequest().getHeader("Sec-WebSocket-Protocol"))
        assertTrue(PluginSessions.has(s.id))
        // 服务器异常断开 → 自动重连
        socks.take().close(1011, "boom")
        // 旧连接的关闭和新连接的消息在服务器不同线程上到达，顺序不定
        assertEquals(setOf("closed:1011", "echo:again"), setOf(got.poll(8, TimeUnit.SECONDS), got.poll(8, TimeUnit.SECONDS)))
        until("重连事件") { log(s).containsAll(listOf("close:1011:true", "state:reconnecting")) }
        // 4000–4999：服务器说别再连
        socks.take().close(4001, "go away")
        until("关闭") { "close:4001:false" in log(s) && "state:closed" in log(s) }
        assertFalse(PluginSessions.has(s.id))
        assertEquals("closed", s.call("state", id))
        assertEquals(2, server.requestCount)
    }

    @Test fun backgroundSuspendsAndUnpairCloses() = runBlocking<Unit> {
        val got = LinkedBlockingQueue<String>(); val socks = LinkedBlockingQueue<WebSocket>()
        server.enqueue(upgrade("one", got, socks)); server.enqueue(upgrade("two", got, socks))
        server.start()
        PluginSessions.graceMs = 50
        val s = Plugins.importAll(script)
        val yes = async { s.call("pair", wsUrl()) }; HostAsk.submit(waitAsk(s.id), JSONObject()); yes.await()
        s.call("open", wsUrl())
        assertEquals("echo:one", got.poll(8, TimeUnit.SECONDS))
        // 切到后台又没在放歌：断开并挂起，服务器看到下线
        AppLife.foreground.value = false
        assertEquals("closed:1001", got.poll(8, TimeUnit.SECONDS))
        until("挂起") { "state:suspended" in log(s) }
        assertTrue(PluginSessions.has(s.id))
        AppLife.foreground.value = true
        assertEquals("echo:two", got.poll(8, TimeUnit.SECONDS))
        // 用户在详情页解除配对：立刻断开，不再重连
        PluginSessions.unpair(s.id, PluginSessions.originOf(wsUrl()))
        until("解除后关闭") { "state:closed" in log(s) }
        assertFalse(PluginSessions.has(s.id))
        assertTrue(PluginSessions.paired(s.id).isEmpty())
        assertFailsWith<SourceError> { s.call("open", wsUrl()) }
    }

    @Test fun revokingNetworkClosesSessions() = runBlocking<Unit> {
        val got = LinkedBlockingQueue<String>()
        server.enqueue(upgrade("x", got)); server.start()
        val s = Plugins.importAll(script)
        val yes = async { s.call("pair", wsUrl()) }; HostAsk.submit(waitAsk(s.id), JSONObject()); yes.await()
        s.call("open", wsUrl())
        assertEquals("echo:x", got.poll(8, TimeUnit.SECONDS))
        PluginPerms.set(s.id, "lan", false)
        assertEquals("closed:1001", got.poll(8, TimeUnit.SECONDS))
        assertFalse(PluginSessions.has(s.id))
        assertFailsWith<SourceError> { s.call("open", wsUrl()) }.also { assertTrue("lan" in it.message!!) }
    }

    @Test fun originsAreNormalized() {
        assertEquals("wss://example.com:443", PluginSessions.originOf("https://Example.com/a"))
        assertEquals("wss://example.com:443", PluginSessions.originOf("wss://example.com"))
        assertEquals("ws://10.0.0.2:8080", PluginSessions.originOf("ws://10.0.0.2:8080/x?y"))
        assertEquals(null, PluginSessions.originOf("ftp://example.com"))
    }
}
