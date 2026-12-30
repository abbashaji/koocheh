package org.koocheh.ui.disclosure

import org.koocheh.model.DisclosureTier

enum class HelloAction { SAY_HELLO, CONFIRM, OPEN_CHAT }

/** [consent] says what the next mutual confirmation reveals; null when nothing is left to confirm. */
data class HelloTierCopy(val consent: String?, val action: HelloAction, val actionLabel: String)

object HelloCopy {
    private const val MUTUAL = "Nothing new is revealed until you both confirm."

    fun of(tier: DisclosureTier): HelloTierCopy = when (tier.ordinal) {
        0 -> HelloTierCopy(
            "Next step: you would both see a nickname and the interest tags you share. $MUTUAL",
            HelloAction.SAY_HELLO,
            "Say hello",
        )
        1 -> confirm("Next step: you would both see a short line and an age range. $MUTUAL")
        2 -> confirm(
            "Next step: you would both see each other's photo, if one was added. " +
                "It would be blurred. $MUTUAL",
        )
        3 -> confirm(
            "Last step: you would both be able to see the clear photo, if one was added, " +
                "and to chat. $MUTUAL",
        )
        else -> HelloTierCopy(null, HelloAction.OPEN_CHAT, "Open chat")
    }

    private fun confirm(consent: String) = HelloTierCopy(consent, HelloAction.CONFIRM, "Confirm")
}
