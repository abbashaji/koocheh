package org.koocheh.net

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.koocheh.chat.ChatService
import org.koocheh.chat.ChatSessionManager
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.Role
import org.koocheh.crypto.SecureSessionFactory
import org.koocheh.disclosure.TierState
import org.koocheh.model.DisclosureTier
import org.koocheh.transport.PeerChannel

private const val NONCE_BYTES = 16
private const val TAG_BYTES = 16
private const val SECRET_BYTES = 32
private const val SLOTS = ChatService.MAX_PAIRS

/**
 * Chat over one connection, run on both phones. A peer matched earlier is recognised by proving
 * knowledge of the pair secret; a new one gets a secret once the session reaches Tier 4. Nothing of
 * this is advertised. Then messages are exchanged in rounds for as long as the link lasts.
 *
 * The channel underneath is encrypted but not authenticated, see [SecureChannel].
 */
class ChatExchange(
    private val chat: ChatService,
    private val backend: CryptoBackend,
    private val roundMs: Long = 5_000L,
    /** Pair secrets of blocked peers. */
    private val blocked: suspend () -> List<ByteArray> = { emptyList() },
) {
    private val manager = ChatSessionManager(chat)

    private enum class Match { KNOWN, NEW, BLOCKED }

    /**
     * The two phones must pass opposite [initiator] values. Never closes [channel]. Returns false
     * when the peer is blocked, so that the caller can drop the link.
     */
    suspend fun run(
        peerKey: String,
        channel: PeerChannel,
        initiator: Boolean,
        state: StateFlow<TierState>,
    ): Boolean {
        val match = recognise(peerKey, channel, initiator)
        if (match == Match.BLOCKED) return false
        if (match == Match.NEW) {
            val reached = state.first { it.withdrawn || it.tier == DisclosureTier.T4_CHAT }
            if (reached.tier != DisclosureTier.T4_CHAT) return true
            pair(peerKey, channel, initiator)
        }
        // The manager closes its channel after each round, but the link also carries disclosure.
        val open = object : PeerChannel by channel {
            override fun close() = Unit
        }
        while (round(peerKey, open, initiator)) delay(roundMs)
        return true
    }

    private suspend fun round(peerKey: String, channel: PeerChannel, initiator: Boolean): Boolean {
        val throwaway = backend.dhKeypair()
        try {
            val role = if (initiator) Role.INITIATOR else Role.RESPONDER
            val handshake = SecureSessionFactory(backend).start(role, throwaway, null)
            return manager.exchange(peerKey, channel, handshake, initiator)
        } finally {
            throwaway.destroy()
        }
    }

    /**
     * Both sides always send the same number of tags, random ones filling the unused places, so a
     * stranger learns neither a stable value nor how many matches are remembered.
     */
    private suspend fun recognise(peerKey: String, channel: PeerChannel, initiator: Boolean): Match {
        val mine = backend.randomBytes(NONCE_BYTES)
        channel.send(mine)
        val theirs = channel.receive()
        if (theirs.size != NONCE_BYTES) throw IOException("malformed nonce")
        val nonces = if (initiator) mine + theirs else theirs + mine

        val refused = blocked()
        // No tag for a blocked secret: offering one would keep the peer's copy alive.
        val secrets = chat.pairSecrets().filterNot { s -> refused.any { it.contentEquals(s) } }.take(SLOTS)
        val tags = secrets.map { tag(it, initiator, nonces) } +
            List(SLOTS - secrets.size) { backend.randomBytes(TAG_BYTES) }
        // Sorted so that a position does not show which tags are real.
        channel.send(tags.sortedBy(::hexOf).fold(ByteArray(0)) { all, t -> all + t })

        val received = channel.receive()
        if (received.size != SLOTS * TAG_BYTES) throw IOException("malformed tags")
        val peerTags = List(SLOTS) { received.copyOfRange(it * TAG_BYTES, (it + 1) * TAG_BYTES) }
        fun offered(secret: ByteArray): Boolean {
            val expected = tag(secret, !initiator, nonces)
            return peerTags.any { MessageDigest.isEqual(it, expected) }
        }
        if (refused.any(::offered)) return Match.BLOCKED
        // Both sides hold the same common secrets, so both pick the same one.
        val common = secrets.filter(::offered).minByOrNull(::hexOf)
        return if (common != null && chat.resume(peerKey, common)) Match.KNOWN else Match.NEW
    }

    private suspend fun pair(peerKey: String, channel: PeerChannel, initiator: Boolean) {
        val secret = if (initiator) {
            backend.randomBytes(SECRET_BYTES).also { channel.send(it) }
        } else {
            channel.receive()
        }
        if (secret.size != SECRET_BYTES) throw IOException("malformed pair secret")
        chat.pair(peerKey, secret)
    }

    /** The role byte stops a tag from being echoed back to its sender. */
    private fun tag(secret: ByteArray, fromInitiator: Boolean, nonces: ByteArray): ByteArray {
        val role: Byte = if (fromInitiator) 1 else 2
        return backend.hmacSha256(secret, byteArrayOf(role) + nonces).copyOf(TAG_BYTES)
    }

    private fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
