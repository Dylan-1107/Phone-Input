package app.phoneinput.android.stream

import app.phoneinput.android.stream.FloatingMicGesture.Stage
import app.phoneinput.audio.JitterBuffer
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.InputEvent
import app.phoneinput.protocol.Keys
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.PacketCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FloatingMicTest {
    @Test fun firstTapAndTimeoutNeverCapture() {
        val gesture = FloatingMicGesture({ error("误开麦") }, { error("多余松键") })
        gesture.down()
        gesture.up()
        assertEquals(Stage.Expanded, gesture.stage)
        assertEquals(3000L, FloatingMicGesture.IDLE_MS)
        gesture.timeout()
        assertEquals(Stage.Docked, gesture.stage)
        gesture.down()
        gesture.drag()
        gesture.up()
        assertEquals(Stage.Docked, gesture.stage)
    }

    @Test fun pressAndReleaseSendOrderedHeldKeysAndStopOnce() {
        val events = mutableListOf<InputEvent.Key>()
        val hold = MicHold { down ->
            dictationKeys(down) { key, pressed -> events += InputEvent.Key(events.size, key, pressed) }
            true
        }
        val gesture = FloatingMicGesture(hold::begin, hold::end)
        gesture.down()
        gesture.up()
        gesture.down()
        val press = assertNotNull(hold.current)
        assertEquals(listOf(Keys.CTRL, Keys.META), events.map { it.code })
        assertFalse(hold.recording.value)
        var stops = 0
        assertTrue(hold.attach(press) { stops++ })
        gesture.timeout()
        assertTrue(hold.recording.value)
        gesture.up()
        assertFalse(hold.recording.value)
        assertNull(hold.current)
        gesture.cancel()
        hold.closed(press)
        assertEquals(1, stops)
        val packet = assertIs<Packet.Input>(PacketCodec.decode(PacketCodec.encode(Packet.Input(42, 0, 0, 0, 0, events))))
        assertEquals(listOf(
            InputEvent.Key(0, Keys.CTRL, true), InputEvent.Key(1, Keys.META, true),
            InputEvent.Key(2, Keys.META, false), InputEvent.Key(3, Keys.CTRL, false),
        ), packet.events)
    }

    @Test fun cancelOrDragEndsTheHoldBeforeAnotherPress() {
        for (drag in listOf(true, false)) {
            val calls = mutableListOf<Boolean>()
            val hold = MicHold { calls.add(it) }
            val gesture = FloatingMicGesture(hold::begin, hold::end)
            gesture.down()
            gesture.up()
            gesture.down()
            if (drag) gesture.drag() else gesture.cancel()
            assertNull(hold.current)
            gesture.up()
            assertEquals(listOf(true, false), calls)
            assertEquals(Stage.Docked, gesture.stage)
        }
    }

    @Test fun quickReleaseCannotReopenAnOldCapture() {
        val hold = MicHold { true }
        assertTrue(hold.begin())
        val old = assertNotNull(hold.current)
        hold.end()
        assertTrue(hold.begin())
        val next = assertNotNull(hold.current)
        assertFalse(hold.attach(old) { error("旧录音器占用了下一次按压") })
        assertTrue(hold.attach(next) {})
        hold.closed(old)
        assertTrue(hold.recording.value)
        hold.end()
        assertFalse(hold.recording.value)
    }

    @Test fun noCaptureWithoutComputerControlOrWhileIdle() {
        val hold = MicHold { false }
        assertFalse(hold.begin())
        assertNull(hold.current)
        for (on in listOf(false, true)) for (muted in listOf(false, true)) for (alert in listOf(false, true)) {
            assertFalse(shouldCapture(true, false, on, muted, alert))
            assertTrue(shouldCapture(true, true, on, muted, alert))
            assertEquals(on && (!muted || alert), shouldCapture(false, false, on, muted, alert))
        }
    }

    @Test fun foregroundLockDisconnectAndCallsOverrideReady() {
        fun state(link: LinkState = LinkState.Live, access: InputAccess? = InputAccess.Allowed, foreground: Boolean = false,
                  unlocked: Boolean = true, permitted: Boolean = true, call: Boolean = false, blocked: Boolean = false) =
            micAvailability(link, access, foreground, unlocked, permitted, call, blocked)
        assertEquals(MicAvailability.Ready, state())
        assertEquals(MicAvailability.Hidden, state(foreground = true))
        assertEquals(MicAvailability.Hidden, state(unlocked = false, call = true))
        assertEquals(MicAvailability.Hidden, state(permitted = false))
        for (link in listOf(LinkState.Idle, LinkState.Connecting, LinkState.Reconnecting)) {
            assertEquals(MicAvailability.Hidden, state(link))
        }
        assertEquals(MicAvailability.Call, state(call = true))
        assertEquals(MicAvailability.MicBlocked, state(blocked = true))
        assertEquals(MicAvailability.Standby, state(LinkState.Standby))
        for (access in InputAccess.entries.filterNot { it == InputAccess.Allowed } + null) {
            assertEquals(MicAvailability.NeedsControl, state(access = access))
        }
    }

    @Test fun dragSnapsToNearestSideAndRestoresRelativeHeight() {
        assertFalse(FloatingMicGesture.dockRight(149, 300))
        assertTrue(FloatingMicGesture.dockRight(151, 300))
        assertEquals(0.75f, FloatingMicGesture.fraction(600, 800))
        assertEquals(0f, FloatingMicGesture.fraction(-10, 800))
        assertEquals(1f, FloatingMicGesture.fraction(810, 800))
    }

    @Test fun droppedReleaseReusesEventIdsOnlyForThisPressAndSession() {
        val recovery = ReleaseRecovery()
        val up = Packet.Input(42, 0, 0, 0, 0, listOf(InputEvent.Key(5, Keys.META, false), InputEvent.Key(6, Keys.CTRL, false)))
        recovery.remember(up)
        assertNull(recovery.onPong(43))
        repeat(3) { assertEquals(up.events, recovery.onPong(42)?.events) }
        assertNull(recovery.onPong(42))
        recovery.remember(up)
        recovery.remember(null)
        assertNull(recovery.onPong(42))
    }

    @Test fun longIdleDoesNotInflateDesktopBufferOrLoseFirstFrame() {
        var now = 0L
        val buffer = JitterBuffer(clockMs = { now })
        repeat(60) {
            buffer.put(it, shortArrayOf(0))
            buffer.take()
            now += 10
        }
        repeat(8) { buffer.take() }
        val gap = 60_000L
        now += gap - 10
        val first = 60 + skippedFrames(gap)
        repeat(3) {
            buffer.put(first + it, shortArrayOf((it + 1).toShort()))
            now += 10
        }
        assertEquals(3, buffer.targetDepthFrames())
        assertEquals(1, buffer.take()?.first()?.toInt())
    }
}
