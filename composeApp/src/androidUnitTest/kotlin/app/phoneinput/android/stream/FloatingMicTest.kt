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
    private fun MicHold.floatingGesture() = FloatingMicGesture({ begin(MicOwner.Floating) }, { end(MicOwner.Floating) })

    @Test fun enteringAndLeavingThePageNeverRestoreContinuousRecording() {
        val page = StreamUiState(micOn = true, muted = true).withPageActive(true)
        assertTrue(page.pageActive)
        assertFalse(page.micOn)
        assertFalse(page.muted)
        val oldScreen = page.withPageActive(false)
        assertFalse(oldScreen.pageActive)
        assertFalse(oldScreen.micOn)
        assertTrue(StreamUiState(micOn = true).withPageActive(false).micOn)
    }

    @Test fun onlyTheHoldingSourceCanReleaseItsKeysAndRecorder() {
        for (owner in MicOwner.entries) {
            val other = if (owner == MicOwner.Page) MicOwner.Floating else MicOwner.Page
            val keys = mutableListOf<Boolean>()
            val hold = MicHold { keys.add(it) }
            var stops = 0
            assertTrue(hold.begin(owner))
            val press = assertNotNull(hold.current)
            assertTrue(hold.attach(press) { stops++ })
            assertFalse(hold.begin(other))
            hold.end(other)
            assertTrue(hold.recording.value)
            assertEquals(0, stops)
            assertEquals(listOf(true), keys)
            hold.cancel()
            assertEquals(1, stops)
            assertTrue(hold.begin(other))
            hold.end(owner)
            hold.closed(press)
            assertEquals(other, hold.current?.owner)
            hold.end(other)
            assertEquals(listOf(true, false, true, false), keys)
        }
    }

    @Test fun firstTapAndTimeoutNeverCapture() {
        val gesture = FloatingMicGesture({ error("误开麦") }, { error("多余松键") })
        gesture.down(MicAvailability.Ready)
        gesture.up()
        assertEquals(Stage.Expanded, gesture.stage)
        assertEquals(3000L, FloatingMicGesture.IDLE_MS)
        gesture.timeout()
        assertEquals(Stage.Docked, gesture.stage)
        gesture.down(MicAvailability.Ready)
        gesture.beginDrag(30f, 0f, 8, 1f)
        gesture.up()
        assertEquals(Stage.Docked, gesture.stage)
    }

    @Test fun unavailableMicStillExpandsButRequiresAFreshReadyPressToRecord() {
        for (state in listOf(MicAvailability.NeedsControl, MicAvailability.Standby, MicAvailability.Call, MicAvailability.MicBlocked)) {
            val keys = mutableListOf<Boolean>()
            val gesture = FloatingMicGesture({ keys.add(true) }, { keys.add(false) })
            gesture.down(state)
            gesture.up(80)
            assertEquals(Stage.Expanded, gesture.stage)
            gesture.down(state)
            gesture.up(90)
            assertEquals(Stage.Expanded, gesture.stage)
            assertTrue(keys.isEmpty())
            gesture.down(MicAvailability.Ready)
            assertEquals(Stage.Holding, gesture.stage)
            gesture.cancel()
            assertEquals(listOf(true, false), keys)
        }
    }

    @Test fun tenDockedTapsSurviveJitterAndNeverCapture() {
        val gesture = FloatingMicGesture({ error("点按误开麦") }, { error("多余松键") })
        val density = 488f / 160f
        for (i in 0 until 10) {
            val dx = (if (i % 2 == 0) 1 else -1) * (12f + i) * density
            gesture.down(MicAvailability.Ready)
            assertFalse(gesture.beginDrag(dx, 8f * density, 24, density))
            assertFalse(gesture.beginDrag(-dx, 0f, 24, density))
            gesture.up(39L + i * 40L)
            assertEquals(Stage.Expanded, gesture.stage)
            gesture.timeout()
            assertEquals(Stage.Docked, gesture.stage)
        }
    }

    @Test fun dockedTapUsesStrictDistanceAndDurationBounds() {
        val gesture = FloatingMicGesture({ error("贴边误开麦") }, { error("多余松键") })
        for (density in listOf(1f, 488f / 160f)) {
            gesture.down(MicAvailability.Ready)
            assertFalse(gesture.beginDrag(-23.99f * density, 0f, 8, density))
            gesture.up(399L)
            assertEquals(Stage.Expanded, gesture.stage)
            gesture.timeout()
            gesture.down(MicAvailability.Ready)
            gesture.up(400L)
            assertEquals(Stage.Docked, gesture.stage)
            for ((dx, dy) in listOf(0f to -24f, 17f to 17f)) {
                gesture.down(MicAvailability.Ready)
                assertTrue(gesture.beginDrag(dx * density, dy * density, 8, density))
                assertFalse(gesture.beginDrag(0f, 0f, 8, density))
                gesture.up(150L)
                assertEquals(Stage.Docked, gesture.stage)
            }
            gesture.down(MicAvailability.Ready)
            gesture.cancel()
            gesture.up(100L)
            assertEquals(Stage.Docked, gesture.stage)
        }
    }

    @Test fun pressAndReleaseSendOrderedHeldKeysAndStopOnce() {
        val events = mutableListOf<InputEvent.Key>()
        val hold = MicHold { down ->
            dictationKeys(down) { key, pressed -> events += InputEvent.Key(events.size, key, pressed) }
            true
        }
        val gesture = hold.floatingGesture()
        gesture.down(MicAvailability.Ready)
        gesture.up()
        gesture.down(MicAvailability.Ready)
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
            val gesture = hold.floatingGesture()
            gesture.down(MicAvailability.Ready)
            gesture.up()
            gesture.down(MicAvailability.Ready)
            if (drag) gesture.beginDrag(0f, -10f, 8, 1f) else gesture.cancel()
            assertNull(hold.current)
            gesture.up()
            assertEquals(listOf(true, false), calls)
            assertEquals(Stage.Docked, gesture.stage)
        }
    }

    @Test fun quickReleaseCannotReopenAnOldCapture() {
        val hold = MicHold { true }
        assertTrue(hold.begin(MicOwner.Floating))
        val old = assertNotNull(hold.current)
        hold.end(MicOwner.Floating)
        assertTrue(hold.begin(MicOwner.Floating))
        val next = assertNotNull(hold.current)
        assertFalse(hold.attach(old) { error("旧录音器占用了下一次按压") })
        assertTrue(hold.attach(next) {})
        hold.closed(old)
        assertTrue(hold.recording.value)
        hold.end(MicOwner.Floating)
        assertFalse(hold.recording.value)
    }

    @Test fun noCaptureWithoutComputerControlOrWhileIdle() {
        val hold = MicHold { false }
        assertFalse(hold.begin(MicOwner.Page))
        assertNull(hold.current)
        for (on in listOf(false, true)) for (muted in listOf(false, true)) for (alert in listOf(false, true)) {
            assertFalse(shouldCapture(true, false, on, muted, alert))
            assertTrue(shouldCapture(true, true, on, muted, alert))
            assertEquals(on && (!muted || alert), shouldCapture(false, false, on, muted, alert))
        }
    }

    @Test fun foregroundPageWorksIndependentlyOfOverlayPermission() {
        for (permitted in listOf(false, true)) {
            assertFalse(MicOwner.Floating.visible(foreground = true, enabled = permitted))
            assertEquals(permitted, MicOwner.Floating.visible(foreground = false, enabled = permitted))
        }
        assertTrue(MicOwner.Page.visible(foreground = true, enabled = true))
        assertFalse(MicOwner.Page.visible(foreground = true, enabled = false))
        assertFalse(MicOwner.Page.visible(foreground = false, enabled = true))
    }

    @Test fun lockDisconnectAndCallsOverrideReady() {
        fun state(link: LinkState = LinkState.Live, access: InputAccess? = InputAccess.Allowed,
                  unlocked: Boolean = true, call: Boolean = false, blocked: Boolean = false) =
            micAvailability(link, access, unlocked, call, blocked)
        assertEquals(MicAvailability.Ready, state())
        assertEquals(MicAvailability.Hidden, state(unlocked = false, call = true))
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

    @Test fun dockedHitTargetIncludesTheWholeHalfCircleAndExtraSpaceOnBothSides() {
        for ((screen, radius) in listOf(361 to 28, 1080 to 85, 1220 to 85)) {
            val frame = FloatingMicFrame(screen, 800, radius, glowRadius = 88)
            for (right in listOf(false, true)) {
                frame.dockRight = right
                frame.centerX = frame.targetX(right, expanded = false)
                assertTrue(frame.edgeHitTarget)
                assertEquals(2 * radius, frame.width)
                assertEquals(2 * radius, frame.height)
                assertEquals(0, if (right) screen - frame.left - frame.width else frame.left)
                assertEquals(if (right) screen else 0, frame.left + frame.localCenterX)
                assertEquals(if (right) frame.width else 0, frame.localCenterX)
                assertEquals(if (right) radius else 0, frame.artLeft)
                assertEquals(if (right) 2 * radius else radius, frame.artRight)
                assertEquals(radius, frame.artRight - frame.artLeft)
            }
        }
    }

    @Test fun dockClipsOnlyTheArtContinuouslyDuringAnimation() {
        val frame = FloatingMicFrame(360, 800, radius = 28, glowRadius = 88)
        for (right in listOf(false, true)) {
            frame.dockRight = right
            for (step in 0..28) {
                frame.centerX = if (right) 260 else 100
                frame.dockProgress = step / 28f
                assertEquals(56, frame.width)
                assertEquals(step > 0, frame.edgeHitTarget)
                assertEquals(56 - step, frame.artRight - frame.artLeft)
                assertEquals(if (right) 28 + step else 28 - step, frame.localCenterX)
            }
        }
    }

    @Test fun openingAndRecordingKeepTheWholeCircleOnScreenAndTheCenterStill() {
        val frame = FloatingMicFrame(360, 800, radius = 28, glowRadius = 88)
        frame.dockProgress = 0f
        for (right in listOf(false, true)) for (y in listOf(0, frame.maxY / 2, frame.maxY)) {
            frame.centerX = frame.targetX(right, expanded = true)
            frame.y = y
            assertEquals(56, frame.width)
            assertEquals(28, frame.localCenterX)
            assertEquals(if (right) 320 else 40, frame.centerX)
            val xCenter = frame.left + frame.width / 2
            val yCenter = frame.top + frame.height / 2
            frame.live = true
            assertEquals(128, frame.width)
            assertEquals(if (y == frame.maxY / 2) 176 else 122, frame.height)
            assertTrue(frame.left >= 0 && frame.left + frame.width <= 360)
            assertTrue(frame.top >= 0 && frame.top + frame.height <= 800)
            assertEquals(xCenter, frame.left + frame.localCenterX)
            assertEquals(yCenter, frame.top + frame.localCenterY)
            frame.live = false
            assertEquals(56, frame.width)
            assertEquals(56, frame.height)
        }
    }

    @Test fun reservedGlowKeepsSurfaceStableAndHitAreaSmall() {
        val frame = FloatingMicFrame(1220, 2400, 85, 634, reserveGlow = true)
        for (x in listOf(0, 121, 610, 1023, 1099, 1220)) for (y in listOf(0, 800, frame.maxY)) {
            frame.centerX = x
            frame.y = y
            frame.dockRight = x > 610
            frame.dockProgress = if (x == 0 || x == 1220) 1f else 0f
            val left = frame.left
            val top = frame.top
            for (live in listOf(false, true, false)) {
                frame.live = live
                assertEquals(1220, frame.width)
                assertEquals(1268, frame.height)
                assertEquals(left, frame.left)
                assertEquals(top, frame.top)
                assertEquals(x, left + frame.localCenterX)
                assertEquals(y + 103, top + frame.localCenterY)
                assertEquals(170, frame.hitRight - frame.hitLeft)
                assertEquals((x - 85).coerceIn(0, 1050), left + frame.hitLeft)
                if (!live) assertEquals(if (frame.edgeHitTarget) 85 else 170, frame.artRight - frame.artLeft)
            }
        }
    }

    @Test fun draggingOutsideTheDisplayCannotLoseTheHandle() {
        val frame = FloatingMicFrame(320, 640, radius = 28, glowRadius = 88)
        frame.dockProgress = 0f
        frame.centerX = -80
        frame.y = 700
        assertEquals(0, frame.left)
        assertEquals(28, frame.width)
        assertEquals(1f, FloatingMicGesture.fraction(frame.y, frame.maxY))
        frame.centerX = 400
        frame.y = -10
        assertEquals(320, frame.left + frame.width)
        assertEquals(28, frame.width)
        assertEquals(0f, FloatingMicGesture.fraction(frame.y, frame.maxY))
    }

    @Test fun jitterDoesNotInterruptTheHoldButCrossingSlopReleasesExactlyOnce() {
        val keys = mutableListOf<Boolean>()
        val hold = MicHold { keys.add(it) }
        val gesture = hold.floatingGesture()
        gesture.down(MicAvailability.Ready)
        assertFalse(gesture.beginDrag(-8f, 8f, 8, 1f))
        gesture.up()
        gesture.down(MicAvailability.Ready)
        assertFalse(gesture.beginDrag(8f, -8f, 8, 1f))
        assertEquals(Stage.Holding, gesture.stage)
        assertEquals(listOf(true), keys)
        assertTrue(gesture.beginDrag(-8.1f, 0f, 8, 1f))
        assertEquals(listOf(true, false), keys)
        gesture.timeout()
        assertEquals(Stage.Dragging, gesture.stage)
        assertFalse(gesture.beginDrag(0f, 30f, 8, 1f))
        gesture.cancel()
        gesture.up()
        assertEquals(Stage.Docked, gesture.stage)
        assertEquals(listOf(true, false), keys)
    }

    @Test fun deniedPressAndStaleMovesCannotStartAnotherHold() {
        var starts = 0
        val gesture = FloatingMicGesture({ starts++; false }, { error("没有按下的键不应松开") })
        gesture.down(MicAvailability.Ready)
        gesture.up()
        gesture.down(MicAvailability.Ready)
        assertEquals(Stage.Docked, gesture.stage)
        assertFalse(gesture.beginDrag(20f, 0f, 8, 1f))
        gesture.up()
        gesture.down(MicAvailability.Ready)
        gesture.cancel()
        gesture.up()
        assertEquals(Stage.Docked, gesture.stage)
        assertEquals(1, starts)
    }

    @Test fun slowDropDocksOnlyWhenTheCircleReachesEitherEdge() {
        val frame = FloatingMicFrame(1220, 2400, 85, 634)
        for (x in listOf(0, 85, 86, 610, 1134, 1135, 1220)) {
            frame.centerX = x
            val expected = when (x) {
                0, 85 -> false
                1135, 1220 -> true
                else -> null
            }
            assertEquals(expected, frame.dockRightOnRelease(0f, 0f, 3.05f))
        }
    }

    @Test fun fastHorizontalReleasesSnapInTheFlingDirection() {
        val frame = FloatingMicFrame(360, 800, 28, 88)
        for (density in listOf(1f, 488f / 160f)) {
            frame.centerX = 180
            assertNull(frame.dockRightOnRelease(799f * density, 0f, density))
            assertNull(frame.dockRightOnRelease(-900f * density, 1000f * density, density))
            frame.centerX = 350
            assertEquals(false, frame.dockRightOnRelease(-800f * density, 0f, density))
            frame.centerX = 10
            assertEquals(true, frame.dockRightOnRelease(1200f * density, -500f * density, density))
        }
    }

    @Test fun dockedHoldStartsOnceAndStopsOnReleaseCancelOrDrag() {
        for (end in listOf("up", "cancel", "drag")) {
            val calls = mutableListOf<Boolean>()
            val gesture = FloatingMicGesture({ calls.add(true) }, { calls.add(false) })
            gesture.down(MicAvailability.Ready)
            assertFalse(gesture.beginDrag(2f, -2f, 8, 1f))
            assertTrue(calls.isEmpty())
            repeat(2) { gesture.holdDocked() }
            assertEquals(Stage.Holding, gesture.stage)
            assertEquals(listOf(true), calls)
            when (end) {
                "up" -> gesture.up(900)
                "cancel" -> gesture.cancel()
                "drag" -> assertTrue(gesture.beginDrag(-40f, 0f, 8, 1f))
            }
            assertEquals(listOf(true, false), calls)
            gesture.up()
            gesture.holdDocked()
            assertEquals(Stage.Docked, gesture.stage)
            assertEquals(listOf(true, false), calls)
        }
    }

    @Test fun pendingHoldCannotStartAfterTapDragInterruptionOrLatePermission() {
        val gesture = FloatingMicGesture({ error("误开麦") }, { error("多余松键") })
        for (state in MicAvailability.entries) {
            gesture.down(state)
            if (state == MicAvailability.Ready) gesture.disarmHold()
            gesture.holdDocked()
            gesture.cancel()
        }
        gesture.down(MicAvailability.Ready)
        gesture.up(70)
        gesture.holdDocked()
        assertEquals(Stage.Expanded, gesture.stage)
        gesture.timeout()
        gesture.down(MicAvailability.Ready)
        assertFalse(gesture.beginDrag(12f, 0f, 8, 1f))
        gesture.holdDocked()
        assertTrue(gesture.beginDrag(25f, 0f, 8, 1f))
        gesture.holdDocked()
        gesture.cancel()
        gesture.down(MicAvailability.Ready)
        gesture.cancel()
        gesture.holdDocked()
    }

    @Test fun freeCircleStaysVisibleAndRespondsToHoldAfterIdle() {
        val frame = FloatingMicFrame(360, 800, 28, 88)
        assertEquals(28, frame.freeX(0f))
        assertEquals(332, frame.freeX(1f))
        assertEquals(133, frame.freeX(FloatingMicGesture.fraction(133, 360)))
        val hold = MicHold { true }
        val gesture = hold.floatingGesture()
        gesture.timeout()
        assertNull(hold.current)
        gesture.down(MicAvailability.Ready, free = true)
        assertNotNull(hold.current)
        gesture.up()
        assertNull(hold.current)
    }

    @Test fun restoresRelativeHeight() {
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
