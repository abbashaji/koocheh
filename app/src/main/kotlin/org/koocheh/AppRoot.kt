package org.koocheh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.NavHostController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koocheh.data.ProfileRepository
import org.koocheh.data.SettingsRepository
import org.koocheh.familiar.FamiliarPrompt
import org.koocheh.model.ContextId
import org.koocheh.security.DecoyGate
import org.koocheh.security.SecureWindowPolicy
import org.koocheh.storage.UnlockResult
import org.koocheh.ui.lock.DecoyGateRouter
import org.koocheh.ui.lock.GateMode
import org.koocheh.ui.lock.SecureWindowApplier
import org.koocheh.ui.lock.UnlockOutcome
import org.koocheh.ui.lock.UnlockScreen
import org.koocheh.ui.lock.UnlockVault
import org.koocheh.ui.nav.AppNavHost
import org.koocheh.ui.nav.Routes
import org.koocheh.ui.onboarding.InviteActivationCallback
import org.koocheh.ui.onboarding.OnboardingScreen
import org.koocheh.ui.signals.SignalsViewModel

internal val secureWindow = SecureWindowApplier { SecureWindowPolicy().apply(it) }
internal val profiles = ProfileRepository { ServiceLocator.secureStore.forContext(it) }
internal val settingsRepository = SettingsRepository { ServiceLocator.secureStore.forContext(it) }

/** Any non-empty code is accepted until invite verification is wired (C-035). */
private val invites = object : InviteActivationCallback {
    override fun activate(code: String, onResult: (success: Boolean) -> Unit) = onResult(code.isNotEmpty())
}

private val unlockVault = object : UnlockVault {
    override suspend fun unlock(pin: CharArray): UnlockOutcome = withContext(Dispatchers.Default) {
        UnlockOutcome.valueOf(ServiceLocator.keyVault.unlock(pin).name)
    }
}

private val decoyGate = object : DecoyGateRouter {
    override fun route(result: UnlockOutcome): GateMode =
        GateMode.valueOf(DecoyGate().route(UnlockResult.valueOf(result.name)).name)
}

private fun isUnlocked(): Boolean = runCatching { ServiceLocator.keyVault.namespace }.isSuccess

/** The only place screens are wired together. */
@Composable
fun AppRoot() {
    val startRoute = remember {
        if (ServiceLocator.keyVault.isInitialized()) Routes.LOCK else Routes.ONBOARDING
    }
    AppNavHost(
        startRoute = startRoute,
        externalScreens = mapOf<String, @Composable (NavHostController) -> Unit>(
            Routes.ONBOARDING to { nav -> OnboardingRoute(nav) },
            Routes.LOCK to { nav -> LockRoute(nav) },
            Routes.PROFILE to { _ -> ProfileRoute() },
            Routes.SETTINGS to { nav -> SettingsRoute(nav) },
            Routes.SECURITY to { _ -> SecurityRoute() },
        ),
        signalsViewModel = ::signalsViewModel,
        // Nothing is sighted until scanning is wired, so no hello can be started yet.
        disclosureViewModel = { error("no disclosure session") },
        chatService = { ServiceLocator.chatService(ContextId.SOCIAL) },
        helloPeerKey = { "" },
        isUnlocked = ::isUnlocked,
    )
}

@Composable
private fun OnboardingRoute(nav: NavHostController) {
    val scope = rememberCoroutineScope()
    OnboardingScreen(invites, secureWindow, onPinCreated = { pin ->
        scope.launch {
            val created = withContext(Dispatchers.Default) {
                val vault = ServiceLocator.keyVault
                try {
                    if (vault.isInitialized()) {
                        false
                    } else {
                        vault.initialize(pin)
                        vault.unlock(pin) == UnlockResult.REAL
                    }
                } finally {
                    pin.fill('\u0000')
                }
            }
            if (created) {
                nav.navigate(Routes.SIGNALS) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                nav.navigate(Routes.PROFILE)
            } else {
                nav.navigate(Routes.LOCK) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            }
        }
    })
}

@Composable
private fun LockRoute(nav: NavHostController) {
    UnlockScreen(
        vault = unlockVault,
        decoyGate = decoyGate,
        secureWindow = secureWindow,
        onRouted = { nav.navigate(Routes.SIGNALS) { popUpTo(Routes.LOCK) { inclusive = true } } },
        onStartSetup = { nav.navigate(Routes.ONBOARDING) { popUpTo(Routes.LOCK) { inclusive = true } } },
    )
}

private fun signalsViewModel() = SignalsViewModel(
    sharedCounts = flowOf(emptyList()),
    threshold = flow { emit(settingsRepository.load().scan.tier0Threshold) },
    loadPrompts = ::familiarPrompts,
    today = { epochDay(System.currentTimeMillis()) },
)

private suspend fun familiarPrompts(today: Int): List<FamiliarPrompt> = try {
    val minimum = settingsRepository.load().scan.familiarStrangerThreshold
    ContextId.entries
        .flatMap { ServiceLocator.familiarTracker(it).prompts(it, today) }
        .filter { it.encounters >= minimum }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // Release builds have no PSI library yet, and the vault may lock underneath us.
    emptyList()
}
