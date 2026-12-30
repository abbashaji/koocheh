package org.koocheh.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koocheh.model.DisclosureTier
import org.koocheh.storage.ContextStore

private const val BLOCKED_KEY = "__blocked__"
private const val SECRET_BYTES = 32

/**
 * Pair secrets of blocked peers, one record in the encrypted store, kept without expiry. A peer is
 * only recognised by such a secret for as long as its own phone still offers it.
 */
class BlockList(private val store: () -> ContextStore) {
    private val lock = Mutex()

    suspend fun secrets(): List<ByteArray> = lock.withLock { read() }

    suspend fun add(secret: ByteArray) = lock.withLock {
        require(secret.size == SECRET_BYTES) { "bad pair secret" }
        val all = read()
        if (all.none { it.contentEquals(secret) }) {
            val payload = (all + secret).fold(ByteArray(0)) { acc, s -> acc + s }
            store().putPeerRecord(BLOCKED_KEY, DisclosureTier.T0_SIGNAL, payload)
        }
    }

    private suspend fun read(): List<ByteArray> {
        val bytes = store().getPeerRecord(BLOCKED_KEY)?.payload ?: return emptyList()
        return List(bytes.size / SECRET_BYTES) { bytes.copyOfRange(it * SECRET_BYTES, (it + 1) * SECRET_BYTES) }
    }
}
