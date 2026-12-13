package app.phoneinput.android

import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.protocol.HostOs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
}
