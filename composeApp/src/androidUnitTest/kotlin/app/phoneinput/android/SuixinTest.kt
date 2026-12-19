package app.phoneinput.android

import app.phoneinput.android.ui.computerSlots
import app.phoneinput.protocol.HostOs
import kotlin.test.Test
import kotlin.test.assertEquals

class SuixinTest {
    private val home = Host("家里电脑", "192.0.2.11", 5825, HostOs.Unknown)
    private val office = Host("办公室电脑", "192.0.2.12", 5825, HostOs.Unknown)
    private val superHost = Host("16SUPER", "192.168.1.240", 5823, HostOs.Windows)
    private val direct = Host("LLWBGEAOOTCLROJ", "100.81.177.63", 5823, HostOs.Windows)

    @Test fun homeAndRelayUseSeparateAudioAndScreenPortsAfterRestart() {
        val relay = requireNotNull(computerSlots(listOf(superHost), null, null)[1])
        assertEquals("192.168.1.240:15823", relay.key)
        assertEquals(15826, relay.screenPort)
        assertEquals(5826, superHost.screenPort)
        val renamed = relay.copy(name = "公司", customName = true)
        val saved = listOf(renamed, superHost)
        assertEquals(listOf(superHost, renamed), computerSlots(saved, null, null))
        assertEquals(renamed, lastSuccessfulHost(relay.key, null, saved))
    }

    @Test fun preferDirectOfficeUnlessBoundAndKeepSeparateManualTargets() {
        val relay = requireNotNull(computerSlots(listOf(superHost), null, null)[1])
        val saved = listOf(relay, superHost, office, direct)
        assertEquals(listOf(superHost, direct), computerSlots(saved, null, null))
        assertEquals(5826, direct.screenPort)
        assertEquals(listOf(superHost, relay), computerSlots(saved, null, relay.key))
        assertEquals(listOf(superHost, office), computerSlots(saved, null, office.key))
        assertEquals(listOf(superHost, null), computerSlots(saved, null, "missing"))
    }

    @Test fun inferRelayOnlyFromKnownHome() {
        val renamedHome = superHost.copy(name = "家用电脑", customName = true)
        val renamedRelay = computerSlots(listOf(renamedHome), null, null)[1]
        assertEquals("192.168.1.240:15823", renamedRelay?.key)
        val movedHome = superHost.copy(address = "192.168.1.88")
        assertEquals("192.168.1.88:15823", computerSlots(listOf(movedHome), null, null)[1]?.key)
        assertEquals(listOf(home, null), computerSlots(listOf(home), null, null))
        val unrelated = superHost.copy(name = "Study")
        assertEquals(listOf(unrelated, null), computerSlots(listOf(unrelated), unrelated.key, null))
        assertEquals(listOf(null, superHost), computerSlots(listOf(superHost), null, superHost.key))
    }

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
