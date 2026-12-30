package org.koocheh

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.io.ByteArrayOutputStream
import org.koocheh.model.AgeRange
import org.koocheh.model.InterestTag
import org.koocheh.model.ScanMode
import org.koocheh.model.Profile
import org.koocheh.security.PhotoSanitizer
import org.koocheh.ui.profile.ProfileContext
import org.koocheh.ui.profile.ProfileDraft
import org.koocheh.ui.profile.ProfileEditorScreen
import org.koocheh.ui.profile.ProfileStore
import org.koocheh.ui.settings.LauncherAliasOption
import org.koocheh.ui.settings.ScanSettings
import org.koocheh.ui.settings.SecurityActions
import org.koocheh.ui.settings.SecuritySettingsScreen
import org.koocheh.ui.settings.SettingsScreen
import org.koocheh.ui.settings.SettingsStore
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import org.koocheh.crypto.LazySodiumBackend
import org.koocheh.crypto.Signer
import org.koocheh.invites.FileNonceLedger
import org.koocheh.invites.InviteIdentityStore
import org.koocheh.invites.InviteMember
import org.koocheh.invites.InviteSigner
import org.koocheh.storage.KeystoreMasterKeyWrapper
import org.koocheh.storage.SecureStore
import org.koocheh.ui.decoy.DecoyNotes
import org.koocheh.ui.decoy.DecoyScreen
import org.koocheh.ui.decoy.routeAfterUnlock
import org.koocheh.ui.nav.panicIfEnabled
import org.koocheh.ui.invite.InviteController
import org.koocheh.ui.invite.InviteMemberScreen
import org.koocheh.ui.onboarding.OnboardingScreen
import org.koocheh.ui.disclosure.DisclosureViewModel
import org.koocheh.ui.signals.SignalsViewModel

internal val secureWindow = SecureWindowApplier { SecureWindowPolicy().apply(it) }
internal val profiles = ProfileRepository { ServiceLocator.secureStore.forContext(it) }
internal val settingsRepository = SettingsRepository { ServiceLocator.secureStore.forContext(it) }

private val inviteMember: InviteMember by lazy {
    // Kept as "koocheh-" database files so that SecureStore.deleteAllFiles removes them on a wipe.
    fun file(name: String): File = ServiceLocator.context().getDatabasePath("koocheh-$name")
    val wrapper = KeystoreMasterKeyWrapper("koocheh.invite.v1")
    val signer = Signer(LazySodiumBackend())
    InviteMember(
        signer = object : InviteSigner {
            override fun sign(secretKey: ByteArray, message: ByteArray) = signer.sign(secretKey, message)
            override fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray) =
                signer.verify(publicKey, message, signature)
        },
        founderKey = BuildConfig.FOUNDER_KEY.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
        context = ACTIVE_CONTEXT,
        store = InviteIdentityStore(file("invite-id"), wrapper::wrap, wrapper::unwrap),
        used = FileNonceLedger(file("invite-used")),
        issued = FileNonceLedger(file("invite-issued")),
        newKeys = { signer.newKeypair().let { it.publicKey to it.secretKey } },
    )
}

private val invites = InviteController(BuildConfig.FOUNDER, { inviteMember })

private val unlockVault = object : UnlockVault {
    override suspend fun unlock(pin: CharArray): UnlockOutcome = withContext(Dispatchers.Default) {
        UnlockOutcome.valueOf(ServiceLocator.keyVault.unlock(pin).name)
    }

    override suspend fun retryAfterMs(): Long = withContext(Dispatchers.Default) {
        ServiceLocator.keyVault.retryAfterMs()
    }
}

private val decoyGate = object : DecoyGateRouter {
    override fun route(result: UnlockOutcome): GateMode =
        GateMode.valueOf(DecoyGate().route(UnlockResult.valueOf(result.name)).name)
}

private fun namespaceIs(name: String): Boolean =
    runCatching { ServiceLocator.keyVault.namespace }.getOrNull() == name

/** Open with the real PIN. A decoy unlock does not count. */
private fun isUnlocked(): Boolean = namespaceIs("real")

private val decoyNotes = DecoyNotes { ServiceLocator.secureStore.forContext(ContextId.WORK) }

