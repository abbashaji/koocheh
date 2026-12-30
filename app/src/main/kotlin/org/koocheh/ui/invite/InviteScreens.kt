package org.koocheh.ui.invite

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.koocheh.invites.InviteKeyCode
import org.koocheh.invites.InviteMember
import org.koocheh.invites.InviteResult
import org.koocheh.invites.QrPixels
import org.koocheh.ui.UiCopy
import org.koocheh.ui.lock.SecureScreen
import org.koocheh.ui.lock.SecureWindowApplier
import org.koocheh.ui.onboarding.InviteActivationCallback

data class InviteStatus(val keyCode: String, val publicKeyHex: String, val member: Boolean)

/** What the invite screens need. Failures are reported as null or false, never thrown. */
class InviteController(
    val founderBuild: Boolean,
    private val member: () -> InviteMember,
    private val now: () -> Long = System::currentTimeMillis,
) : InviteActivationCallback {
    override fun activate(code: String, onResult: (success: Boolean) -> Unit) =
        onResult(runCatching { member().activate(code, now()) is InviteResult.Valid }.getOrDefault(false))

    fun status(): InviteStatus? = runCatching {
        val key = member().publicKey()
        InviteStatus(InviteKeyCode.encode(key), key.joinToString("") { "%02x".format(it) }, member().isMember())
    }.getOrNull()

    fun issue(keyCode: String): String? = runCatching { member().issue(keyCode, now()) }.getOrNull()
}

private const val UNAVAILABLE = "Invites are not available on this device."

/** The onboarding step: show the own key, then scan the invite a member made for it. */
@Composable
fun JoinStep(invites: InviteController, onActivated: () -> Unit) {
    val status = remember { invites.status() }
    var failed by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    fun activate(text: String) = invites.activate(text.trim()) { ok -> if (ok) onActivated() else failed = true }
    val scan = rememberScanner(::activate)
    if (status == null) {
        Text(UNAVAILABLE, color = MaterialTheme.colorScheme.error)
        return
    }
    if (invites.founderBuild) {
        Text("Founder setup", style = MaterialTheme.typography.headlineSmall)
        FounderKey(status.publicKeyHex)
        Button(onClick = onActivated, modifier = Modifier.fillMaxWidth()) { Text(UiCopy.BRIEFING_CONTINUE) }
        return
    }
    // An earlier run already accepted an invite; it cannot be used a second time.
    if (status.member) {
        LaunchedEffect(Unit) { onActivated() }
        return
    }
    Text(UiCopy.INVITE_TITLE, style = MaterialTheme.typography.headlineSmall)
    Text("Show this code to the member who is inviting you, then scan their invite.")
    QrImage(status.keyCode)
    Button(onClick = scan, modifier = Modifier.fillMaxWidth()) { Text("Scan invite") }
    OutlinedTextField(
        value = code,
        onValueChange = { code = it; failed = false },
        label = { Text(UiCopy.INVITE_HINT) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    if (failed) Text(UiCopy.INVITE_FAILED, color = MaterialTheme.colorScheme.error)
    Button(onClick = { activate(code) }, enabled = code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
        Text(UiCopy.INVITE_ACTIVATE)
    }
}

/** A member scans a newcomer's key and shows back a single-use invite bound to it. */
@Composable
fun InviteMemberScreen(invites: InviteController, secureWindow: SecureWindowApplier, onDone: () -> Unit) =
    SecureScreen(secureWindow) {
        BackHandler(onBack = onDone)
        val status = remember { invites.status() }
        var invite by remember { mutableStateOf<String?>(null) }
        var failed by remember { mutableStateOf(false) }
        val scan = rememberScanner { keyCode ->
            invite = invites.issue(keyCode)
            failed = invite == null
        }
        Column(
            Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Invite someone", style = MaterialTheme.typography.headlineSmall)
            if (invites.founderBuild && status != null) FounderKey(status.publicKeyHex)
            val shown = invite
            when {
                status == null -> Text(UNAVAILABLE, color = MaterialTheme.colorScheme.error)
                !status.member -> Text("This install cannot issue invites.")
                shown != null -> {
                    Text("Let them scan this. It works once, only for them, for 7 days.")
                    QrImage(shown)
                }
                else -> {
                    Text("Scan the code shown on their phone.")
                    if (failed) Text("No invite could be made for that code.", color = MaterialTheme.colorScheme.error)
                    Button(onClick = scan, modifier = Modifier.fillMaxWidth()) { Text("Scan their code") }
                }
            }
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Done") }
        }
    }

@Composable
private fun FounderKey(hex: String) {
    Text("Founder public key. Build the app with koocheh.founderKey set to this value:")
    SelectionContainer { Text(hex) }
}

@Composable
private fun rememberScanner(onText: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(onText) }
    return {
        launcher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setBeepEnabled(false)
                .setPrompt("")
                .setOrientationLocked(false),
        )
    }
}

@Composable
private fun QrImage(text: String) {
    val image = remember(text) {
        val qr = QrPixels.of(text)
        val colors = IntArray(qr.dark.size) { if (qr.dark[it]) Color.BLACK else Color.WHITE }
        Bitmap.createBitmap(colors, qr.size, qr.size, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(
        bitmap = image,
        contentDescription = "QR code",
        filterQuality = FilterQuality.None,
        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
    )
}
