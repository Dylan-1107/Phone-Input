package app.phoneinput.desktop.share

import app.phoneinput.desktop.screen.H264Decoder
import app.phoneinput.protocol.PreviewSpec
import app.phoneinput.protocol.ScreenFrameReader
import app.phoneinput.protocol.ServerMsg
import app.phoneinput.secure.SecureChannel
import java.awt.GraphicsEnvironment
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import app.phoneinput.secure.QuickSignature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A fake phone asks to see this computer's screen. Captures the real screen (kept in memory only);
 * sends no input, so the mouse and keyboard aren't touched.
 */
class PcShareServerTest {
    private fun freePort() = ServerSocket(0).use { it.localPort }

    private class Phone(port: Int, control: Boolean = false, keys: KeyPair? = null, preview: PreviewSpec? = null) : AutoCloseable {
        val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
        override fun close() = socket.close()
        val ch = SecureChannel.handshake(socket.getInputStream(), socket.getOutputStream(), initiator = true)
        val reader = ScreenFrameReader()
        val queue = ArrayDeque<ServerMsg>()
        private val buf = ByteArray(256 * 1024)

        init {
            ch.output.write(ch.viewerHello("Test phone", control, keys).copy(preview = preview).encode())
            ch.output.flush()
        }

        fun next(): ServerMsg {
            while (queue.isEmpty()) {
                val n = ch.input.read(buf)
                check(n >= 0) { "closed" }
                reader.feed(buf, 0, n).forEach { (t, p) -> ServerMsg.decode(t, p)?.let(queue::addLast) }
            }
            return queue.removeFirst()
        }
    }

