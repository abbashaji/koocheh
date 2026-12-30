package org.koocheh.ui.settings

import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.koocheh.ui.UiCopy
import org.koocheh.ui.lock.SecureScreen
import org.koocheh.ui.lock.SecureWindowApplier

enum class ScanMode { PASSIVE, NORMAL, COMMUTE }

/** Minutes since midnight, start inclusive, end exclusive. */
data class TimeWindow(val startMinute: Int, val endMinute: Int)

/** Defaults are the safest values: Passive scanning, conservative thresholds, no windows. */
data class ScanSettings(
    val mode: ScanMode = ScanMode.PASSIVE,
    val commuteWindows: List<TimeWindow> = emptyList(),
    val tier0Threshold: Int = 3,
    val familiarStrangerThreshold: Int = 3,
)

interface SettingsStore {
    suspend fun load(): ScanSettings
    suspend fun save(settings: ScanSettings)
}

@Composable
fun SettingsScreen(
    store: SettingsStore,
    secureWindow: SecureWindowApplier,
    onOpenSecurity: () -> Unit,
    onOpenPilot: () -> Unit = {},
) = SecureScreen(secureWindow) {
    var loaded by remember { mutableStateOf<ScanSettings?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) { loaded = store.load() }
    val settings = loaded ?: return@SecureScreen
    fun persist(next: ScanSettings) { scope.launch { store.save(next) } }
    fun update(next: ScanSettings) { loaded = next; persist(next) }
    fun addWindow(window: TimeWindow) {
        val current = loaded ?: return
        if (window.endMinute > window.startMinute) {
            update(current.copy(commuteWindows = current.commuteWindows + window))
        }
    }
    fun pickWindow() {
        TimePickerDialog(context, { _, startHour, startMinute ->
            TimePickerDialog(context, { _, endHour, endMinute ->
                addWindow(TimeWindow(startHour * 60 + startMinute, endHour * 60 + endMinute))
            }, startHour, startMinute, true).show()
        }, 8, 0, true).show()
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(UiCopy.SETTINGS_TITLE, style = MaterialTheme.typography.headlineSmall)
        Text(UiCopy.SCAN_MODE_LABEL)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ScanMode.PASSIVE to UiCopy.SCAN_PASSIVE,
                ScanMode.NORMAL to UiCopy.SCAN_NORMAL,
                ScanMode.COMMUTE to UiCopy.SCAN_COMMUTE,
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = settings.mode == mode,
                    onClick = { update(settings.copy(mode = mode)) },
                    label = { Text(label) },
                )
            }
        }
        if (settings.mode == ScanMode.COMMUTE) {
            Text(UiCopy.SCAN_COMMUTE_NOTE)
            settings.commuteWindows.forEach { Text(formatWindow(it)) }
            OutlinedButton(onClick = { pickWindow() }) { Text(UiCopy.WINDOW_ADD) }
        }
        Text("${UiCopy.TIER0_LABEL}: ${settings.tier0Threshold}")
        Slider(
            value = settings.tier0Threshold.toFloat(),
            onValueChange = { loaded = settings.copy(tier0Threshold = it.toInt()) },
            onValueChangeFinished = { loaded?.let { persist(it) } },
            valueRange = 1f..10f, steps = 8,
        )
        Text("${UiCopy.FAMILIAR_LABEL}: ${settings.familiarStrangerThreshold}")
        Slider(
            value = settings.familiarStrangerThreshold.toFloat(),
            onValueChange = { loaded = settings.copy(familiarStrangerThreshold = it.toInt()) },
            onValueChangeFinished = { loaded?.let { persist(it) } },
            valueRange = 2f..20f, steps = 17,
        )
        OutlinedButton(onClick = onOpenSecurity) { Text(UiCopy.SECURITY_TITLE) }
        OutlinedButton(onClick = onOpenPilot) { Text("Pilot and sharing") }
    }
}

private fun formatWindow(w: TimeWindow): String {
    fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    return "${hm(w.startMinute)} - ${hm(w.endMinute)}"
}
