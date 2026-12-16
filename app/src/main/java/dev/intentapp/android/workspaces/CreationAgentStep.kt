@file:Suppress("TooGenericExceptionCaught", "SwallowedException") // Show safe transport guidance.

package dev.intentapp.android.workspaces

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.agents.AgentModelChoice
import dev.intentapp.android.agents.NewAgentOptions
import dev.intentapp.android.agents.creationDefaultLabel
import dev.intentapp.android.agents.creationModel
import dev.intentapp.android.agents.defaultModel
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.attachments.PhotoAttachments
import dev.intentapp.android.attachments.PhotoPicker
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTextButton
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun CreationAgent(
    workflow: CreationWorkflow,
    photos: PhotoAttachmentStore?,
    enabled: Boolean,
    onReady: (Boolean) -> Unit
) {
    val draft by workflow.draft.collectAsState()
    var options by remember { mutableStateOf<NewAgentOptions?>(null) }
    var models by remember { mutableStateOf(emptyList<AgentModelChoice>()) }
    var retry by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var modelsLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var modelError by remember { mutableStateOf<String?>(null) }
    val revision = providerRevision(workflow.options.operations)
    LaunchedEffect(workflow, retry, revision) {
        loading = true
        error = null
        try {
            val loaded = withContext(Dispatchers.IO) { workflow.options.load() }
            options = loaded
            if (workflow.draft.value.submitted == null) {
                workflow.update(
                    workflow.resolveAgent(loaded).copy(
                        specialist = workflow.resolveSpecialist(loaded.specialists)
                    )
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error =
                "Agent choices could not load. Check provider sign-in on the host, then retry."
        } finally {
            if (isActive) loading = false
        }
    }
    LaunchedEffect(draft.provider, retry, revision) {
        models = emptyList()
        modelsLoading = true
        modelError = null
        val provider = draft.provider
        try {
            if (provider.isNotBlank()) {
                models = withContext(Dispatchers.IO) { workflow.options.models(provider) }
            }
            val current = workflow.draft.value
            if (current.submitted == null && current.provider == provider) {
                val model = models.firstOrNull { it.id == current.model }
                val reasoning = current.reasoning.takeIf {
                    current.model.isBlank() || it in model?.effortLevels.orEmpty()
                }
                if (model?.id.orEmpty() != current.model ||
                    reasoning.orEmpty() != current.reasoning
                ) {
                    workflow.update(
                        current.copy(model = model?.id.orEmpty(), reasoning = reasoning.orEmpty())
                    )
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            modelError = "Models could not load. Retry to use this provider."
        } finally {
            // A blocking request outlives cancellation; only the current load may end loading.
            if (isActive) modelsLoading = false
        }
    }
    val additions = photos?.state?.collectAsState()?.value
    val newMedia = additions?.photos.orEmpty().filter { it.placed != null }.map { photo ->
        val description = requireNotNull(photo.description)
        CreationMedia(
            photo.key,
            requireNotNull(photo.file).path,
            description.name,
            description.mimeType,
            description.image
        )
    }
    var liveKeys by remember(photos) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(additions) {
        if (workflow.draft.value.submitted == null) {
            val activeKeys = additions?.photos.orEmpty().map { it.key }.toSet()
            val removed = liveKeys - activeKeys
            val current = workflow.draft.value
            val persisted = (
                current.media.filterNot {
                    it.key in removed
                } + newMedia
                ).distinctBy { it.key }
            if (persisted != current.media) workflow.update(current.copy(media = persisted))
            liveKeys = activeKeys
        }
    }
    val providerModels = models.filter { it.provider == draft.provider }
    val specialist = options?.specialists.orEmpty().firstOrNull { it.id == draft.specialist }
    val default = providerModels.defaultModel(draft.provider, specialist)
    val showDefault = default != null || providerModels.isEmpty()
    val selectedModel = providerModels.creationModel(draft.provider, draft.model, specialist)
    val efforts = selectedModel?.effortLevels.orEmpty()
    val providers = options?.providers.orEmpty()
    val saved = draft.media.filter { item -> newMedia.none { it.key == item.key } }
    Column {
        CreationPromptCard(draft.prompt, { workflow.update(draft.copy(prompt = it)) }, enabled) {
            saved.forEach { media ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        media.name,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis
                    )
                    if (enabled) {
                        IconButton(onClick = {
                            workflow.update(
                                draft.copy(media = draft.media.filterNot { it.key == media.key })
                            )
                            File(media.path).delete()
                        }) {
                            Icon(
                                painterResource(R.drawable.intent_close),
                                "Remove ${media.name}",
                                Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
            if (photos != null && enabled) {
                PhotoAttachments(photos)
                PhotoPicker(photos, Modifier.offset(x = (-12).dp))
            }
        }
        CreationSourceCard(draft, enabled, Modifier.padding(top = 8.dp)) {
            workflow.update(draft.back())
        }
        Column(
            Modifier.padding(top = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.padding(bottom = 12.dp)) { CreationSectionLabel("Agent") }
            CreationOptionField(
                "Specialist",
                listOf(CreationMenuChoice("", "None")) +
                    options?.specialists.orEmpty().map { CreationMenuChoice(it.id, it.name) },
                draft.specialist,
                enabled && !loading
            ) { workflow.selectSpecialist(it) }
            if (!loading && error == null && providers.none { it.selectable }) {
                Text("No providers are signed in", style = MaterialTheme.typography.labelMedium)
                Text(
                    "Set up a provider in the Intent desktop app, then come back and try again.",
                    style = MaterialTheme.typography.bodyMedium
                )
            } else if (providers.isNotEmpty()) {
                CreationOptionField(
                    "Provider",
                    providers.map { CreationMenuChoice(it.id, it.label, it.selectable) },
                    draft.provider,
                    enabled
                ) { if (it != draft.provider) workflow.selectAgent(it) }
                CreationOptionField(
                    "Model",
                    listOfNotNull(
                        CreationMenuChoice("", default.creationDefaultLabel()).takeIf {
                            showDefault
                        }
                    ) + providerModels.map { CreationMenuChoice(it.id, it.name) },
                    if (showDefault) draft.model else selectedModel?.id.orEmpty(),
                    enabled && !modelsLoading
                ) { id ->
                    val levels = providerModels.creationModel(
                        draft.provider,
                        id,
                        specialist
                    )?.effortLevels.orEmpty()
                    workflow.selectAgent(
                        draft.provider,
                        id,
                        draft.reasoning.takeIf { it in levels }.orEmpty()
                    )
                }
                CreationOptionField(
                    "Reasoning",
                    listOf(CreationMenuChoice("", "Auto")) +
                        efforts.map { CreationMenuChoice(it, it) },
                    draft.reasoning,
                    enabled && !modelsLoading
                ) { workflow.selectAgent(draft.provider, draft.model, it) }
            }
            if (loading || modelsLoading) {
                Text(
                    "Loading agent choices…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = IntentScreen.secondaryText
                )
            }
            (error ?: modelError)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
                IntentTextButton(onClick = {
                    retry++
                }, enabled = enabled && !loading && !modelsLoading) { Text("Retry") }
            }
        }
    }
    val ready =
        !loading &&
            !modelsLoading &&
            error == null &&
            (modelError == null || draft.model.isBlank()) &&
            options?.providers.orEmpty().any { it.id == draft.provider && it.selectable }
    androidx.compose.runtime.SideEffect { onReady(enabled && ready && additions?.ready != false) }
}
