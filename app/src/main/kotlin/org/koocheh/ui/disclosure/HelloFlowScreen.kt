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
import org.koocheh.model.DisclosureTier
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

        when (s.tier) {
            DisclosureTier.T0_SIGNAL -> {
                Text("Say hello?")
                Text(
                    "They will only see that someone nearby shares some interests with them. " +
                        "Nothing more is revealed until they confirm too.",
                    modifier = Modifier.padding(top = 8.dp),
                )
                Button(onClick = viewModel::sayHello, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Say hello")
                }
            }
            DisclosureTier.T1_HELLO -> {
                Text("You share ${s.sharedCount ?: 0} interests.")
                Text(
                    "Next step: you would both see a nickname, a short line and an age range. " +
                        "Nothing is revealed until they confirm too.",
                    modifier = Modifier.padding(top = 8.dp),
                )
                Button(onClick = viewModel::confirmNext, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Confirm")
                }
            }
            DisclosureTier.T2_BIO -> {
                Text(s.peerNickname ?: "")
                s.peerLine?.let { Text(it, modifier = Modifier.padding(top = 4.dp)) }
                s.peerAgeRange?.let { Text(it.toString(), modifier = Modifier.padding(top = 4.dp)) }
                Text(
                    "Next step: you would both be able to reveal an optional photo. " +
                        "It stays blurred, and nothing is revealed until they confirm too.",
                    modifier = Modifier.padding(top = 8.dp),
                )
                PhotoRevealView(s.peerPhoto?.let(viewModel.photoBytes), s.tier.ordinal)
                Button(onClick = viewModel::confirmNext, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Confirm")
                }
            }
            else -> {
                Text(s.peerNickname ?: "")
                s.peerLine?.let { Text(it, modifier = Modifier.padding(top = 4.dp)) }
                PhotoRevealView(s.peerPhoto?.let(viewModel.photoBytes), s.tier.ordinal)
                Button(onClick = onOpenChat, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Open chat")
                }
            }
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
