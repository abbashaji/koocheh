package org.koocheh.ui.decoy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.launch
import org.koocheh.model.DisclosureTier
import org.koocheh.security.DecoyContent
import org.koocheh.storage.ContextStore
import org.koocheh.ui.lock.GateMode
import org.koocheh.ui.nav.ApplySecureWindow
import org.koocheh.ui.nav.Routes

private const val NOTES_KEY = "__notes__"

/** Where an unlock leads. The decoy view is a screen of its own and shares nothing with the app. */
internal fun routeAfterUnlock(mode: GateMode): String =
    if (mode == GateMode.DECOY) Routes.DECOY else Routes.SIGNALS

/** The notes of the decoy view, kept in the store that the decoy PIN opens. */
class DecoyNotes(private val store: () -> ContextStore) {

    /** Sample notes until something has been saved, or when the store cannot be read. */
    suspend fun load(): List<String> = runCatching {
        store().getPeerRecord(NOTES_KEY)?.let { record ->
            DataInputStream(ByteArrayInputStream(record.payload)).use { input ->
                List(input.readInt()) { input.readUTF() }
            }
        }
    }.getOrNull() ?: samples()

    suspend fun save(notes: List<String>) {
        runCatching {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(notes.size)
                notes.forEach { out.writeUTF(it) }
            }
            store().putPeerRecord(NOTES_KEY, DisclosureTier.T0_SIGNAL, bytes.toByteArray())
        }
    }

    private fun samples() = listOf(
        "Weekend ideas: " + DecoyContent.tags.take(3).joinToString(", "),
        "Shopping: milk, eggs, bread",
        "Water the plants",
    )
}

/** A plain notes screen: no discovery, no real data. */
@Composable
fun DecoyScreen(store: DecoyNotes) {
    ApplySecureWindow()
    var notes by remember { mutableStateOf<List<String>?>(null) }
    var draft by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { notes = store.load() }
    val current = notes ?: return
    fun change(next: List<String>) {
        notes = next
        scope.launch { store.save(next) }
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Notes", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(value = draft, onValueChange = { draft = it.take(2000) }, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                change(listOf(draft.trim()) + current)
                draft = ""
            },
            enabled = draft.isNotBlank(),
        ) { Text("Add note") }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(current) { index, note ->
                Row(Modifier.fillMaxWidth()) {
                    Text(note, Modifier.weight(1f).padding(top = 12.dp))
                    TextButton(onClick = { change(current.filterIndexed { i, _ -> i != index }) }) { Text("Delete") }
                }
            }
        }
    }
}
