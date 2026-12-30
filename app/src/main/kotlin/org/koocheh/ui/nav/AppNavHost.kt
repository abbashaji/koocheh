package org.koocheh.ui.nav

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import org.koocheh.ui.UiCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.koocheh.chat.ChatService
import org.koocheh.security.SecureWindowPolicy
import org.koocheh.ui.chat.ChatScreen
import org.koocheh.ui.disclosure.DisclosureViewModel
import org.koocheh.ui.disclosure.HelloFlowScreen
import org.koocheh.ui.signals.SignalsScreen
import org.koocheh.ui.signals.SignalsViewModel

object Routes {
    const val ONBOARDING = "onboarding"
    const val LOCK = "lock"
    const val PROFILE = "profile"
    const val SIGNALS = "signals"
    const val HELLO = "hello"
    const val CHAT = "chat"
    const val CHAT_PATTERN = "chat/{peerKey}"
    const val SETTINGS = "settings"
    const val SECURITY = "security"
}

/** Call from every screen: applies SecureWindowPolicy to the host window. */
@Composable
fun ApplySecureWindow() {
    val activity = LocalContext.current as? Activity
    LaunchedEffect(activity) { activity?.window?.let { SecureWindowPolicy().apply(it) } }
}

private fun <T : ViewModel> factoryOf(create: () -> T) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
}

/** Shows [content] only while the vault is open; otherwise returns to the lock screen. */
@Composable
private fun Guarded(nav: NavHostController, isUnlocked: () -> Boolean, content: @Composable () -> Unit) {
    if (isUnlocked()) {
        content()
    } else {
        LaunchedEffect(Unit) { nav.navigate(Routes.LOCK) { popUpTo(nav.graph.id) { inclusive = true } } }
    }
}

/**
 * Screens built elsewhere (onboarding, lock, profile, settings) are supplied in
 * [externalScreens], keyed by the route constants above. This host only knows their route names.
 */
@Composable
fun AppNavHost(
    startRoute: String,
    externalScreens: Map<String, @Composable (NavHostController) -> Unit>,
    signalsViewModel: () -> SignalsViewModel,
    /** Picks the peer to greet; false when nobody is connected any more. */
    selectHello: () -> Boolean,
    disclosureViewModel: () -> DisclosureViewModel,
    chatService: () -> ChatService,
    helloPeerKey: () -> String,
    isUnlocked: () -> Boolean,
    canBlock: suspend (String) -> Boolean,
    block: suspend (String) -> Boolean,
    navController: NavHostController = rememberNavController(),
) {
    NavHost(navController = navController, startDestination = startRoute) {
        listOf(Routes.ONBOARDING, Routes.LOCK).forEach { route ->
            composable(route) { externalScreens[route]?.invoke(navController) }
        }
        listOf(Routes.PROFILE, Routes.SETTINGS, Routes.SECURITY).forEach { route ->
            composable(route) {
                Guarded(navController, isUnlocked) { externalScreens[route]?.invoke(navController) }
            }
        }
        composable(Routes.SIGNALS) {
            Guarded(navController, isUnlocked) {
                val vm: SignalsViewModel = viewModel(factory = factoryOf(signalsViewModel))
                Column {
                    Row {
                        TextButton(onClick = { navController.navigate(Routes.PROFILE) }) { Text(UiCopy.PROFILE_TITLE) }
                        TextButton(onClick = { navController.navigate(Routes.SETTINGS) }) { Text(UiCopy.SETTINGS_TITLE) }
                    }
                    SignalsScreen(
                        vm,
                        onSayHello = { if (selectHello()) navController.navigate(Routes.HELLO) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        composable(Routes.HELLO) {
            Guarded(navController, isUnlocked) {
                val vm: DisclosureViewModel = viewModel(factory = factoryOf(disclosureViewModel))
                HelloFlowScreen(
                    vm,
                    onWithdrawn = { navController.popBackStack(Routes.SIGNALS, inclusive = false) },
                    onOpenChat = { navController.navigate("${Routes.CHAT}/${helloPeerKey()}") },
                    canBlock = { canBlock(helloPeerKey()) },
                    onBlock = { block(helloPeerKey()) },
                )
            }
        }
        composable(
            Routes.CHAT_PATTERN,
            arguments = listOf(navArgument("peerKey") { type = NavType.StringType }),
        ) { entry ->
            Guarded(navController, isUnlocked) {
                val service = remember { chatService() }
                ChatScreen(service, entry.arguments?.getString("peerKey").orEmpty())
            }
        }
    }
}
