package org.koocheh.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koocheh.model.AgeRange
import org.koocheh.model.ContextId
import org.koocheh.model.DisclosureTier
import org.koocheh.model.InterestTag
import org.koocheh.model.Profile
import org.koocheh.storage.ContextStore
import org.koocheh.ui.settings.ScanMode
import org.koocheh.ui.settings.ScanSettings
import org.koocheh.ui.settings.TimeWindow

private const val SELF_KEY = "__self__"
private const val SETTINGS_KEY = "__settings__"
private const val VERSION = 1

/** The local user's profile: one record per context, inside that context's encrypted store. */
class ProfileRepository(private val storeFor: (ContextId) -> ContextStore) {

    suspend fun load(ctx: ContextId): Profile? =
        storeFor(ctx).getPeerRecord(SELF_KEY)?.let { decode(ctx, it.payload) }

    suspend fun save(ctx: ContextId, profile: Profile) {
        require(profile.context == ctx) { "profile belongs to another context" }
        storeFor(ctx).putPeerRecord(SELF_KEY, DisclosureTier.T0_SIGNAL, encode(profile))
    }

    private fun encode(p: Profile): ByteArray = write { out ->
        out.writeUTF(p.nickname)
        out.writeUTF(p.ageRange.name)
        out.writeInt(p.tags.size)
        p.tags.forEach { out.writeUTF(it.value) }
        out.writeUTF(p.line)
        val photo = p.photo
        out.writeInt(photo?.size ?: -1)
        if (photo != null) out.write(photo)
    }

    private fun decode(ctx: ContextId, bytes: ByteArray): Profile = read(bytes) { input ->
        val nickname = input.readUTF()
        val ageRange = AgeRange.valueOf(input.readUTF())
        val tags = List(input.readInt()) { InterestTag(input.readUTF()) }
        val line = input.readUTF()
        val size = input.readInt()
        val photo = if (size < 0) null else ByteArray(size).also { input.readFully(it) }
        Profile(ctx, nickname, ageRange, tags, line, photo)
    }
}

data class AppSettings(
    val scan: ScanSettings = ScanSettings(),
    val panicGestureEnabled: Boolean = true,
)

/** App settings, one encrypted record in the WORK store (settings hold no identifiers). */
class SettingsRepository(private val storeFor: (ContextId) -> ContextStore) {
    private val lock = Mutex()

    suspend fun load(): AppSettings =
        storeFor(ContextId.WORK).getPeerRecord(SETTINGS_KEY)?.let { decode(it.payload) } ?: AppSettings()

    suspend fun update(change: (AppSettings) -> AppSettings) = lock.withLock {
        val next = change(load())
        storeFor(ContextId.WORK).putPeerRecord(SETTINGS_KEY, DisclosureTier.T0_SIGNAL, encode(next))
    }

    private fun encode(s: AppSettings): ByteArray = write { out ->
        out.writeUTF(s.scan.mode.name)
        out.writeInt(s.scan.commuteWindows.size)
        s.scan.commuteWindows.forEach {
            out.writeInt(it.startMinute)
            out.writeInt(it.endMinute)
        }
        out.writeInt(s.scan.tier0Threshold)
        out.writeInt(s.scan.familiarStrangerThreshold)
        out.writeBoolean(s.panicGestureEnabled)
    }

    private fun decode(bytes: ByteArray): AppSettings = read(bytes) { input ->
        val mode = ScanMode.valueOf(input.readUTF())
        val windows = List(input.readInt()) { TimeWindow(input.readInt(), input.readInt()) }
        val scan = ScanSettings(mode, windows, input.readInt(), input.readInt())
        AppSettings(scan, input.readBoolean())
    }
}

private fun write(body: (DataOutputStream) -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use {
        it.writeByte(VERSION)
        body(it)
    }
    return bytes.toByteArray()
}

private fun <T> read(bytes: ByteArray, body: (DataInputStream) -> T): T =
    DataInputStream(ByteArrayInputStream(bytes)).use {
        require(it.readByte().toInt() == VERSION) { "unknown record version" }
        body(it)
    }
