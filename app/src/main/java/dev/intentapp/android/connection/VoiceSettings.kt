package dev.intentapp.android.connection

import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTextButton
import dev.intentapp.android.navigation.LocalConnectionReady
import dev.intentapp.android.voice.LocalVoiceServer
import dev.intentapp.android.voice.LocalVoiceServices
import dev.intentapp.android.voice.VoiceEngine
import dev.intentapp.android.voice.VoiceEngineRow
import dev.intentapp.android.voice.VoiceModelState
import dev.intentapp.android.voice.VoiceModelStore
import kotlin.math.roundToInt

/** iOS SettingsVoiceSection: the models this phone and its server offer. */
@Composable
internal fun VoiceSettings() {
    val services = LocalVoiceServices.current ?: return
    val server = LocalVoiceServer.current
    val connected = LocalConnectionReady.current
    LaunchedEffect(server, connected) { if (connected) server?.load() }
    val model = services.model
    val saved = services.engine.value
    val selected = saved
        ?: VoiceEngine.OnDevice.takeIf { model?.state == VoiceModelState.Installed }
    val options = server?.options
    val missing = saved?.takeIf { engine ->
        engine != VoiceEngine.OnDevice && options?.none { it.engine == engine } == true
    }
    val rows = buildList {
        if (model != null) add(VoiceEngine.OnDevice to "Nemotron")
        options?.forEach { add(it.engine to it.model) }
        if (missing != null) add(missing to "Not set up on this server")
    }
    if (rows.isEmpty()) return
    SettingsGroup("Voice") {
        rows.forEachIndexed { index, (engine, detail) ->
            if (index > 0) SettingsDivider()
            val isSelected = engine == selected
            VoiceEngineRow(
                engine,
                detail,
                Modifier.selectable(isSelected, engine != missing, Role.RadioButton) {
                    services.engine.value = engine
                },
                isSelected
            )
        }
        model?.let {
            SettingsDivider()
            VoiceModelRow(it)
        }
    }
}

@Composable
private fun VoiceModelRow(model: VoiceModelStore) {
    var confirms by remember { mutableStateOf(false) }
    when (val state = model.state) {
        VoiceModelState.NotInstalled ->
            SettingsRow(R.drawable.ic_download, "Download model (660 MB)", onClick = model::install)
        VoiceModelState.Failed ->
            SettingsRow(
                R.drawable.ic_clockwise_arrow,
                "Retry model download",
                onClick = model::install
            )
        is VoiceModelState.Installing ->
            SettingsRow(
                R.drawable.intent_close,
                "Cancel download (${(state.fraction * PERCENT).roundToInt()}%)",
                onClick = model::cancelInstall
            )
        VoiceModelState.Installed ->
            SettingsRow(
                R.drawable.ic_delete,
                "Remove downloaded model",
                onClick = { confirms = true }
            )
    }
    if (confirms) {
        AlertDialog(
            onDismissRequest = { confirms = false },
            title = { Text("Remove the on-device model?") },
            text = { Text("This frees about 660 MB. You can download it again at any time.") },
            confirmButton = {
                IntentTextButton(onClick = {
                    confirms = false
                    model.uninstall()
                }) { Text("Remove", color = IntentScreen.error) }
            },
            dismissButton = {
                IntentTextButton(onClick = { confirms = false }) { Text("Cancel") }
            }
        )
    }
}

private const val PERCENT = 100
