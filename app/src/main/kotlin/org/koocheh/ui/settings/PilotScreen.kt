package org.koocheh.ui.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import kotlinx.coroutines.launch
import org.koocheh.invites.ApkShare
import org.koocheh.pilot.Consent
import org.koocheh.pilot.ExperimentFlags
import org.koocheh.pilot.PilotExporter
import org.koocheh.pilot.PilotRecorder
import org.koocheh.pilot.PilotStore
import org.koocheh.pilot.ShareSink
import org.koocheh.ui.lock.SecureScreen
import org.koocheh.ui.lock.SecureWindowApplier

/** Consent gate in front of the pilot counters: nothing is stored until consent is given. */
class PilotController(
    private val store: PilotStore,
    private val clear: () -> Unit,
    private val sink: ShareSink,
    private val today: () -> Int,
) {
    private val recorder = PilotRecorder(store)

    @Synchronized
    fun consent(): Consent? {
        val version = store.get(K_VERSION) ?: return null
        val day = store.get(K_DAY) ?: return null
        return Consent(true, version.toInt(), day.toInt())
    }

    @Synchronized
    fun grant() {
        if (consent() != null) return
        store.put(K_DAY, today().toLong())
        store.put(K_VERSION, Consent.CURRENT_VERSION.toLong())
    }

    /** Withdrawing deletes the consent and every counter. */
    @Synchronized
    fun withdraw() = clear()

    /** Without an assigned arm all three are on, which is how the app normally behaves. */
    @Synchronized
    fun flags(): ExperimentFlags = ExperimentFlags.assign(store.get(K_ARM)?.toInt() ?: (ExperimentFlags.ARM_COUNT - 1))

    @Synchronized
    fun setFlags(flags: ExperimentFlags) {
        if (consent() != null) store.put(K_ARM, flags.arm.toLong())
    }

    fun appOpened() = record { appOpened(it) }
    fun firstSignal() = record { firstSignal(it) }
    fun mutualHello() = record { mutualHello(it) }
    fun meetUp(happened: Boolean) = record { day ->
        appOpened(day)
        meetUp(happened)
    }

    suspend fun export() {
        PilotExporter(recorder, flags(), sink).exportJson(consent())
    }

    @Synchronized
    private fun record(event: PilotRecorder.(day: Int) -> Unit) {
        val consent = consent() ?: return
        recorder.event((today() - consent.recordedOnDay).coerceAtLeast(0))
    }

    private companion object {
        const val K_VERSION = "consent.version"
        const val K_DAY = "consent.day"
        const val K_ARM = "arm"
    }
}

/** Offers the export as text to the system share sheet, at the participant's request only. */
internal class TextShareSink(private val context: Context) : ShareSink {
    override fun share(fileName: String, mimeType: String, bytes: ByteArray) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, fileName)
            .putExtra(Intent.EXTRA_TEXT, bytes.decodeToString())
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun PilotScreen(pilot: PilotController, secureWindow: SecureWindowApplier, onBack: () -> Unit) =
    SecureScreen(secureWindow) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var consented by remember { mutableStateOf(pilot.consent() != null) }
        var flags by remember { mutableStateOf(pilot.flags()) }
        var status by remember { mutableStateOf<String?>(null) }
        val fingerprint = remember { signingFingerprint(context) }

        fun change(next: ExperimentFlags) {
            pilot.setFlags(next)
            flags = pilot.flags()
        }

        Column(
            Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Pilot and sharing", style = MaterialTheme.typography.headlineSmall)
            Text(
                "If you join the pilot, this phone counts how you use the app. No names or IDs are recorded. " +
                    "Nothing is sent unless you export it. Leaving deletes the counts.",
            )
            Toggle("I agree to take part in the pilot", consented) {
                if (it) pilot.grant() else pilot.withdraw()
                consented = pilot.consent() != null
                flags = pilot.flags()
            }
            if (consented) {
                Text("Experiment settings (set as your coordinator tells you)")
                Toggle("Familiar stranger prompts", flags.familiarPrompts) { change(flags.copy(familiarPrompts = it)) }
                Toggle("Tiered reveal (label only)", flags.tieredDisclosure) { change(flags.copy(tieredDisclosure = it)) }
                Toggle("Invite tokens (label only)", flags.inviteTokens) { change(flags.copy(inviteTokens = it)) }
                Text("Did you meet someone?")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pilot.meetUp(true); status = "Saved" }) { Text("Yes") }
                    OutlinedButton(onClick = { pilot.meetUp(false); status = "Saved" }) { Text("No") }
                }
                OutlinedButton(onClick = {
                    scope.launch { runCatching { pilot.export() }.onFailure { status = "Export failed" } }
                }) { Text("Export pilot data") }
            }
            OutlinedButton(onClick = {
                runCatching { ApkShare(context).share() }.onFailure { status = "Sharing failed" }
            }) { Text("Share this app") }
            Text("Signing fingerprint (SHA-256)")
            Text(fingerprint ?: "Unavailable", style = MaterialTheme.typography.bodySmall)
            status?.let { Text(it) }
            OutlinedButton(onClick = onBack) { Text("Back") }
        }
    }

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = checked, onCheckedChange = onChange)
        Text(label, Modifier.padding(start = 12.dp))
    }
}

@Suppress("DEPRECATION")
private fun signingFingerprint(context: Context): String? = runCatching {
    val manager = context.packageManager
    val certificates = if (Build.VERSION.SDK_INT >= 28) {
        manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo!!.apkContentsSigners
    } else {
        manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures!!
    }
    MessageDigest.getInstance("SHA-256").digest(certificates[0].toByteArray())
        .joinToString(":") { "%02X".format(it) }
}.getOrNull()
