package app.phoneinput.android.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.phoneinput.android.Host
import app.phoneinput.android.Transport
import app.phoneinput.android.stream.PhoneIdentity
import app.phoneinput.transfer.Attachment
import app.phoneinput.transfer.sendAttachment
import app.phoneinput.ui.components.BarIconButton
import app.phoneinput.ui.icons.PmIcons
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException

@Composable
internal fun AttachmentButton(host: Host, alias: String, allowed: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var socket by remember { mutableStateOf<Socket?>(null) }
    var result by remember { mutableStateOf<Pair<String, String>?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    DisposableEffect(host.key) { onDispose { socket?.close() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || socket != null) return@rememberLauncherForActivityResult
        val transfer = Socket()
        socket = transfer
        progress = 0
        scope.launch {
            try {
                val path = withContext(Dispatchers.IO) {
                    transfer.use {
                        transmit(context.contentResolver, uri, context.cacheDir, host, alias, transfer) {
                            ensureActive()
                            if (progress != it) progress = it
                        }
                    }
                }
                result = "已保存到电脑" to path
            } catch (e: IOException) {
                result = "发送失败" to (e.message ?: "请检查电脑连接")
            } catch (_: SecurityException) {
                result = "发送失败" to "无法读取附件，请重新选择"
            } catch (_: GeneralSecurityException) {
                result = "发送失败" to "无法验证设备身份"
            } catch (_: IllegalArgumentException) {
                result = "发送失败" to "文件或电脑响应无效"
            } finally {
                socket = null
            }
        }
    }
    if (socket == null) BarIconButton(PmIcons.Plus, "发送附件", {
        when {
            host.transport == Transport.Bluetooth -> result = "发送附件" to "请先通过 Wi-Fi 或 USB 连接电脑"
            !allowed -> result = "发送附件" to "请先在电脑端允许这台手机控制"
            else -> picker.launch(arrayOf("*/*"))
        }
    }, Modifier.background(ControlCard, Capsule)) else Text("$progress%")
    result?.let { (title, message) ->
        AlertDialog(onDismissRequest = { result = null }, title = { Text(title) }, containerColor = ControlDialog,
            text = { SelectionContainer { Text(message) } },
            confirmButton = { TextButton(onClick = { result = null }) { Text("确定") } })
    }
}

private fun transmit(resolver: ContentResolver, uri: Uri, cache: File, host: Host, alias: String, socket: Socket, progress: (Int) -> Unit): String {
    var name = "附件"
    var size = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val s = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (n >= 0 && !cursor.isNull(n)) name = cursor.getString(n)
            if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s)
        }
    }
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    val target = InetSocketAddress(host.address, host.screenPort)
    val keys = PhoneIdentity.keys ?: throw IOException("无法验证手机身份")
    fun send(input: java.io.InputStream) = sendAttachment(socket, target, keys, alias, Attachment(name, size, mime), input) {
        progress((it.toDouble() / size * 100).toInt())
    }
    val source = resolver.openInputStream(uri) ?: throw IOException("无法读取附件")
    return source.use {
        if (size >= 0) send(source) else {
            // 部分云盘不提供文件大小，先缓存在应用私有目录，得到协议要求的准确长度。
            val temp = File.createTempFile("upload", ".part", cache)
            try {
                size = temp.outputStream().use { output -> source.copyTo(output) }
                temp.inputStream().use(::send)
            } finally { temp.delete() }
        }
    }
}
