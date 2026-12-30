package org.koocheh

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koocheh.invites.FileNonceLedger
import org.koocheh.invites.InMemoryNonceLedger
import org.koocheh.invites.InviteChain
import org.koocheh.invites.InviteIdentityStore
import org.koocheh.invites.InviteIssuer
import org.koocheh.invites.InviteKeyCode
import org.koocheh.invites.InviteMember
import org.koocheh.invites.InviteResult
import org.koocheh.invites.InviteSigner
import org.koocheh.invites.MAX_INVITE_DEPTH
import org.koocheh.model.ContextId
import org.koocheh.ui.invite.InviteController

class InviteFlowTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Fake: public key == secret key; signature = SHA-256(key || message). */
    private object FakeSigner : InviteSigner {
        override fun sign(secretKey: ByteArray, message: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(secretKey + message)

        override fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
            sign(publicKey, message).contentEquals(signature)
    }

    private val founderKey = ByteArray(32) { 7 }
    private val now = 1_000_000L

    /** Opening the same [dir] again stands for an app restart. */
    private fun install(
        dir: File = folder.newFolder(),
        key: ByteArray = newKey(),
        trusted: ByteArray = founderKey,
    ) = InviteMember(
        FakeSigner,
        trusted,
        ContextId.SOCIAL,
        InviteIdentityStore(File(dir, "id"), { it }, { it }),
        FileNonceLedger(File(dir, "used")),
        FileNonceLedger(File(dir, "issued")),
        { key to key },
    )

    private fun newKey(): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().toByteArray())

    private fun founder() = install(key = founderKey)

    private fun InviteMember.inviteFor(other: InviteMember): String =
        checkNotNull(issue(InviteKeyCode.encode(other.publicKey()), now))

    @Test
    fun selfSignedInviteIsRejected() {
        val newcomer = install()
        val attacker = newKey()
        val token = InviteIssuer(FakeSigner, attacker, attacker, InMemoryNonceLedger())
            .issue(ContextId.SOCIAL, newcomer.publicKey(), now)
        assertEquals(InviteResult.Untrusted, newcomer.activate(InviteChain.encodeText(listOf(token)), now))
        assertFalse(newcomer.isMember())
    }

    @Test
    fun membershipPassesDownTheChainAndOutlivesTheInvite() {
        val dir = folder.newFolder()
        val key = newKey()
        val first = install(dir, key)
        assertTrue(first.activate(founder().inviteFor(first), now) is InviteResult.Valid)
        val second = install()
        assertTrue(second.activate(first.inviteFor(second), now) is InviteResult.Valid)
        assertTrue(install(dir, key).isMember())
    }

    @Test
    fun usedNonceSurvivesRestart() {
        val dir = folder.newFolder()
        val key = newKey()
        val newcomer = install(dir, key)
        val invite = founder().inviteFor(newcomer)
        assertTrue(newcomer.activate(invite, now) is InviteResult.Valid)
        assertEquals(InviteResult.Replayed, install(dir, key).activate(invite, now))
    }

    @Test
    fun buildWithoutFounderKeyTrustsNothing() {
        val newcomer = install(trusted = ByteArray(0))
        assertEquals(InviteResult.Untrusted, newcomer.activate(founder().inviteFor(newcomer), now))
    }

    @Test
    fun nonMemberCannotIssue() {
        assertNull(install().issue(InviteKeyCode.encode(newKey()), now))
    }

    @Test
    fun chainStopsAtTheMaximumDepth() {
        var member = founder()
        repeat(MAX_INVITE_DEPTH) {
            val next = install()
            assertTrue(next.activate(member.inviteFor(next), now) is InviteResult.Valid)
            member = next
        }
        assertNull(member.issue(InviteKeyCode.encode(newKey()), now))
    }

    @Test
    fun controllerRefusesAnyOtherText() {
        val newcomer = install()
        var accepted: Boolean? = null
        InviteController(false, { newcomer }, { now }).activate("anything") { accepted = it }
        assertEquals(false, accepted)
    }
}
