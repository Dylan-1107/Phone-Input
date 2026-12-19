package app.phoneinput.desktop.share

import app.phoneinput.secure.QuickSignature
import app.phoneinput.transfer.Attachment
import app.phoneinput.transfer.sendAttachment
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import kotlin.test.*

class LocalSendTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val identity = QuickSignature.identity(keys.public.encoded)
    private val data = ByteArray(300001) { (it * 13).toByte() }

    private fun server(block: (Path, InetSocketAddress) -> Unit) {
        val dir = Files.createTempDirectory("phoneinput-transfer")
        val port = ServerSocket(0).use { it.localPort }
        try {
            PcShareServer(port, typeText = {}, tapKey = { _, _ -> },
                onAttachment = { channel, proof -> receiveAttachment(channel, proof, { it == identity }, { dir }) }
            ).use {
                it.bind()
                it.start()
                block(dir, InetSocketAddress("127.0.0.1", port))
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    private fun send(target: InetSocketAddress, name: String, bytes: ByteArray, size: Long = bytes.size.toLong()) = Socket().use {
        sendAttachment(it, target, keys, "手机", Attachment(name, size, "application/octet-stream"), bytes.inputStream()) {}
    }

    @Test fun binaryAndEmptyKeepBothFilesAndReturnActualPath() = server { dir, target ->
        val path = send(target, "作品 01.jpg", data)
        assertEquals(dir.resolve("作品 01.jpg").toString(), path)
        val next = send(target, "作品 01.jpg", byteArrayOf())
        assertEquals(dir.resolve("作品 01 (1).jpg").toString(), next)
        assertContentEquals(data, Files.readAllBytes(Path.of(path)))
        assertEquals(0L, Files.size(Path.of(next)))
    }

    @Test fun interruptedAndInvalidFilesAreNotPublished() = server { dir, target ->
        for (name in listOf("../file", "..\\file", "foo:bar", "CON.txt", "尾点.", "路径/文件")) {
            assertFailsWith<IOException> { send(target, name, data) }
        }
        assertFailsWith<IOException> { send(target, "截断", data, data.size + 1L) }
        assertFalse(Files.exists(dir.resolve("截断")))
    }

    @Test fun unapprovedPhoneCannotDepositFiles() = server { dir, target ->
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        assertFailsWith<IOException> {
            Socket().use {
                sendAttachment(it, target, other, "手机", Attachment("未授权", 0, "text/plain"), byteArrayOf().inputStream()) {}
            }
        }
        assertTrue(dir.toFile().listFiles()!!.isEmpty())
    }
}
