@file:Suppress("TooGenericExceptionCaught", "SwallowedException") // Show safe transport guidance.

package dev.intentapp.android.workspaces

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.errors.userMessage
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentButton
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("LongMethod") // Repository search and Recent/More sections share one selection state.
@Composable
internal fun CreationRepositories(
    workflow: CreationWorkflow,
    enabled: Boolean,
    scroll: ScrollState,
    picker: CreationSearch
) {
    val draft by workflow.draft.collectAsState()
    val query = picker.query
    var retry by remember { mutableStateOf(0) }
    val focus = LocalFocusManager.current
    val store = workflow.repositories
    val search = query.trim()
    var rows by remember(store, search) {
        mutableStateOf(if (search.isEmpty()) store.cached else null)
    }
    var error by remember(store, search) { mutableStateOf<String?>(null) }
    LaunchedEffect(store, search, retry) {
        error = null
        if (search.isNotEmpty()) {
            delay(CREATION_SEARCH_DELAY)
            scroll.scrollTo(0)
        }
        try {
            rows = store.repositories(search)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = "Repositories could not load. Check GitHub sign-in on the host, then retry."
        }
    }
    CreationHeading("Select Project") {
        CreationIconAction(R.drawable.ic_add, "New repository", enabled) {
            workflow.update(draft.copy(step = CreationStep.NEW_REPOSITORY, newRepository = true))
        }
        CreationIconAction(R.drawable.ic_search, "Search repositories") { picker.active = true }
    }
    if (rows == null && error == null) {
        Text("Loading repositories…", color = IntentScreen.secondaryText)
    }
    error?.let {
        Text(it, color = IntentScreen.error)
        IntentButton(onClick = { retry++ }) { Text("Retry repositories") }
    }
    val selected = draft.repository?.takeIf { search.isEmpty() && !draft.newRepository }
    if (error == null && rows?.isEmpty() == true && selected == null) {
        Text(
            if (query.isBlank()) {
                "No repositories available. Create one with + or check GitHub sign-in on the host."
            } else {
                "No repositories match your search. Try another name or owner/repository."
            },
            color = IntentScreen.secondaryText
        )
    }
    RepositorySections(rows.orEmpty().pin(selected), draft.repository?.fullName, enabled) {
        focus.clearFocus()
        workflow.update(draft.select(it))
    }
}

private fun List<CreationRepository>.pin(selected: CreationRepository?): List<CreationRepository> {
    if (selected == null) return this
    val current = firstOrNull { it.fullName == selected.fullName } ?: selected
    return listOf(current.copy(recent = true)) + filterNot { it.fullName == selected.fullName }
}

/** iOS GitHubRepoPickerView: Recent and More sections of repository rows. */
@Composable
private fun RepositorySections(
    rows: List<CreationRepository>,
    selectedName: String?,
    enabled: Boolean,
    onSelect: (CreationRepository) -> Unit
) {
    listOf("Recent" to rows.filter { it.recent }, "More" to rows.filterNot { it.recent })
        .filter { it.second.isNotEmpty() }
        .forEach { (title, repositories) ->
            Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.page)) {
                CreationSectionLabel(title)
                Column {
                    repositories.forEachIndexed { index, repo ->
                        val selected = selectedName == repo.fullName
                        val next = repositories.getOrNull(index + 1)
                        CreationChoiceRow(
                            title = repo.name,
                            subtitle = repo.fullName,
                            selected = selected,
                            showsDivider =
                            next != null && !selected && selectedName != next.fullName,
                            enabled = enabled,
                            leading = {
                                Icon(
                                    painterResource(
                                        if (repo.isLocal) {
                                            R.drawable.ic_folder
                                        } else {
                                            R.drawable.ic_github
                                        }
                                    ),
                                    null,
                                    Modifier.size(24.dp),
                                    tint = IntentScreen.secondaryText
                                )
                            }
                        ) { onSelect(repo) }
                    }
                }
            }
        }
}