/** The only place screens are wired together. */
@Composable
fun AppRoot() {
    val startRoute = remember {
        if (ServiceLocator.keyVault.isInitialized()) Routes.LOCK else Routes.ONBOARDING
    }
    // Counts unlocks, so that every unlock after a lock starts discovery again.
    var unlocks by rememberSaveable { mutableIntStateOf(0) }
    val onUnlocked: () -> Unit = { unlocks++ }
    DiscoveryStarter(unlocks)
    // The peer whose hello flow is open.
    val hello = remember { arrayOf("") }
    val panicScope = rememberCoroutineScope()
    val onPanic: () -> Unit = remember {
        {
            panicScope.launch {
                panicIfEnabled({ settingsRepository.load().panicGestureEnabled }) { ServiceLocator.panicWipe.wipe() }
            }
        }
    }
    AppNavHost(
        startRoute = startRoute,
        externalScreens = mapOf<String, @Composable (NavHostController) -> Unit>(
            Routes.ONBOARDING to { nav -> OnboardingRoute(nav, onUnlocked) },
            Routes.LOCK to { nav -> LockRoute(nav, onUnlocked) },
            Routes.PROFILE to { _ -> ProfileRoute() },
            Routes.SETTINGS to { nav -> SettingsRoute(nav) },
            Routes.SECURITY to { _ -> SecurityRoute(onPanic) },
            Routes.DECOY to { _ -> DecoyScreen(decoyNotes) },
        ),
        signalsViewModel = ::signalsViewModel,
        selectHello = {
            val key = runCatching { ServiceLocator.orchestrator.bestPeerKey() }.getOrNull()
            if (key != null) hello[0] = key
            key != null
        },
        disclosureViewModel = {
            val session = checkNotNull(ServiceLocator.orchestrator.session(hello[0])) { "no disclosure session" }
            DisclosureViewModel(session) { it.bytes }
        },
        chatService = { ServiceLocator.chatService(ContextId.SOCIAL) },
        helloPeerKey = { hello[0] },
        isUnlocked = ::isUnlocked,
        isDecoy = { namespaceIs("decoy") },
        onPanic = onPanic,
        canBlock = { key -> runCatching { ServiceLocator.orchestrator.canBlock(key) }.getOrDefault(false) },
        block = { key -> runCatching { ServiceLocator.orchestrator.block(key) }.getOrDefault(false) },
    )
}

/**
 * After an unlock: asks for permissions, then for Bluetooth to be turned on, then starts the
 * foreground service. A refusal leaves the app usable without discovery until the next unlock.
 */
@Composable
private fun DiscoveryStarter(unlocks: Int) {
    val context = LocalContext.current
    fun adapter(): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    fun startIfReady() {
        if (!isUnlocked() || !BluetoothPermissions.radioGranted(context)) return
        if (adapter()?.isEnabled != true) return
        val mode = ScanMode.entries.firstOrNull { it.name == "BALANCED" } ?: ScanMode.entries.first()
        DiscoveryForegroundService.start(context, mode)
    }
    val enableBluetooth = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { startIfReady() }
    fun enableThenStart() {
        if (!isUnlocked() || !BluetoothPermissions.radioGranted(context)) return
        val adapter = adapter() ?: return
        if (adapter.isEnabled) {
            startIfReady()
        } else {
            runCatching { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        }
    }
    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { enableThenStart() }
    LaunchedEffect(unlocks) {
        if (unlocks == 0 || !isUnlocked()) return@LaunchedEffect
        val missing = BluetoothPermissions.missing(context)
        if (missing.isEmpty()) enableThenStart() else permissions.launch(missing)
    }
}

@Composable
private fun OnboardingRoute(nav: NavHostController, onUnlocked: () -> Unit) {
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
                onUnlocked()
                nav.navigate(Routes.SIGNALS) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                nav.navigate(Routes.PROFILE)
            } else {
                nav.navigate(Routes.LOCK) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            }
        }
    })
}

@Composable
private fun LockRoute(nav: NavHostController, onUnlocked: () -> Unit) {
    UnlockScreen(
        vault = unlockVault,
        decoyGate = decoyGate,
        secureWindow = secureWindow,
        onRouted = { mode ->
            // The decoy view must not start discovery.
            if (mode != GateMode.DECOY) onUnlocked()
            nav.navigate(routeAfterUnlock(mode)) { popUpTo(Routes.LOCK) { inclusive = true } }
        },
        onStartSetup = { nav.navigate(Routes.ONBOARDING) { popUpTo(Routes.LOCK) { inclusive = true } } },
    )
}

