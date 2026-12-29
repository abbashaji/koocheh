package org.koocheh

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koocheh.data.ProfileRepository
import org.koocheh.data.SettingsRepository
import org.koocheh.model.AgeRange
import org.koocheh.model.ContextId
import org.koocheh.model.DisclosureTier
import org.koocheh.model.InterestTag
import org.koocheh.model.Profile
import org.koocheh.storage.ContextStore
import org.koocheh.storage.PeerRecord
import org.koocheh.storage.StoredMessage

private class MemoryStore : ContextStore {
    val records = HashMap<String, PeerRecord>()
    override suspend fun putPeerRecord(peerKey: String, tier: DisclosureTier, payload: ByteArray) {
        records[peerKey] = PeerRecord(peerKey, tier, payload)
    }
    override suspend fun getPeerRecord(peerKey: String) = records[peerKey]
    override suspend fun deletePeer(peerKey: String) { records.remove(peerKey) }
    override suspend fun incrementEncounter(linkKey: ByteArray, day: Int) = Unit
    override suspend fun encountersFor(linkKey: ByteArray, sinceDay: Int) = emptyList<Int>()
    override suspend fun putMessage(peerKey: String, expiresAtMs: Long, cipher: ByteArray) = Unit
    override suspend fun messages(peerKey: String) = emptyList<StoredMessage>()
    override suspend fun purgeExpired(nowMs: Long) = Unit
}

class ProfileRepositoryTest {
    private val stores = ContextId.entries.associateWith { MemoryStore() }
    private val profiles = ProfileRepository { stores.getValue(it) }

    private fun profile(ctx: ContextId, photo: ByteArray? = null) =
        Profile(ctx, "nick-$ctx", AgeRange.R25_34, listOf(InterestTag("tea")), "hello", photo)

    @Test
    fun savedProfileLoadsBackUnderTheSelfKey() = runTest {
        val saved = profile(ContextId.WORK, byteArrayOf(1, 2, 3))
        profiles.save(ContextId.WORK, saved)
        assertEquals(saved, profiles.load(ContextId.WORK))
        assertEquals(setOf("__self__"), stores.getValue(ContextId.WORK).records.keys)
    }

    @Test
    fun contextsDoNotShareProfiles() = runTest {
        profiles.save(ContextId.WORK, profile(ContextId.WORK))
        assertNull(profiles.load(ContextId.SOCIAL))
    }

    @Test(expected = IllegalArgumentException::class)
    fun savingIntoTheWrongContextIsRefused() = runTest {
        profiles.save(ContextId.SOCIAL, profile(ContextId.WORK))
    }

    @Test
    fun settingsDefaultToThreeAndPersist() = runTest {
        val settings = SettingsRepository { stores.getValue(it) }
        assertEquals(3, settings.load().scan.familiarStrangerThreshold)
        settings.update { it.copy(panicGestureEnabled = false) }
        assertEquals(false, settings.load().panicGestureEnabled)
    }
}
