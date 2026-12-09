package okio

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** iOS 版 okio.ByteString：只有长连接收二进制消息时用到的部分 */
class ByteString(private val data: ByteArray) {
    @OptIn(ExperimentalEncodingApi::class)
    fun base64(): String = Base64.encode(data)
    fun toByteArray(): ByteArray = data.copyOf()
    val size: Int get() = data.size
}
