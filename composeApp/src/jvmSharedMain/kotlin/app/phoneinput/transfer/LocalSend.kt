package app.phoneinput.transfer

import app.phoneinput.protocol.ScreenWire
import app.phoneinput.secure.SecureChannel
import kotlinx.serialization.json.*
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.KeyPair
import java.util.Base64
import java.util.UUID

// LocalSend v2 Upload API。HTTP 运行在 FreeControl 的加密隧道内，一次只发送一个附件。
internal const val API = "/api/localsend/v2"
internal const val PREPARE = "$API/prepare-upload"
internal const val MAX_METADATA = 65536
internal const val ATTACHMENT = 80
internal const val PATH_HEADER = "X-PhoneInput-Path"
internal data class HttpHead(val line: String, val size: Long, val path: String?)

internal fun InputStream.httpHead(): HttpHead {
    val buf = ByteArrayOutputStream()
    var last = 0
    while (last != 0x0d0a0d0a) {
        require(buf.size() < 16384)
        val b = read()
        if (b < 0) throw EOFException("电脑已关闭连接，请确认电脑端已更新")
        buf.write(b)
        last = (last shl 8) or b
    }
    val lines = buf.toString("US-ASCII").split("\r\n")
    var size: Long? = null
    var path: String? = null
    for (line in lines.drop(1)) {
        val name = line.substringBefore(':')
        val value = line.substringAfter(':').trim()
        if (name.equals("Content-Length", true)) {
            require(size == null)
            size = value.toLong().also { require(it >= 0) }
        }
        require(!name.equals("Transfer-Encoding", true))
        if (name.equals(PATH_HEADER, true)) path = Base64.getDecoder().decode(value).decodeToString()
    }
    return HttpHead(lines.first(), requireNotNull(size), path)
}

internal fun InputStream.metadata(size: Long): JsonObject {
    require(size in 1L..MAX_METADATA.toLong())
    val data = ByteArray(size.toInt())
    DataInputStream(this).readFully(data)
    return Json.parseToJsonElement(data.decodeToString(throwOnInvalidSequence = true)).jsonObject
}

internal fun uploadRoute(session: String, id: String, token: String): String {
    fun encoded(text: String) = URLEncoder.encode(text, "UTF-8")
    return "$API/upload?sessionId=${encoded(session)}&fileId=${encoded(id)}&token=${encoded(token)}"
}

private fun OutputStream.post(route: String, size: Long, type: String) {
    write(("POST $route HTTP/1.1\r\nHost: localhost\r\nContent-Type: $type\r\nContent-Length: $size\r\n\r\n").encodeToByteArray())
}

private fun InputStream.response(): HttpHead {
    val head = httpHead()
    val status = head.line.split(' ').getOrNull(1)
    if (status != "200") throw IOException(when (status) {
        "403" -> "请先在电脑端允许这台手机控制"
        "400" -> "电脑无法接收这个文件名或大小"
        "507" -> "电脑下载目录空间不足"
        else -> "电脑接收失败（$status）"
    })
    return head
}

internal data class Attachment(val name: String, val size: Long, val type: String)

internal fun sendAttachment(socket: Socket, target: InetSocketAddress, keys: KeyPair, alias: String,
                            file: Attachment, source: InputStream, progress: (Long) -> Unit): String {
    socket.connect(target, 5000)
    socket.soTimeout = 30000
    val channel = SecureChannel.handshake(socket.getInputStream(), socket.getOutputStream(), initiator = true)
    val input = channel.input
    val output = channel.output
    val proof = channel.attachmentProof(keys)
    output.write(ScreenWire.frame(ATTACHMENT, proof))
    output.flush()
    val id = UUID.randomUUID().toString()
    val body = buildJsonObject {
        putJsonObject("info") {
            put("alias", alias)
            put("version", "2.2")
            put("deviceType", "mobile")
            put("fingerprint", UUID.randomUUID().toString())
            put("port", ScreenWire.SCREEN_PORT)
            put("protocol", "http")
        }
        putJsonObject("files") {
            putJsonObject(id) {
                put("id", id)
                put("fileName", file.name)
                put("fileType", file.type)
                put("size", file.size)
            }
        }
    }.toString().encodeToByteArray()
    output.post(PREPARE, body.size.toLong(), "application/json")
    output.write(body)
    output.flush()
    val response = input.metadata(input.response().size)
    val session = response.getValue("sessionId").jsonPrimitive.content
    val token = response["files"]?.jsonObject?.get(id)?.jsonPrimitive?.content ?: throw IOException("电脑拒绝接收")
    output.post(uploadRoute(session, id, token), file.size, "application/octet-stream")
    // 加密层每次 flush 封装一个记录，分块发送，避免把整份文件攒在内存里。
    val buffer = ByteArray(128 * 1024)
    var count = 0L
    while (count < file.size) {
        val n = source.read(buffer, 0, minOf(buffer.size.toLong(), file.size - count).toInt())
        if (n < 0) throw EOFException("附件已变化，请重新选择")
        count += n
        if (count == file.size && source.read() != -1) throw IOException("附件已变化，请重新选择")
        output.write(buffer, 0, n)
        output.flush()
        progress(count)
    }
    if (file.size == 0L && source.read() != -1) throw IOException("附件已变化，请重新选择")
    output.flush()
    return input.response().path ?: throw IOException("电脑未返回保存路径")
}