    private fun waitRequest(server: PcShareServer): ShareRequest {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            server.requests.value.firstOrNull()?.let { return it }
            Thread.sleep(20)
        }
        error("no request")
    }

    @Test
    fun previewCannotReplaceAnUnrelatedRememberedGrantWithoutApproval() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val id = QuickSignature.identity(keys.public.encoded)
        val grant = ViewerGrant("Phone", true, 1, PreviewSpec.VIRTUAL, "selected")
        val port = freePort()
        PcShareServer(port, typeText = {}, tapKey = { _, _ -> }, initialViewers = mapOf(id to grant)).use { server ->
            server.bind()
            server.start()
            Phone(port, true, keys, PreviewSpec(PreviewSpec.MAIN, 45, 55)).use { client ->
                assertIs<ServerMsg.ApprovalRequired>(client.next())
                val req = waitRequest(server)
                assertEquals(PreviewSpec.MAIN, req.preview)
                server.answer(req.id, false, false, 0)
                assertIs<ServerMsg.Error>(client.next())
                assertEquals(grant, server.viewers.value[id])
                assertTrue(server.sessions.value.isEmpty())
            }
        }
    }

    @Test
    fun dualScopeCanResumeOnMainWithoutGainingControl() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val id = QuickSignature.identity(keys.public.encoded)
        val grant = ViewerGrant("Phone", false, 1, PreviewSpec.BOTH, "selected")
        val spec = PreviewSpec(PreviewSpec.MAIN, 20, 95)
        val port = freePort()
        PcShareServer(port, typeText = {}, tapKey = { _, _ -> }, initialViewers = mapOf(id to grant)).use { server ->
            server.bind()
            server.start()
            Phone(port, true, keys, spec).use { client ->
                assertEquals(spec, assertIs<ServerMsg.Hello>(client.next()).preview)
                assertEquals(ServerMsg.State(false, false), client.next())
                assertTrue(server.requests.value.isEmpty())
                assertEquals(grant, server.viewers.value[id])
            }
        }
    }

    @Test
    fun declinedPhoneGetsAnError() {
        val port = freePort()
        PcShareServer(port, typeText = {}, tapKey = { _, _ -> }).use { server ->
            server.bind()
            server.start()
            val phone = Phone(port)
            val req = waitRequest(server)
            assertEquals("Test phone", req.phoneName)
            assertEquals(phone.ch.code, req.code)
            server.answer(req.id, allow = false, control = false, display = 0)
            assertIs<ServerMsg.Error>(phone.next())
        }
    }

    @Test
    fun connectedPeerSeesScreenWithoutApproval() {
        if (GraphicsEnvironment.isHeadless()) return
        val port = freePort()
        PcShareServer(port, typeText = {}, tapKey = { _, _ -> }, isConnectedPeer = { it == "127.0.0.1" }).use { server ->
            server.bind()
            server.start()
            Phone(port, control = true).use { phone ->
                assertIs<ServerMsg.Hello>(phone.next())
                assertEquals(ServerMsg.State(true, false), phone.next())
                assertTrue(server.requests.value.isEmpty())
            }
        }
    }

    @Test
    fun trustedViewerSkipsCodeAfterRestartUntilForgotten() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }
        val phone = keys.generateKeyPair()
        val id = QuickSignature.identity(phone.public.encoded)
        val saved = mutableMapOf<String, String>()
        fun start(port: Int) = PcShareServer(port, typeText = {}, tapKey = { _, _ -> },
            initialViewers = saved.mapValues { requireNotNull(ViewerGrant.decode(it.value)) },
            saveViewer = { key, grant -> if (grant == null) saved.remove(key) else saved[key] = grant.encode() },
        ).apply { bind(); start() }
        val first = freePort()
        start(first).use { server ->
            Phone(first, true, phone).use { client ->
                assertIs<ServerMsg.ApprovalRequired>(client.next())
                val req = waitRequest(server)
                assertTrue(req.canRemember)
                assertEquals(client.ch.code, req.code)
                server.answer(req.id, true, false, 0)
                assertIs<ServerMsg.Hello>(client.next())
                assertEquals(ServerMsg.State(false, false), client.next())
                server.stop(req.id)
                assertEquals(ViewerGrant("Test phone", false, 0), server.viewers.value[id])
            }
        }
        val next = freePort()
        start(next).use { server ->
            Phone(next, true, phone).use { client ->
                assertIs<ServerMsg.Hello>(client.next())
                assertEquals(ServerMsg.State(false, false), client.next())
                assertTrue(server.requests.value.isEmpty())
                server.forgetViewer(id)
                assertTrue(server.viewers.value.isEmpty())
                assertTrue(saved.isEmpty())
            }
            Phone(next, true, phone).use { client ->
                assertIs<ServerMsg.ApprovalRequired>(client.next())
                server.answer(waitRequest(server).id, true, true, 0)
                assertIs<ServerMsg.Hello>(client.next())
                assertEquals(ServerMsg.State(true, false), client.next())
            }
            Phone(next, true, keys.generateKeyPair()).use { sameName ->
                assertIs<ServerMsg.ApprovalRequired>(sameName.next())
                server.answer(waitRequest(server).id, false, false, 0)
                assertIs<ServerMsg.Error>(sameName.next())
                assertEquals(setOf(id), saved.keys)
            }
            server.forgetViewer(id)
            assertTrue(saved.isEmpty())
        }
    }

    @Test
    fun allowedPhoneSeesTheScreen() {
        if (GraphicsEnvironment.isHeadless()) return
        val port = freePort()
        PcShareServer(port, typeText = {}, tapKey = { _, _ -> }).use { server ->
            server.bind()
            server.start()
            val phone = Phone(port)
            val req = waitRequest(server)
            server.answer(req.id, allow = true, control = false, display = 0)
            assertIs<ServerMsg.Hello>(phone.next())
            val state = assertIs<ServerMsg.State>(phone.next())
            assertEquals(false, state.control)
            val displays = assertIs<ServerMsg.Displays>(phone.next())
            assertTrue(displays.displays.isNotEmpty())
            val size = assertIs<ServerMsg.VideoSize>(phone.next())
            var picture: Pair<Int, Int>? = null
            val dec = H264Decoder { w, h, _ -> picture = w to h }
            val until = System.currentTimeMillis() + 15_000
            while (picture == null && System.currentTimeMillis() < until) {
                val m = phone.next()
                if (m is ServerMsg.Frame) dec.decode(m.data, m.config, m.ptsUs)
            }
            dec.close()
            assertEquals(size.width to size.height, assertNotNull(picture, "no picture"))
            assertEquals(1, server.sessions.value.size)
            println("PC SHARE OK ${size.width}x${size.height} via ${server.sessions.value.first().encoder}")
            phone.socket.close()
        }
    }
}
