package app.phoneinput.desktop.share

import app.phoneinput.protocol.ControlMsg.Contact
import com.sun.jna.Native
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WindowsTouchTest {
    private data class Touch(val id: Int, val flags: Int, val x: Int, val y: Int)

    // 在 user32 边界读取连续的 POINTER_TOUCH_INFO，测试不向真实桌面注入输入。
    private val frames = mutableListOf<List<Touch>>()
    private var rejectNext = false
    private val device = WindowsTouch.Device(null) { count, data ->
        frames.add(List(count) { index ->
            val offset = index * if (Native.POINTER_SIZE == 8) 144L else 136L
            val pixel = offset + if (Native.POINTER_SIZE == 8) 32L else 24L
            assertEquals(2, data.getInt(offset)) // PT_TOUCH
            assertEquals(data.getInt(pixel), data.getInt(pixel + 16))
            assertEquals(data.getInt(pixel + 4), data.getInt(pixel + 20))
            assertEquals(90, data.getInt(offset + 136))
            assertEquals(512, data.getInt(offset + 140))
            assertEquals(7, data.getInt(offset + 100))
            Touch(data.getInt(offset + 4), data.getInt(offset + 12), data.getInt(pixel), data.getInt(pixel + 4))
        })
        val accepted = !rejectNext
        rejectNext = false
        accepted
    }

    @Test
    fun tapEndsNormallyAndRepeatedReleaseDoesNothing() {
        val touch = WindowsTouch(device)
        assertTrue(touch.update(listOf(Contact(0, -300, 80))))
        assertTrue(touch.update(emptyList()))
        touch.cancel()
        assertTrue(touch.update(emptyList()))
        val id = frames.first().single().id
        assertEquals(listOf(
            listOf(Touch(id, 0x10006, -300, 80)),
            listOf(Touch(id, 0x40000, -300, 80)),
        ), frames)
    }

    @Test
    fun reorderedPinchAndDragKeepEachFingerAndLiftAtItsLastPosition() {
        val touch = WindowsTouch(device)
        touch.update(listOf(Contact(9, 20, 60)))
        val left = frames.last().single().id
        touch.update(listOf(Contact(9, 21, 61), Contact(1, 90, 61)))
        val right = frames.last().single { it.x == 90 }.id
        assertNotEquals(left, right)
        assertEquals(setOf(Touch(left, 0x20006, 21, 61), Touch(right, 0x10006, 90, 61)), frames.last().toSet())
        touch.update(listOf(Contact(1, 100, 72), Contact(9, 10, 72)))
        assertEquals(setOf(Touch(left, 0x20006, 10, 72), Touch(right, 0x20006, 100, 72)), frames.last().toSet())
        touch.update(listOf(Contact(1, 103, 88)))
        assertEquals(setOf(Touch(left, 0x40000, 10, 72), Touch(right, 0x20006, 103, 88)), frames.last().toSet())
        touch.update(emptyList())
        assertEquals(Touch(right, 0x40000, 103, 88), frames.last().single())
    }

    @Test
    fun cancelOnlyEndsTheOwningSessionsContactsEvenWithIdenticalPhoneIds() {
        val first = WindowsTouch(device)
        val second = WindowsTouch(device)
        first.update(listOf(Contact(0, 10, 10), Contact(2, 20, 20)))
        val canceled = frames.last().map { it.copy(flags = 0x48000) }
        second.update(listOf(Contact(0, 40, 80)))
        val remaining = frames.last().single { it.x == 40 }.copy(flags = 0x20006)
        assertTrue(canceled.none { it.id == remaining.id })
        first.cancel()
        assertEquals((canceled + remaining).toSet(), frames.last().toSet())
        second.update(emptyList())
        assertEquals(remaining.copy(flags = 0x40000), frames.last().single())
    }

    @Test
    fun failedMoveCancelsAtAcceptedPositionAndAllowsANewGesture() {
        val touch = WindowsTouch(device)
        touch.update(listOf(Contact(3, 11, 12)))
        val down = frames.last().single()
        rejectNext = true
        assertFalse(touch.update(listOf(Contact(3, 55, 56))))
        assertEquals(down.copy(flags = 0x48000), frames.last().single())
        assertTrue(touch.update(listOf(Contact(3, 30, 40))))
        assertEquals(0x10006, frames.last().single().flags)
        touch.cancel()
    }
}
