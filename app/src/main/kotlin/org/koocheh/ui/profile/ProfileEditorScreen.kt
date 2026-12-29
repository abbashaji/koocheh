package org.koocheh.ui.profile

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koocheh.model.AgeRange
import org.koocheh.model.InterestTag
import org.koocheh.ui.UiCopy
import org.koocheh.ui.lock.SecureScreen
import org.koocheh.ui.lock.SecureWindowApplier

@Composable
fun ProfileEditorScreen(
    store: ProfileStore,
    contexts: List<ProfileContext>,
    initialContextId: String,
    secureWindow: SecureWindowApplier,
    onPickPhoto: (onPicked: (ByteArray) -> Unit) -> Unit,
) = SecureScreen(secureWindow) {
    var contextId by remember { mutableStateOf(initialContextId) }
    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(UiCopy.PROFILE_TITLE, style = MaterialTheme.typography.headlineSmall)
        Text(UiCopy.PROFILE_CONTEXT_NOTE)
        ContextSwitcher(contexts, contextId, onSelect = { contextId = it })
        // key() drops all editor state on switch, so the other context's data is never shown.
        key(contextId) { ProfileForm(store, contextId, onPickPhoto) }
    }
}

@Composable
private fun ProfileForm(
    store: ProfileStore,
    contextId: String,
    onPickPhoto: (onPicked: (ByteArray) -> Unit) -> Unit,
) {
    var loaded by remember { mutableStateOf<ProfileDraft?>(null) }
    var newTag by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(contextId) { loaded = store.load(contextId) }
    // Nothing is editable until the stored profile arrives, so a save cannot overwrite it with blanks.
    val draft = loaded ?: return
    fun edit(next: ProfileDraft) { loaded = next; status = null }

    OutlinedTextField(
        value = draft.nickname, onValueChange = { edit(draft.copy(nickname = it)) },
        label = { Text(UiCopy.NICKNAME_LABEL) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
    )
    Text(UiCopy.AGE_RANGE_LABEL)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AgeRange.entries.forEach { range ->
            FilterChip(
                selected = draft.ageRange == range.name,
                onClick = { edit(draft.copy(ageRange = range.name)) },
                label = { Text(ageLabel(range)) },
            )
        }
    }
    Text(UiCopy.TAGS_LABEL)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        draft.tags.forEach { tag ->
            AssistChip(onClick = { edit(draft.copy(tags = draft.tags - tag)) }, label = { Text("$tag \u2715") })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = newTag, onValueChange = { newTag = it.take(InterestTag.MAX_LENGTH) },
            modifier = Modifier.weight(1f), singleLine = true,
        )
        OutlinedButton(
            onClick = { edit(draft.copy(tags = (draft.tags + newTag.trim().lowercase()).distinct())); newTag = "" },
            enabled = newTag.isNotBlank() && draft.tags.size < UiCopy.MAX_TAGS,
        ) { Text(UiCopy.TAG_ADD) }
    }
    OutlinedTextField(
        value = draft.line,
        onValueChange = { edit(draft.copy(line = it.take(UiCopy.MAX_LINE))) },
        label = { Text(UiCopy.LINE_LABEL) }, modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Switch(checked = draft.photoEnabled, onCheckedChange = { edit(draft.copy(photoEnabled = it)) })
        Text(UiCopy.PHOTO_LABEL, Modifier.padding(start = 12.dp))
    }
    Text(UiCopy.PHOTO_NOTE, style = MaterialTheme.typography.bodySmall)
    if (draft.photoEnabled) {
        OutlinedButton(onClick = { onPickPhoto { bytes -> loaded?.let { edit(it.copy(photo = bytes)) } } }) {
            Text(UiCopy.PHOTO_PICK)
        }
        if (draft.photo != null) Text(UiCopy.PHOTO_ADDED)
    }
    status?.let { Text(it) }
    Button(
        onClick = {
            scope.launch {
                status = when {
                    draft.nickname.isBlank() || draft.ageRange.isEmpty() -> UiCopy.PROFILE_INCOMPLETE
                    store.save(contextId, draft) -> UiCopy.PROFILE_SAVED
                    else -> UiCopy.SAVE_FAILED
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(UiCopy.PROFILE_SAVE) }
}

private fun ageLabel(range: AgeRange): String = when (range) {
    AgeRange.R18_24 -> "18-24"
    AgeRange.R25_34 -> "25-34"
    AgeRange.R35_44 -> "35-44"
    AgeRange.R45_PLUS -> "45+"
}
