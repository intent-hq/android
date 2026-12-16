package dev.intentapp.android.agents

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.intentapp.android.design.AgentAvatar
import dev.intentapp.android.design.IntentButton as Button
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.design.intentPageInsets
import dev.intentapp.android.navigation.CompactAppBar
import dev.intentapp.android.navigation.LocalChromeActions
import dev.intentapp.android.workspaces.providerRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class NewAgentForm {
    var draft by mutableStateOf(NewAgentDraft())
    var nameEdited by mutableStateOf(false)
    var providerStep by mutableStateOf(false)
    var options by mutableStateOf<NewAgentOptions?>(null)
    var models by mutableStateOf(emptyList<AgentModelChoice>())
    var loading by mutableStateOf(true)
    var loadingModels by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var modelError by mutableStateOf<String?>(null)
    var retry by mutableStateOf(0)
    var modelRetry by mutableStateOf(0)

    // Failed mutations stay visible and never retry automatically.
    @Suppress("TooGenericExceptionCaught")
    suspend fun create(
        store: NewAgentOptionsStore,
        workspaceId: String,
        onCreated: (String) -> Unit
    ) {
        if (busy) return
        busy = true
        error = null
        try {
            val id = withContext(Dispatchers.IO) {
                store.create(workspaceId, draft, requireNotNull(options), models)
            }
            onCreated(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Creation was not confirmed. Check the agent list before retrying."
        } finally {
            busy = false
        }
    }

    fun selectSpecialist(id: String) {
        val specialist = options?.specialists?.firstOrNull { it.id == id } ?: return
        draft = draft.copy(specialist = id, name = if (nameEdited) draft.name else specialist.name)
    }

    fun selectProvider(id: String) {
        if (id == draft.provider) return
        models = emptyList()
        loadingModels = true
        draft = draft.copy(provider = id, model = "", reasoning = "")
    }
}

// One form owns its single creation request.
@Suppress("LongMethod")
@Composable
fun NewAgentScreen(
    store: NewAgentOptionsStore,
    workspaceId: String,
    onBack: () -> Unit,
    onCreated: (String) -> Unit
) {
    val form = remember(store, workspaceId) { NewAgentForm() }
    val scope = rememberCoroutineScope()
    LoadNewAgentOptions(store, form)
    val back = {
        if (!form.busy) {
            if (form.providerStep) form.providerStep = false else onBack()
        }
    }
    BackHandler { back() }
    CompositionLocalProvider(LocalChromeActions provides emptyList()) {
        Surface(
            Modifier.fillMaxSize(),
            color = IntentScreen.canvas,
            contentColor = IntentScreen.text
        ) {
            Column(Modifier.fillMaxSize().imePadding()) {
                CompactAppBar(
                    if (form.providerStep) "Provider & Model" else "New agent",
                    if (form.busy) null else back
                )
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .intentPageInsets(),
                    verticalArrangement = Arrangement.spacedBy(IntentScreen.sectionSpacing)
                ) {
                    when {
                        form.loading -> LoadingRow("Loading specialists…")
                        form.options == null -> TextButton(onClick = {
                            form.retry++
                        }) { Text("Retry choices") }
                        form.providerStep -> ProviderStep(form)
                        else -> SpecialistStep(form)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().intentPageInsets(),
                    verticalArrangement = Arrangement.spacedBy(IntentSpacing.medium)
                ) {
                    form.error?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = IntentScreen.error
                        )
                    }
                    Button(
                        onClick = {
                            if (!form.providerStep) {
                                form.providerStep = true
                            } else {
                                scope.launch { form.create(store, workspaceId, onCreated) }
                            }
                        },
                        enabled = canContinue(form),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (form.busy) {
                                "Creating…"
                            } else if (form.providerStep) {
                                "Create agent"
                            } else {
                                "Next"
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun canContinue(form: NewAgentForm): Boolean = !form.busy &&
    !form.loading &&
    form.options?.specialists?.any { it.id == form.draft.specialist } == true &&
    (
        !form.providerStep ||
            (
                !form.loadingModels &&
                    form.options?.providers?.any {
                        it.id == form.draft.provider && it.selectable
                    } == true
                )
        )

@Suppress("TooGenericExceptionCaught") // Show recovery guidance for failed host reads.
@Composable
private fun LoadNewAgentOptions(store: NewAgentOptionsStore, form: NewAgentForm) {
    val revision = providerRevision(store.operations)
    LaunchedEffect(store, form.retry, revision) {
        form.loading = true
        form.options = null
        form.models = emptyList()
        form.error = null
        try {
            val options = withContext(Dispatchers.IO) { store.load() }
            form.options = options
            val specialist =
                options.specialists.firstOrNull { it.id == form.draft.specialist }
                    ?: options.defaultSpecialist
            specialist?.let { form.selectSpecialist(it.id) }
            val provider =
                options.providers.firstOrNull { it.id == form.draft.provider && it.selectable }
                    ?: options.defaultProvider
            form.draft =
                if (provider?.id == form.draft.provider) {
                    form.draft
                } else {
                    form.draft.copy(provider = provider?.id.orEmpty(), model = "", reasoning = "")
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            form.error =
                "Choices could not load from this host. Retry or check the host connection."
        } finally {
            form.loading = false
        }
    }
    LaunchedEffect(store, form.draft.provider, form.options, form.modelRetry, revision) {
        form.models = emptyList()
        form.modelError = null
        val provider = form.draft.provider
        if (form.options == null || provider.isEmpty()) return@LaunchedEffect
        form.loadingModels = true
        try {
            form.models = withContext(Dispatchers.IO) { store.models(provider) }
            if (form.draft.model.isNotEmpty() && form.models.none { it.id == form.draft.model }) {
                form.draft = form.draft.copy(model = "", reasoning = "")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            form.modelError = "Models could not load. Use the host default or retry."
        } finally {
            form.loadingModels = false
        }
    }
}

@Composable
private fun SpecialistStep(form: NewAgentForm) {
    AgentFormSection("Name") {
        AgentNameField(
            value = form.draft.name,
            onValueChange = {
                form.nameEdited = true
                form.draft = form.draft.copy(name = it)
            },
            enabled = !form.busy
        )
    }
    AgentFormSection("Specialist") {
        val specialists = form.options?.specialists.orEmpty()
        if (specialists.isEmpty()) {
            AgentCardMessage("No specialists are available on this host.")
        }
        specialists.forEachIndexed { index, specialist ->
            AgentCreationChoice(
                label = specialist.name,
                selected = specialist.id == form.draft.specialist,
                enabled = !form.busy,
                subtitle = specialist.description,
                leading = {
                    AgentAvatar(
                        agentId = specialist.id,
                        specialist = specialist.id,
                        icon = specialist.icon,
                        size = SpecialistAvatarSize
                    )
                },
                showsDivider = index < specialists.lastIndex
            ) {
                form.selectSpecialist(specialist.id)
            }
        }
    }
}

@Composable
private fun ProviderStep(form: NewAgentForm) {
    val providers = form.options?.providers.orEmpty()
    AgentFormSection("Provider") {
        if (providers.none { it.selectable }) {
            AgentCardMessage(
                "Enable and sign in to a provider in the Intent desktop app, then retry."
            )
        }
        providers.forEachIndexed { index, provider ->
            AgentCreationChoice(
                label = provider.label,
                selected = provider.id == form.draft.provider,
                enabled = !form.busy && provider.selectable,
                showsDivider = index < providers.lastIndex
            ) {
                form.selectProvider(provider.id)
            }
        }
    }
    TextButton(onClick = { form.retry++ }, enabled = !form.busy) { Text("Reload providers") }
    if (form.draft.provider.isNotEmpty()) ModelStep(form)
}

@Composable
private fun ModelStep(form: NewAgentForm) {
    val specialist = form.options?.specialists?.firstOrNull { it.id == form.draft.specialist }
    val default = form.models.defaultModel(form.draft.provider, specialist)
    val selected = form.models.creationModel(form.draft.provider, form.draft.model, specialist)
    AgentFormSection("Model") {
        when {
            form.loadingModels -> LoadingRow("Loading models…")
            form.models.isEmpty() && form.modelError == null ->
                AgentCardMessage("The host default model will be used.")
            else -> {
                if (default != null || form.models.isEmpty()) {
                    AgentCreationChoice(
                        label = default.creationDefaultLabel(),
                        selected = form.draft.model.isEmpty(),
                        enabled = !form.busy,
                        showsDivider = form.models.isNotEmpty()
                    ) {
                        form.draft = form.draft.copy(model = "", reasoning = "")
                    }
                }
                form.models.forEachIndexed { index, model ->
                    AgentCreationChoice(
                        label = model.name,
                        selected =
                        model.id == if (default == null) selected?.id else form.draft.model,
                        enabled = !form.busy,
                        showsDivider = index < form.models.lastIndex
                    ) {
                        form.draft = form.draft.copy(model = model.id, reasoning = "")
                    }
                }
                form.modelError?.let {
                    AgentCardMessage(it, isError = true)
                    TextButton(
                        onClick = { form.modelRetry++ },
                        enabled = !form.busy,
                        modifier = Modifier.padding(horizontal = IntentSpacing.medium)
                    ) { Text("Retry models") }
                }
            }
        }
    }
    val levels = selected?.effortLevels.orEmpty()
    if (levels.isNotEmpty() && !form.loadingModels) {
        val options = listOf("") + levels
        AgentFormSection("Reasoning") {
            options.forEachIndexed { index, level ->
                AgentCreationChoice(
                    label = level.ifEmpty { "Auto" },
                    selected = level == form.draft.reasoning,
                    enabled = !form.busy,
                    showsDivider = index < options.lastIndex
                ) {
                    form.draft = form.draft.copy(reasoning = level)
                }
            }
        }
    }
}

@Composable
private fun LoadingRow(label: String) {
    Row(
        Modifier.padding(horizontal = LoadingHorizontalPadding, vertical = LoadingVerticalPadding),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.row),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(LoadingSpinnerSize), strokeWidth = 2.dp)
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText
        )
    }
}

private val SpecialistAvatarSize = 36.dp
private val LoadingHorizontalPadding = 20.dp
private val LoadingVerticalPadding = 14.dp
private val LoadingSpinnerSize = 18.dp
