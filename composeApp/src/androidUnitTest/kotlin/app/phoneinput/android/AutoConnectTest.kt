package app.phoneinput.android

import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.protocol.Codec
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import app.phoneinput.protocol.PhoneInputProtocol
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoConnectTest {
    private val computer = Host("书房", "192.168.1.10", 5824, HostOs.Unknown, customName = true)
    private val other = computer.copy(name = "客厅", port = 5825)
    private val start = StreamUiState(link = LinkState.Connecting, host = computer, startedAtMs = 10L, automatic = true)

    @Test fun onlyConfirmedAddressesAreRetried() {
        val saved = listOf(other, computer)
        assertNull(lastSuccessfulHost(null, null, saved))
        assertEquals(computer, lastSuccessfulHost(computer.key, null, saved))
        assertNull(lastSuccessfulHost(computer.key, null, listOf(other)))
        val renamed = computer.copy(name = "新名字")
        assertEquals(renamed, lastSuccessfulHost(computer.key, null, listOf(renamed)))
    }

    @Test fun usbAndBluetoothDoNotDependOnWifiHistory() {
        val bluetooth = Host.bluetooth("笔记本", "00:11:22:33:44:55")
        assertEquals(Host.Usb, lastSuccessfulHost(Host.Usb.key, null, emptyList()))
        assertEquals(bluetooth, lastSuccessfulHost(bluetooth.key, bluetooth.name, listOf(computer)))
    }

    @Test fun successfulAutomaticAndManualSessionsSaveEvenInStandby() = runBlocking {
        for (automatic in listOf(true, false)) for (link in listOf(LinkState.Live, LinkState.Standby)) {
            val attempt = start.copy(automatic = automatic)
            val state = MutableStateFlow(attempt)
            val saved = mutableListOf<Host>()
            val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                observeFirstConnection(state, attempt, { saved.add(it) }, { error("已连上却被断开") })
            }
            state.value = attempt.copy(link = link)
            observer.join()
            assertEquals(listOf(computer), saved)
        }
    }

    @Test fun timeoutDoesNotReplaceHistoryOrDisconnectAnAnsweredSession() = runBlocking {
        var last = other
        var stops = 0
        val state = MutableStateFlow(start)
        suspend fun expire() = observeFirstConnection(state, start, { last = it }, { stops++ }, timeoutMs = 0L)
        expire()
        assertEquals(1, stops)
        assertEquals(other, last)
        state.value = start.copy(link = LinkState.Live)
        expire()
        assertEquals(1, stops)
        assertEquals(computer, last)
    }

    @Test fun staleTimeoutCannotInterruptCancellationOrAnotherChoice() = runBlocking {
        val replacements = listOf(
            StreamUiState(),
            start.copy(automatic = false),
            start.copy(startedAtMs = 11L),
            start.copy(host = other, link = LinkState.Live),
        )
        for (replacement in replacements) {
            var last = other
            var stopped = false
            val state = MutableStateFlow(replacement)
            observeFirstConnection(state, start, { last = it }, { stopped = true }, timeoutMs = 0L)
            assertFalse(stopped)
            assertEquals(other, last)
        }
    }

    @Test fun errorsAndCancellationDoNotBecomeSuccessfulChoices() = runBlocking {
        for (automatic in listOf(true, false)) {
            val attempt = start.copy(automatic = automatic)
            val state = MutableStateFlow(attempt)
            var last = other
            val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                observeFirstConnection(state, attempt, { last = it }, { error("已经结束的连接不应再次超时") })
            }
            state.value = attempt.afterDisconnect("拒绝连接")
            observer.join()
            assertEquals(other, last)
            assertEquals(automatic, state.value.deviceNotFound)
            assertEquals(if (automatic) null else "拒绝连接", state.value.lastError)
            assertFalse(attempt.afterDisconnect(null).deviceNotFound)
        }
        assertTrue(start.afterDisconnect(null, deviceNotFound = true).deviceNotFound)
        assertEquals("断线", start.copy(link = LinkState.Reconnecting).afterDisconnect("断线").lastError)
    }

    @Test fun sameLanAndNetworkMemoryChooseTheRightComputer() {
        val home = Host("家里电脑", "192.168.1.240", 5823, HostOs.Windows)
        val office = Host("办公室电脑", "192.168.1.216", 5823, HostOs.Windows)
        val relay = Host("办公室中继", "192.168.1.240", 15823, HostOs.Windows, officeRelay = true)
        val remote = Host("远程电脑", "100.81.177.63", 5823, HostOs.Windows)
        val saved = listOf(office, relay, home, remote)

        assertTrue(isSameLan("192.168.1.240", "192.168.1.216", 24))
        assertFalse(isSameLan("100.81.177.63", "192.168.1.216", 24))
        assertFalse(isSameLan("not-an-ip", "192.168.1.216", 24))

        // 在家里：当前网络上次是家里电脑，即使全局上次是办公室，也先选家里。
        val atHome = autoConnectCandidates(saved, office, home.key, "192.168.1.216", 24)
        assertEquals(home, atHome.first().host)
        assertEquals(0, atHome.first().priority)

        // 即使上次在家庭网络连过办公室中继，直连的家里电脑仍排在中继前面。
        val relayLast = autoConnectCandidates(saved, relay, relay.key, "192.168.1.216", 24)
        assertEquals(relay, relayLast.first { it.host == relay }.host)
        assertTrue(relayLast.first { it.host == home }.priority < relayLast.first { it.host == relay }.priority)

        // 在办公室：当前网络记住的办公室电脑排第一。
        val atOffice = autoConnectCandidates(saved, home, office.key, "192.168.1.216", 24)
        assertEquals(office, atOffice.first().host)
        assertEquals(0, atOffice.first().priority)
    }

    @Test fun firstResponderDoesNotWaitForDeadHigherPriorityHost() = runBlocking {
        val started = System.nanoTime()
        val winner = withTimeout(1_000L) {
            firstResponder(listOf("dead", "live"), { if (it == "dead") 0 else 1 }, staggerMs = 40L) { candidate ->
                if (candidate == "dead") {
                    delay(5_000)
                    false
                } else {
                    delay(60)
                    true
                }
            }
        }
        assertEquals("live", winner)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 800)
    }

    @Test fun priorityGivesAPreferredHostAShortHeadStart() = runBlocking {
        val winner = firstResponder(listOf("preferred", "fast"), { if (it == "preferred") 0 else 1 }, staggerMs = 60L) {
            if (it == "preferred") {
                delay(30)
                true
            } else {
                delay(10)
                true
            }
        }
        assertEquals("preferred", winner)
    }

    @Test fun udpProbeAcceptsHelloAckAndCleansUpWithBye() = runBlocking {
        val server = DatagramSocket(0, InetAddress.getLoopbackAddress())
        server.soTimeout = 2_000
        val byeSession = AtomicReference<Int?>()
        val heardHello = AtomicInteger(0)
        val responder = thread(isDaemon = true, name = "probe-test-server") {
            val buf = ByteArray(PhoneInputProtocol.MAX_PACKET_BYTES)
            try {
                val request = DatagramPacket(buf, buf.size)
                server.receive(request)
                val hello = PacketCodec.decode(buf, request.length) as? Packet.Hello ?: return@thread
                heardHello.incrementAndGet()
                val ack = PacketCodec.encode(Packet.HelloAck(hello.sessionId, true, Codec.Opus, viewerTrust = true))
                server.send(DatagramPacket(ack, ack.size, request.address, request.port))
                val bye = DatagramPacket(buf, buf.size)
                server.receive(bye)
                val packet = PacketCodec.decode(buf, bye.length)
                if (packet is Packet.Bye) byeSession.set(packet.sessionId)
            } catch (_: Exception) {
            } finally {
                server.close()
            }
        }
        val host = Host("测试电脑", "127.0.0.1", server.localPort, HostOs.Windows)
        val probe = UdpProbe("测试手机", Codec.Pcm.bit or Codec.Opus.bit)
        assertTrue(probe.probe(host, 1_500))
        responder.join(2_000)
        assertEquals(1, heardHello.get())
        assertTrue(byeSession.get() != null)
    }

    @Test fun udpProbeTimesOutWhenNobodyAnswers() = runBlocking {
        val unused = DatagramSocket(0, InetAddress.getLoopbackAddress()).use { it.localPort }
        val host = Host("离线电脑", "127.0.0.1", unused, HostOs.Windows)
        val started = System.nanoTime()
        assertFalse(UdpProbe("测试手机", Codec.Pcm.bit).probe(host, 250))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
    }
}
