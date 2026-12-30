package org.koocheh.ui.disclosure

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.koocheh.ui.nav.ApplySecureWindow

@Composable
fun HelloFlowScreen(
    viewModel: DisclosureViewModel,
    onWithdrawn: () -> Unit,
    onOpenChat: () -> Unit,
    modifier: Modifier = Modifier,
    canBlock: suspend () -> Boolean = { false },
    onBlock: suspend () -> Boolean = { false },
) {
    ApplySecureWindow()
    val s by viewModel.state.collectAsState()
    var blocked by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // The pair secret appears some time after the last tier, so this is asked again and again.
    val blockable by produceState(false) {
        while (true) {
            value = runCatching { canBlock() }.getOrDefault(false)
            delay(1_000L)
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        if (blocked) {
            Text(
                "Blocked. Your copy of the chat is deleted; theirs may remain for up to 24 hours. " +
                    "This phone can be recognised for up to a day, so it may appear again after that.",
            )
            Button(onClick = onWithdrawn, modifier = Modifier.padding(top = 12.dp)) { Text("Back") }
            return@Column
        }
        if (s.withdrawn) {
            Text("You withdrew. Everything exchanged has been deleted.")
            Button(onClick = onWithdrawn, modifier = Modifier.padding(top = 12.dp)) { Text("Back") }
            // A lost link also ends here, and the peer can still be recognised later.
            if (blockable) BlockAction { scope.launch { if (onBlock()) blocked = true } }
            return@Column
        }

        val copy = HelloCopy.of(s.tier)
        val tier = s.tier.ordinal
        if (tier == 0) Text("Say hello?")
        if (tier >= 1) {
            Text(s.peerNickname ?: "")
            Text("You share ${s.sharedCount ?: 0} interests.", modifier = Modifier.padding(top = 4.dp))
            val tags = s.sharedTags.orEmpty()
            if (tags.isNotEmpty()) Text(tags.joinToString(), modifier = Modifier.padding(top = 4.dp))
        }
        if (tier >= 2) {
            s.peerLine?.let { Text(it, modifier = Modifier.padding(top = 4.dp)) }
            s.peerAgeRange?.let { Text(it.toString(), modifier = Modifier.padding(top = 4.dp)) }
        }
        if (tier >= 3) PhotoRevealView(s.peerPhoto?.let(viewModel.photoBytes), tier)
        copy.consent?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
        Button(
            onClick = {
                when (copy.action) {
                    HelloAction.SAY_HELLO -> viewModel.sayHello()
                    HelloAction.CONFIRM -> viewModel.confirmNext()
                    HelloAction.OPEN_CHAT -> onOpenChat()
                }
            },
            modifier = Modifier.padding(top = 12.dp),
        ) {
            Text(copy.actionLabel)
        }

        // Visible at every tier.
        OutlinedButton(onClick = viewModel::withdraw, modifier = Modifier.padding(top = 24.dp)) {
            Text("Withdraw")
        }
        Text(
            "Withdrawing deletes everything exchanged.",
            modifier = Modifier.padding(top = 4.dp),
        )
        if (blockable) BlockAction { scope.launch { if (onBlock()) blocked = true } }
    }
}

@Composable
private fun BlockAction(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(top = 12.dp)) { Text("Block") }
    Text(
        "Blocking also refuses this phone while it can still be recognised, up to a day.",
        modifier = Modifier.padding(top = 4.dp),
    )
}
