package org.koocheh

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.koocheh.chat.ChatService
import org.koocheh.chat.MessageSealer
import org.koocheh.data.BlockList
import org.koocheh.disclosure.TierState
import org.koocheh.integration.InMemoryContextStore
import org.koocheh.integration.JdkCryptoBackend
import org.koocheh.model.DisclosureTier
import org.koocheh.model.FakeClock
import org.koocheh.net.ChatExchange
import org.koocheh.transport.PeerChannel
import org.koocheh.ui.decoy.DecoyNotes
import org.koocheh.ui.decoy.routeAfterUnlock
import org.koocheh.ui.lock.GateMode
import org.koocheh.ui.nav.Routes
import org.koocheh.ui.nav.panicIfEnabled

private class End(private val out: Channel<ByteArray>, private val inbox: Channel<ByteArray>) : PeerChannel {
    override suspend fun send(bytes: ByteArray) = out.send(bytes.copyOf())
    override suspend fun receive(): ByteArray = inbox.receive()
    override fun close() = Unit
}

private object PlainSealer : MessageSealer {
    override fun seal(plain: ByteArray) = plain.copyOf()
    override fun open(sealed: ByteArray) = sealed.copyOf()
}

class SafetyWiringTest {
    private val secret = ByteArray(32) { (it + 1).toByte() }

    private fun chat() = ChatService.create(InMemoryContextStore(), PlainSealer, FakeClock(now = 1_000L))

    @Test
    fun onlyTheDecoyPinLeadsToTheDecoyView() {
        assertEquals(Routes.DECOY, routeAfterUnlock(GateMode.DECOY))
        assertEquals(Routes.SIGNALS, routeAfterUnlock(GateMode.REAL))
    }

    @Test
    fun panicGestureHonoursTheSettingAndWipesWhenItCannotBeRead() = runBlocking {
        var wipes = 0
        panicIfEnabled({ false }) { wipes++ }
        assertEquals(0, wipes)
        panicIfEnabled({ true }) { wipes++ }
        panicIfEnabled({ error("store closed") }) { wipes++ }
        assertEquals(2, wipes)
    }

    @Test
    fun decoyNotesPersist() = runBlocking {
        val store = InMemoryContextStore()
        assertFalse(DecoyNotes { store }.load().isEmpty())
        DecoyNotes { store }.save(listOf("one", "two"))
        assertEquals(listOf("one", "two"), DecoyNotes { store }.load())
    }

    @Test
    fun blockListKeepsEachSecretOnce() = runBlocking {
        val store = InMemoryContextStore()
        BlockList { store }.add(secret)
        BlockList { store }.add(secret)
        assertArrayEquals(secret, BlockList { store }.secrets().single())
    }

    @Test
    fun blockedPeerIsNeitherResumedNorPaired() = runBlocking {
        val mine = chat()
        val theirs = chat()
        mine.pair("old-b", secret)
        theirs.pair("old-a", secret)
        val up = Channel<ByteArray>(Channel.UNLIMITED)
        val down = Channel<ByteArray>(Channel.UNLIMITED)
        val state = MutableStateFlow(TierState(DisclosureTier.T4_CHAT))
        val blocking = ChatExchange(mine, JdkCryptoBackend(), blocked = { listOf(secret) })
        val kept = async { blocking.run("new-b", End(up, down), true, state) }
        val peer = launch { ChatExchange(theirs, JdkCryptoBackend()).run("new-a", End(down, up), false, state) }
        assertFalse(withTimeout(5_000) { kept.await() })
        delay(200)
        assertNull(mine.pairSecret("new-b"))
        assertNull(theirs.pairSecret("new-a"))
        peer.cancelAndJoin()
    }
}
