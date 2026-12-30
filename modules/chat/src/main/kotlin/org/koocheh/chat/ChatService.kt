package org.koocheh.chat

import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koocheh.crypto.SecureSession
import org.koocheh.model.Clock
import org.koocheh.storage.ContextStore

data class ChatMessage(
    val id: String,
    val text: String,
    val sentAtMs: Long,
    val expiresAtMs: Long,
    val mine: Boolean,
)

/**
 * Tier 4 chat. The only place plaintext exists. Never logs message text.
 * Outgoing messages are stored sealed and delivered on next contact.
 */
class ChatService internal constructor(
    private val repo: ChatStore,
    private val now: () -> Long,
    private val ids: () -> String = { UUID.randomUUID().toString() },
) : EnvelopeSink {

    /** Lifetime for new messages; can only be shortened from the 24 h default. */
    @Volatile
    var expiryMs: Long = DEFAULT_EXPIRY_MS
        set(value) {
            field = value.coerceIn(MIN_EXPIRY_MS, DEFAULT_EXPIRY_MS)
        }

    private val changes = MutableStateFlow(0L)
    private val withdrawn = ConcurrentHashMap.newKeySet<String>()

    /** Current peer key to the key its conversation is stored under. */
    private val aliases = ConcurrentHashMap<String, String>()
    private val pairing = Mutex()

    private fun conv(peerKey: String) = aliases[peerKey] ?: peerKey

    /** Secrets shared with earlier matches, used to recognise them under a new id. */
    suspend fun pairSecrets(): List<ByteArray> =
        pairing.withLock { livePairs() }.map { Base64.getDecoder().decode(it.id) }

    /** The live pair secret of the conversation with [peerKey], or null. */
    suspend fun pairSecret(peerKey: String): ByteArray? {
        val c = conv(peerKey)
        return pairing.withLock { livePairs() }.lastOrNull { it.text == c }
            ?.let { Base64.getDecoder().decode(it.id) }
    }

    /** Remembers [secret] as the one shared with the peer now known as [peerKey]. */
    suspend fun pair(peerKey: String, secret: ByteArray) {
        val id = Base64.getEncoder().encodeToString(secret)
        val c = conv(peerKey)
        val t = now()
        rewritePairs { old ->
            old.filter { it.id != id && it.text != c }.takeLast(MAX_PAIRS - 1) +
                ChatRecord(KIND_PAIR, id, c, t, t + DEFAULT_EXPIRY_MS)
        }
    }

    /** The owner of [secret] is now known as [peerKey]. False if the secret is unknown or expired. */
    suspend fun resume(peerKey: String, secret: ByteArray): Boolean {
        val id = Base64.getEncoder().encodeToString(secret)
        var found: String? = null
        rewritePairs { old ->
            old.map {
                if (it.id != id) return@map it
                found = it.text
                it.copy(expiresAtMs = now() + DEFAULT_EXPIRY_MS)
            }
        }
        val c = found ?: return false
        if (c == peerKey) aliases.remove(peerKey) else aliases[peerKey] = c
        changed()
        return true
    }

    private suspend fun livePairs(): List<ChatRecord> {
        val t = now()
        return repo.records(PAIRS).filter { it.kind == KIND_PAIR && it.expiresAtMs > t }
    }

    private suspend fun rewritePairs(change: (List<ChatRecord>) -> List<ChatRecord>) = pairing.withLock {
        val next = change(livePairs())
        // A lost link cancels the chat job; it must not do so between delete and re-append.
        withContext(NonCancellable) {
            repo.delete(PAIRS)
            next.forEach { repo.append(PAIRS, it) }
        }
    }

    private suspend fun forgetPair(c: String) = rewritePairs { old -> old.filter { it.text != c } }

    suspend fun send(peerKey: String, text: String) {
        require(text.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES) {
            "message empty or too long"
        }
        val t = now()
        repo.append(conv(peerKey), ChatRecord(KIND_MSG, ids(), text, t, t + expiryMs, mine = true))
        changed()
    }

    fun conversation(peerKey: String): Flow<List<ChatMessage>> =
        changes.map { load(conv(peerKey)) }

    suspend fun purgeExpired() {
        repo.purge(now())
        changed()
    }

    /** Local withdrawal: delete the conversation and tell the peer at next contact. */
    suspend fun withdraw(peerKey: String) {
        val c = conv(peerKey)
        repo.delete(c)
        withdrawn.add(c)
        rewritePairs { old -> old.map { if (it.text == c) it.copy(withdrawn = true) else it } }
        changed()
    }

    private fun changed() {
        changes.value = changes.value + 1
    }

    private suspend fun load(peerKey: String): List<ChatMessage> {
        val t = now()
        return repo.records(peerKey)
            .filter { it.kind == KIND_MSG && it.expiresAtMs > t }
            .distinctBy { it.id }
            .sortedBy { it.sentAtMs }
            .map { ChatMessage(it.id, it.text, it.sentAtMs, it.expiresAtMs, it.mine) }
    }

    override suspend fun outgoing(peerKey: String, session: SecureSession): List<MessageEnvelope> {
        val t = now()
        val c = conv(peerKey)
        if (c in withdrawn || pairing.withLock { livePairs() }.any { it.text == c && it.withdrawn }) {
            return listOf(
                MessageEnvelope.of(EnvelopeKind.WITHDRAW, ids(), t, t, session.encrypt(ByteArray(0))),
            )
        }
        val recs = repo.records(c)
        val acked = recs.filter { it.kind == KIND_ACK }.map { it.id }.toSet()
        return recs
            .filter { it.kind == KIND_MSG && it.mine && it.id !in acked && it.expiresAtMs > t }
            .sortedBy { it.sentAtMs }
            .map {
                MessageEnvelope.of(
                    EnvelopeKind.MESSAGE, it.id, it.sentAtMs, it.expiresAtMs,
                    session.encrypt(it.text.toByteArray(Charsets.UTF_8)),
                )
            }
    }

    override suspend fun delivered(peerKey: String, envelope: MessageEnvelope) {
        when (envelope.kind) {
            EnvelopeKind.WITHDRAW -> {
                withdrawn.remove(conv(peerKey))
                forgetPair(conv(peerKey))
            }
            EnvelopeKind.MESSAGE -> {
                repo.append(
                    conv(peerKey),
                    ChatRecord(KIND_ACK, envelope.id, expiresAtMs = envelope.expiresAtMs, mine = true),
                )
            }
        }
    }

    /** Returns true when the peer signalled it is finished. Undecryptable input is dropped. */
    override suspend fun incoming(
        peerKey: String,
        session: SecureSession,
        envelope: MessageEnvelope,
    ): Boolean {
        val plain = try {
            session.decrypt(envelope.ciphertext())
        } catch (e: Exception) {
            return false
        }
        when (envelope.kind) {
            EnvelopeKind.FIN -> return true
            EnvelopeKind.WITHDRAW -> {
                repo.delete(conv(peerKey))
                forgetPair(conv(peerKey))
                changed()
            }
            EnvelopeKind.MESSAGE -> {
                val t = now()
                // A peer can never keep a message longer than the default lifetime.
                val expires = minOf(envelope.expiresAtMs, t + DEFAULT_EXPIRY_MS)
                if (expires <= t) return false
                if (repo.records(conv(peerKey)).any { it.id == envelope.id }) return false
                val text = try {
                    String(plain, Charsets.UTF_8)
                } catch (e: Exception) {
                    return false
                }
                repo.append(
                    conv(peerKey),
                    ChatRecord(KIND_MSG, envelope.id, text, minOf(envelope.sentAtMs, t), expires),
                )
                changed()
            }
        }
        return false
    }

    companion object {
        /** Matches remembered at once. */
        const val MAX_PAIRS = 8

        /** Storage key of the pair records; peer keys are hex, so it cannot collide. */
        private const val PAIRS = "#pairs"

        fun create(store: ContextStore, sealer: MessageSealer, clock: Clock): ChatService =
            ChatService(ChatStore(store.asPort(), sealer), { clock.nowMs() })
    }
}