private fun signalsViewModel() = SignalsViewModel(
    sharedCounts = runCatching { ServiceLocator.orchestrator.sharedCounts }.getOrDefault(flowOf(emptyList())),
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

@Composable
private fun ProfileRoute() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { arrayOfNulls<(ByteArray) -> Unit>(1) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val deliver = pending[0]
        if (uri != null && deliver != null) {
            scope.launch { loadPhoto(context, uri)?.let(deliver) }
        }
    }
    ProfileEditorScreen(
        store = profileStore,
        contexts = listOf(
            ProfileContext(ContextId.WORK.name, "Work"),
            ProfileContext(ContextId.SOCIAL.name, "Social"),
        ),
        initialContextId = ContextId.WORK.name,
        secureWindow = secureWindow,
        onPickPhoto = { deliver ->
            pending[0] = deliver
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
    )
}

private val profileStore = object : ProfileStore {
    override suspend fun load(contextId: String): ProfileDraft {
        val p = profiles.load(ContextId.valueOf(contextId)) ?: return ProfileDraft()
        return ProfileDraft(p.nickname, p.ageRange.name, p.tags.map { it.value }, p.line, p.photo != null, p.photo)
    }

    override suspend fun save(contextId: String, draft: ProfileDraft): Boolean = succeeds {
        val ctx = ContextId.valueOf(contextId)
        val profile = Profile(
            ctx,
            draft.nickname.trim(),
            AgeRange.valueOf(draft.ageRange),
            draft.tags.map { InterestTag(it) },
            draft.line,
            if (draft.photoEnabled) draft.photo else null,
        )
        require(profile.validate().isEmpty())
        profiles.save(ctx, profile)
    }
}

private suspend fun succeeds(block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

private const val PHOTO_MAX_PX = 1024

/** Downscales so the record stays small, then re-encodes to drop metadata. Null if unreadable. */
private suspend fun loadPhoto(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        fun open() = requireNotNull(context.contentResolver.openInputStream(uri))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > PHOTO_MAX_PX) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = requireNotNull(open().use { BitmapFactory.decodeStream(it, null, options) })
        val scaled = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, scaled)
        bitmap.recycle()
        PhotoSanitizer().sanitize(scaled.toByteArray())
    }.getOrNull()
}

private val settingsStore = object : SettingsStore {
    override suspend fun load(): ScanSettings = settingsRepository.load().scan

    override suspend fun save(settings: ScanSettings) {
        succeeds { settingsRepository.update { it.copy(scan = settings) } }
    }
}

@Composable
private fun SettingsRoute(nav: NavHostController) {
    var inviting by rememberSaveable { mutableStateOf(false) }
    if (inviting) {
        InviteMemberScreen(invites, secureWindow) { inviting = false }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            SettingsScreen(settingsStore, secureWindow, onOpenSecurity = { nav.navigate(Routes.SECURITY) })
        }
        Button(
            onClick = { inviting = true },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        ) { Text("Invite someone") }
    }
}

@Composable
private fun SecurityRoute(onPanic: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val panic by produceState<Boolean?>(null) { value = settingsRepository.load().panicGestureEnabled }
    val panicEnabled = panic ?: return
    val actions = remember {
        object : SecurityActions {
            override suspend fun enrollDecoyPin(pin: CharArray) = enroll(pin) {
                ServiceLocator.keyVault.enrollDecoyPin(it)
                SecureStore.deleteDecoyFiles(context.applicationContext)
            }

            override suspend fun enrollWipePin(pin: CharArray) = enroll(pin) { ServiceLocator.keyVault.enrollWipePin(it) }

            override fun setPanicGestureEnabled(enabled: Boolean) {
                scope.launch { succeeds { settingsRepository.update { it.copy(panicGestureEnabled = enabled) } } }
            }

            override fun selectLauncherAlias(aliasId: String) {
                LauncherAliasManager(context).select(LauncherAlias.valueOf(aliasId))
            }
        }
    }
    SecuritySettingsScreen(
        actions = actions,
        aliases = listOf(
            LauncherAliasOption(LauncherAlias.PRIMARY.name, stringResource(R.string.alias_label_primary)),
            LauncherAliasOption(LauncherAlias.NOTES.name, stringResource(R.string.alias_label_notes)),
            LauncherAliasOption(LauncherAlias.CALC.name, stringResource(R.string.alias_label_calc)),
        ),
        initialAliasId = remember { currentAlias(context).name },
        secureWindow = secureWindow,
        panicInitiallyEnabled = panicEnabled,
        onPanic = onPanic,
    )
}

/**
 * The decoy view reports success without touching the vault: a refusal there would show a coercer
 * that this is not the real view.
 */
private suspend fun enroll(pin: CharArray, action: (CharArray) -> Unit): Boolean =
    withContext(Dispatchers.Default) {
        try {
            ServiceLocator.keyVault.namespace == "decoy" || succeeds { action(pin) }
        } finally {
            pin.fill('\u0000')
        }
    }

private fun currentAlias(context: Context): LauncherAlias = LauncherAlias.entries.firstOrNull {
    val component = ComponentName(context.packageName, "org.koocheh${it.className}")
    context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
} ?: LauncherAlias.PRIMARY
