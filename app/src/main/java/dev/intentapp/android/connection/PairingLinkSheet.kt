@file:Suppress("MagicNumber") // Matches the manual connection sheet tokens.

package dev.intentapp.android.connection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.LocalIntentDarkTheme

@Composable
internal fun PairingLinkSheet(
    busy: Boolean,
    externalError: String?,
    onLink: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var link by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var hideExternalError by remember(externalError) { mutableStateOf(false) }
    val shownError = errorMessage ?: externalError.takeUnless { hideExternalError }
    val canConnect = link.isNotBlank()

    fun submit() {
        val trimmed = link.trim()
        if (PairingPayload.parse(trimmed) == null) {
            errorMessage =
                "This isn\u2019t a valid pairing link. Copy it again from the desktop app."
        } else {
            errorMessage = null
            hideExternalError = false
            onLink(trimmed)
        }
    }

    ConnectionSheetFrame(
        title = "Pairing Link",
        subtitle = "Paste the intent://pair link from the desktop app",
        busy = busy,
        onDismiss = onDismiss
    ) {
        PairingLinkField(
            value = link,
            onValueChange = {
                link = it
                errorMessage = null
                hideExternalError = true
            },
            enabled = !busy,
            onDone = { if (canConnect && !busy) submit() }
        )
        shownError?.let { error ->
            Text(
                text = error,
                color = IntentScreen.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("manual.error")
            )
        }
        ManualSubmitButton(
            busy = busy,
            enabled = canConnect && !busy,
            onClick = ::submit
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun PairingLinkField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    onDone: () -> Unit
) {
    val textColor = IntentScreen.text
    val dark = LocalIntentDarkTheme.current
    val clipboard = LocalClipboardManager.current
    ManualFieldShell("Link", verticalPadding = 10.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = PairingOptionTitleStyle.copy(color = textColor),
                cursorBrush = SolidColor(textColor),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                modifier = Modifier.weight(1f).semantics { contentDescription = "Pairing link" },
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                text = "intent://pair?\u2026",
                                style = PairingOptionTitleStyle,
                                color = textColor.copy(alpha = 0.3f),
                                maxLines = 1
                            )
                        }
                        inner()
                    }
                }
            )
            if (value.isEmpty()) {
                IconButton(
                    onClick = { clipboard.getText()?.text?.trim()?.let(onValueChange) },
                    enabled = enabled,
                    modifier = Modifier.offset(x = 10.dp).size(44.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_connection_clipboard),
                        contentDescription = "Paste pairing link",
                        modifier = Modifier.size(24.dp),
                        tint = if (!enabled || dark) textColor.copy(alpha = 0.3f) else textColor
                    )
                }
            }
        }
    }
}
