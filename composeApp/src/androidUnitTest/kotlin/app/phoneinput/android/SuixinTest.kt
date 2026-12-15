package app.phoneinput.android

import app.phoneinput.android.ui.computerSlots
import app.phoneinput.protocol.HostOs
import kotlin.test.Test
import kotlin.test.assertEquals

class SuixinTest {
    private val home = Host("家里电脑", "192.0.2.11", 5825, HostOs.Unknown)
    private val office = Host("办公室电脑", "192.0.2.12", 5825, HostOs.Unknown)

    @Test fun slotsAreIndependentOfLastConnection() {
        assertEquals(listOf(home, office), computerSlots(listOf(office, home), null, null))
        assertEquals(listOf(office, home), computerSlots(listOf(home, office), office.key, home.key))
    }

    @Test fun missingOrAmbiguousTargetRequiresSelection() {
        val another = home.copy(address = "192.0.2.13")
        assertEquals(listOf(null, office), computerSlots(listOf(home, another, office), null, null))
        assertEquals(listOf(null, office), computerSlots(listOf(another, office), home.key, office.key))
        assertEquals(listOf(null, home), computerSlots(listOf(home), null, home.key))
    }
}
