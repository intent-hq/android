package dev.intentapp.android.files

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.intentapp.android.R
import dev.intentapp.android.attachments.MediaReference
import dev.intentapp.android.attachments.mediaMimeType
import dev.intentapp.android.design.IntentButton
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android has no Office renderer, so the file is handed to an app that does. */
@Composable
internal fun WorkspaceDocumentPreview(
    file: File,
    reference: MediaReference,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember(file) { mutableStateOf<String?>(null) }
    val send = { action: String ->
        error = null
        scope.launch {
            runCatching {
                val named = withContext(Dispatchers.IO) { namedDocument(file, reference) }
                context.sendDocument(named, reference, action)
            }.onFailure { error = "No app can open this file." }
        }
        Unit
    }
    Column(
        modifier.fillMaxWidth().padding(IntentScreen.pageInsets),
        verticalArrangement = Arrangement.spacedBy(
            IntentSpacing.content,
            Alignment.CenterVertically
        ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painterResource(R.drawable.ic_file),
            null,
            Modifier.size(48.dp),
            tint = IntentScreen.secondaryText
        )
        Text(
            documentName(reference),
            Modifier.padding(vertical = IntentSpacing.content),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        IntentButton(onClick = { send(Intent.ACTION_VIEW) }) { Text("Open") }
        IntentTextButton(onClick = { send(Intent.ACTION_SEND) }) { Text("Share") }
        error?.let { Text(it, color = IntentScreen.error) }
    }
}

private fun documentName(reference: MediaReference): String =
    (reference.path ?: reference.name).substringAfterLast('/')

/** The attachment cache stores files under a digest; other apps need the real name. */
private fun namedDocument(file: File, reference: MediaReference): File {
    val name = documentName(reference).ifBlank { file.name }
    if (file.name == name) return file
    val directory = File(file.parentFile, "${file.name}-named").apply { mkdirs() }
    val target = File(directory, name)
    if (target.length() != file.length()) file.copyTo(target, overwrite = true)
    return target
}

private fun Context.sendDocument(file: File, reference: MediaReference, action: String) {
    val uri = FileProvider.getUriForFile(this, "$packageName.attachments", file)
    val mime = mediaMimeType(reference)
    val intent = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (action == Intent.ACTION_SEND) {
        intent.setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
    } else {
        intent.setDataAndType(uri, mime)
    }
    startActivity(Intent.createChooser(intent, documentName(reference)))
}
