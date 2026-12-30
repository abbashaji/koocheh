package org.koocheh

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koocheh.pilot.ConsentRequiredException
import org.koocheh.pilot.PilotStore
import org.koocheh.pilot.ShareSink
import org.koocheh.ui.settings.PilotController

class PilotWiringTest {
    private val values = HashMap<String, Long>()
    private val shared = mutableListOf<String>()
    private var day = 100
    private val pilot = PilotController(
        object : PilotStore {
            override fun all(): Map<String, Long> = HashMap(values)
            override fun get(key: String): Long? = values[key]
            override fun put(key: String, value: Long) {
                values[key] = value
            }
        },
        { values.clear() },
        object : ShareSink {
            override fun share(fileName: String, mimeType: String, bytes: ByteArray) {
                shared.add(bytes.decodeToString())
            }
        },
        { day },
    )

    @Test
    fun recordsAndExportsNothingBeforeConsent() {
        pilot.appOpened()
        pilot.firstSignal()
        pilot.mutualHello()
        pilot.meetUp(true)
        pilot.setFlags(pilot.flags().copy(familiarPrompts = false))
        assertTrue(values.isEmpty())
        assertThrows(ConsentRequiredException::class.java) { runBlocking { pilot.export() } }
        assertTrue(shared.isEmpty())
    }

    @Test
    fun countsDaysFromConsentAndExportsOnRequest() = runBlocking {
        pilot.grant()
        pilot.firstSignal()
        day = 114
        pilot.appOpened()
        pilot.mutualHello()
        assertTrue(shared.isEmpty())
        pilot.export()
        val json = shared.single()
        assertTrue(json.contains("\"firstHelloDelayDays\":14"))
        assertTrue(json.contains("\"retainedDay14\":true"))
    }

    @Test
    fun withdrawingDeletesEverything() {
        pilot.grant()
        pilot.appOpened()
        pilot.withdraw()
        assertTrue(values.isEmpty())
        assertNull(pilot.consent())
        assertEquals(true, pilot.flags().familiarPrompts)
    }
}
