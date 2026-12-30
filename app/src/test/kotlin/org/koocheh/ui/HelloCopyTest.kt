package org.koocheh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koocheh.model.DisclosureTier
import org.koocheh.ui.disclosure.HelloAction
import org.koocheh.ui.disclosure.HelloCopy

class HelloCopyTest {
    private val tiers = DisclosureTier.entries
    private fun consent(i: Int) = HelloCopy.of(tiers[i]).consent.orEmpty()

    @Test
    fun tiersAreInTheExpectedOrder() {
        assertEquals(5, tiers.size)
        tiers.forEachIndexed { i, tier -> assertTrue(tier.name.startsWith("T$i")) }
    }

    @Test
    fun everyTierOffersTheRightAction() {
        val expected = listOf(
            HelloAction.SAY_HELLO,
            HelloAction.CONFIRM,
            HelloAction.CONFIRM,
            HelloAction.CONFIRM,
            HelloAction.OPEN_CHAT,
        )
        assertEquals(expected, tiers.map { HelloCopy.of(it).action })
    }

    @Test
    fun everyTierStatesWhatTheNextStepReveals() {
        assertTrue("nickname" in consent(0) && "interest tags" in consent(0))
        assertTrue("short line" in consent(1) && "age range" in consent(1))
        assertTrue("photo" in consent(2) && "blurred" in consent(2))
        assertTrue("clear photo" in consent(3) && "chat" in consent(3))
        assertNull(HelloCopy.of(tiers[4]).consent)
    }

    @Test
    fun noEarlyStepPromisesLaterReveals() {
        assertTrue("short line" !in consent(0))
        assertTrue("photo" !in consent(1))
        assertTrue("chat" !in consent(2))
    }
}
