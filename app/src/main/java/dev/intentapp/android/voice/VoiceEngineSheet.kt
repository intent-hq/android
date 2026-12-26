package dev.intentapp.android.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing

/** iOS VoiceEngineSheet: asked before anything downloads or records. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceEngineSheet(
    model: VoiceModelStore?,
    options: List<VoiceServerOption>,
    onChoose: (VoiceEngine) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = IntentScreen.canvas,
        contentColor = IntentScreen.text
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = IntentSpacing.page)
                .padding(bottom = IntentSpacing.page),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Choose a voice model",
                Modifier.padding(bottom = IntentSpacing.medium).semantics { heading() },
                style = MaterialTheme.typography.titleLarge
            )
            model?.let {
                val installed = it.state == VoiceModelState.Installed
                val detail = if (installed) "Nemotron" else "Nemotron, 660 MB download"
                OptionCard(VoiceEngine.OnDevice, detail, onChoose)
            }
            options.forEach { OptionCard(it.engine, it.model, onChoose) }
        }
    }
}

@Composable
private fun OptionCard(engine: VoiceEngine, detail: String?, onChoose: (VoiceEngine) -> Unit) {
    VoiceEngineRow(
        engine,
        detail,
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(IntentScreen.surface)
            .clickable(role = Role.Button) { onChoose(engine) }
    )
}

/** One model: its name, what it runs, and where the audio goes. [selected] is null in the sheet. */
@Composable
internal fun VoiceEngineRow(
    engine: VoiceEngine,
    detail: String?,
    modifier: Modifier = Modifier,
    selected: Boolean? = null
) {
    val device = engine == VoiceEngine.OnDevice
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = IntentSpacing.page, vertical = IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.page),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painterResource(if (device) R.drawable.ic_device else R.drawable.ic_connection_server),
            null,
            Modifier.size(24.dp),
            tint = IntentScreen.text
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)
        ) {
            Text(
                engine.title,
                style = MaterialTheme.typography.titleSmall,
                color = IntentScreen.text
            )
            listOfNotNull(detail, engine.destination).forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = IntentScreen.secondaryText
                )
            }
        }
        if (selected != null) {
            Icon(
                painterResource(R.drawable.ic_check),
                null,
                Modifier.size(24.dp).alpha(if (selected) 1f else 0f),
                tint = IntentScreen.text
            )
        }
    }
}