// Branch search, default badge, and selection share one load.
@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun CreationBranches(
    workflow: CreationWorkflow,
    enabled: Boolean,
    picker: CreationSearch,
    setNext: (CreationNext?) -> Unit
) {
    val draft by workflow.draft.collectAsState()
    val repository = draft.repository ?: return
    val query = picker.query
    var retry by remember { mutableStateOf(0) }
    val store = workflow.repositories
    val search = query.trim()
    var choices by remember(store, repository, search) {
        mutableStateOf(if (search.isEmpty()) store.cachedBranches(repository) else null)
    }
    var error by remember(store, repository, search) { mutableStateOf<String?>(null) }
    LaunchedEffect(store, repository, search, retry) {
        error = null
        if (search.isNotEmpty()) delay(CREATION_SEARCH_DELAY)
        try {
            val result = store.loadBranches(repository, search)
            choices = result
            val current = workflow.draft.value
            if (search.isEmpty() && current.baseRef !in result.branches) {
                workflow.update(current.copy(baseRef = result.branches.firstOrNull().orEmpty()))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = "Branches could not load. Retry."
        }
    }
    val rows = choices?.branches.orEmpty()
    val loading = choices == null && error == null
    SideEffect {
        setNext(
            CreationNext(
                "Next",
                enabled && choices != null && draft.baseRef.isNotBlank()
            ) {
                workflow.update(draft.copy(step = CreationStep.AGENT))
            }
        )
    }
    CreationHeading("Select Branch") {
        CreationIconAction(R.drawable.ic_search, "Search branches") { picker.active = true }
    }
    CreationSourceSummary(draft)
    if (loading) Text("Loading branches…", color = IntentScreen.secondaryText)
    error?.let {
        Text(it, color = IntentScreen.error)
        IntentButton(onClick = { retry++ }) { Text("Retry branches") }
    }
    Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.page)) {
        CreationSectionLabel("Branches")
        if (!loading && error == null && rows.isEmpty()) {
            Text(
                if (query.isBlank()) {
                    "This repository has no branches. Push an initial commit on the host, then reopen this step."
                } else {
                    "No branches match your search. Try a different branch name."
                },
                color = IntentScreen.secondaryText
            )
        }
        if (rows.isNotEmpty()) {
            Column {
                rows.forEachIndexed { index, branch ->
                    val selected = draft.baseRef == branch
                    val next = rows.getOrNull(index + 1)
                    CreationChoiceRow(
                        title = branch,
                        selected = selected,
                        showsDivider = next != null && !selected && draft.baseRef != next,
                        enabled = enabled,
                        trailing = if (branch == choices?.defaultBranch) {
                            { DefaultBranchBadge() }
                        } else {
                            null
                        }
                    ) {
                        picker.close()
                        workflow.update(draft.copy(baseRef = branch))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultBranchBadge() {
    Text(
        "Default",
        Modifier
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .padding(horizontal = IntentSpacing.medium, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall,
        color = IntentScreen.secondaryText
    )
}

@Suppress("LongMethod") // Name, folder, preview and the async destination check.
@Composable
internal fun CreationNewRepository(
    workflow: CreationWorkflow,
    enabled: Boolean,
    setNext: (CreationNext?) -> Unit
) {
    val draft by workflow.draft.collectAsState()
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val path = newRepositoryPath(draft.repositoryName, draft.parentPath)
    CreationHeading("New Repository")
    Text(
        "Create a Git repository on your connected computer. You can publish it to GitHub later.",
        color = IntentScreen.secondaryText
    )
    IntentTextField(draft.repositoryName, {
        workflow.update(draft.copy(repositoryName = it))
        error =
            null
    }, label = { Text("Repository name") }, enabled = enabled && !checking)
    IntentTextField(
        draft.parentPath,
        {
            workflow.update(draft.copy(parentPath = it))
            error = null
        },
        label = { Text("Parent folder") },
        enabled =
        enabled && !checking
    )
    Text(path ?: "Enter a valid name and a folder starting with / or ~/.")
    error?.let { Text(it) }
    SideEffect {
        setNext(
            CreationNext(
                if (checking) "Checking…" else "Next",
                enabled && !checking && path != null
            ) {
                checking = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            workflow.repositories.checkDestination(requireNotNull(path))
                        }
                        workflow.update(
                            draft.copy(
                                repositoryPath = requireNotNull(path),
                                baseRef = "",
                                step = CreationStep.AGENT
                            )
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error =
                            failure.userMessage("Could not check folder. Retry.")
                    } finally {
                        checking = false
                    }
                }
            }
        )
    }
}

private const val CREATION_SEARCH_DELAY = 250L

@Composable
internal fun CreationSourceSummary(draft: WorkspaceDraft) {
    Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.page)) {
        CreationSectionLabel("Source")
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(IntentScreen.surface)
                .padding(IntentSpacing.page),
            horizontalArrangement = Arrangement.spacedBy(IntentSpacing.page)
        ) {
            val folder = draft.newRepository || draft.repository?.isLocal == true
            Text(if (folder) "Folder" else "Repository")
            Text(
                if (draft.newRepository) {
                    draft.repositoryPath
                } else {
                    draft.repository?.fullName.orEmpty()
                },
                Modifier.weight(1f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis
            )
        }
    }
}
