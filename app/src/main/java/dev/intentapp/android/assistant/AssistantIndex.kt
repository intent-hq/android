package dev.intentapp.android.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.lists.IndexControls
import dev.intentapp.android.lists.RefreshableList
import dev.intentapp.android.navigation.LauncherActions

@Composable
internal fun AssistantIndex(
    store: AssistantStore,
    launcher: LauncherActions,
    onOpen: () -> Unit,
    onDelete: (String) -> Unit
) {
    val state by store.state.collectAsState()
    var creating by remember(store) { mutableStateOf(false) }
    LaunchedEffect(creating, state) {
        if (creating && !store.state.value.busy) {
            creating = false
            val result = store.state.value
            if (result.selectedId != null && result.error == null) onOpen()
        }
    }
    val create: (() -> Unit)? = if (state.loaded && state.owner && !state.busy) {
        {
            creating = true
            store.create()
        }
    } else {
        null
    }
    Box(Modifier.fillMaxSize()) {
        Column {
            Text(
                "Assistant",
                Modifier.padding(horizontal = IntentSpacing.page, vertical = 56.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.headlineLarge
            )
            AssistantError(state, store::refresh)
            RefreshableList(state.loading, store::refresh) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 112.dp)
                ) {
                    if (state.threads.isEmpty() && state.loaded && state.error == null) {
                        item { Text("No Assistant conversations yet.", Modifier.padding(8.dp)) }
                    }
                    items(state.threads, key = { it.id }) { thread ->
                        AssistantHistoryRow(thread, state.copy(selectedId = null), {
                            store.select(it)
                            onOpen()
                        }, onDelete)
                    }
                }
            }
        }
        IndexControls(launcher.copy(onCreate = create), "New conversation")
    }
}
