package okhttp3

import java.io.toByteArray
import kotlinx.cinterop.*
import platform.Foundation.*
import platform.darwin.*

// iOS 版 OkHttp WebSocket：用 NSURLSessionWebSocketTask 实现插件长连接（PluginSessions）用到的部分

interface WebSocket {
    fun send(text: String): Boolean
    fun close(code: Int, reason: String?): Boolean
    fun cancel()
}

abstract class WebSocketListener {
    open fun onOpen(webSocket: WebSocket, response: Response) {}
    open fun onMessage(webSocket: WebSocket, text: String) {}
    open fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {}
    open fun onClosing(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onClosed(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {}
}

/** NSURLSession 的回调对象（ObjC 类不能同时实现 Kotlin 接口，所以单独一个类转给 [IosWebSocket]） */
private class WsDelegate(private val ws: IosWebSocket) : NSObject(), NSURLSessionWebSocketDelegateProtocol {
    override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didOpenWithProtocol: String?) = ws.opened(didOpenWithProtocol)
    override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didCloseWithCode: NSURLSessionWebSocketCloseCode, reason: NSData?) =
        ws.closed(didCloseWithCode.toInt(), reason?.toByteArray()?.decodeToString() ?: "")
    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) = ws.completed(didCompleteWithError)
}

internal class IosWebSocket(private val request: Request, private val listener: WebSocketListener, timeoutMs: Long, private val pingMs: Long) : WebSocket {
    private var task: NSURLSessionWebSocketTask? = null
    private var session: NSURLSession? = null
    private var done = false
    private var open = false

    init {
        val c = NSURLSessionConfiguration.ephemeralSessionConfiguration
        c.HTTPShouldSetCookies = false
        c.HTTPCookieStorage = null
        c.URLCache = null
        c.timeoutIntervalForRequest = timeoutMs / 1000.0
        val s = NSURLSession.sessionWithConfiguration(c, WsDelegate(this), null)
        session = s
        val u = NSURL.URLWithString(request.url)
        if (u == null) fail(java.io.IOException("网址无效：${request.url}"))
        else {
            val req = NSMutableURLRequest.requestWithURL(u)
            req.HTTPShouldHandleCookies = false
            for ((k, v) in request.headers.list) req.setValue(v, forHTTPHeaderField = k)
            val t = s.webSocketTaskWithRequest(req)
            task = t; t.resume()
        }
    }

    private fun receive() {
        val t = task ?: return
        t.receiveMessageWithCompletionHandler { msg, err ->
            if (err != null) { fail(java.io.IOException(err.localizedDescription)); return@receiveMessageWithCompletionHandler }
            if (msg != null) {
                if (msg.type == NSURLSessionWebSocketMessageTypeString) msg.string?.let { listener.onMessage(this, it) }
                else msg.data?.let { listener.onMessage(this, okio.ByteString(it.toByteArray())) }
            }
            if (!done) receive()
        }
    }

    private fun ping() {
        if (pingMs <= 0) return
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, pingMs * 1_000_000L), dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)) {
            val t = task
            if (!done && t != null) t.sendPingWithPongReceiveHandler { err -> if (err != null) fail(java.io.IOException(err.localizedDescription)) else ping() }
        }
    }

    private fun fail(e: Throwable) {
        if (done) return
        done = true
        task?.cancel(); session?.invalidateAndCancel()
        listener.onFailure(this, e, null)
    }

    internal fun opened(protocol: String?) {
        open = true
        val hs = if (protocol != null) listOf("Sec-WebSocket-Protocol" to protocol) else emptyList()
        listener.onOpen(this, Response(request, 101, "Switching Protocols", Headers(hs), null))
        receive(); ping()
    }

    /** 关闭握手完成（系统已自动回应对方的关闭帧） */
    internal fun closed(code: Int, reason: String) {
        if (done) return
        done = true
        listener.onClosing(this, code, reason)
        listener.onClosed(this, code, reason)
        session?.finishTasksAndInvalidate()
    }

    internal fun completed(err: NSError?) {
        if (err != null) fail(java.io.IOException(err.localizedDescription))
        else if (!done) { done = true; listener.onClosed(this, 1006, "") }
    }

    override fun send(text: String): Boolean {
        val t = task ?: return false
        if (done || !open) return false
        t.sendMessage(NSURLSessionWebSocketMessage(string = text)) { err -> if (err != null) fail(java.io.IOException(err.localizedDescription)) }
        return true
    }

    @OptIn(BetaInteropApi::class)
    override fun close(code: Int, reason: String?): Boolean {
        val t = task ?: return false
        if (done) return false
        val data = reason?.let { NSString.create(string = it).dataUsingEncoding(NSUTF8StringEncoding) }
        t.cancelWithCloseCode(code.toLong(), data)
        return true
    }

    override fun cancel() {
        done = true
        task?.cancel(); session?.invalidateAndCancel()
    }
}
