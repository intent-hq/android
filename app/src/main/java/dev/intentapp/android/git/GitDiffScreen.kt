package dev.intentapp.android.git

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.GitFileStatus
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.navigation.ChromeAction
import dev.intentapp.android.navigation.CompactAppBar

@Composable
fun GitDiffScreen(state: GitState, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().background(IntentScreen.canvas)) {
        CompactAppBar(
            state.selected?.path.orEmpty(),
            actions = listOf(ChromeAction("Refresh diff", run = onRetry))
        )
        LazyColumn(
            contentPadding = IntentScreen.pageInsets,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    if (state.selected?.staged == true) "Staged diff" else "Unstaged diff",
                    style = MaterialTheme.typography.labelMedium,
                    color = IntentScreen.secondaryText
                )
                if (state.diffLoading) CircularProgressIndicator()
                state.diffError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            val hunks = state.diffs.flatMap { it.hunks }
            if (!state.diffLoading && state.diffError == null && hunks.isEmpty()) {
                item {
                    Text(
                        "No text diff is available. The file can be binary, too large, untracked, or unchanged."
                    )
                }
            }
            hunks.forEach { hunk ->
                item { DiffHunk(hunk) }
            }
        }
    }
}

@Preview
@Composable
fun GitDiffPreview() {
    MaterialTheme {
        GitDiffScreen(GitState(selected = GitFileStatus("app.kt", "M", false), loading = false)) {}
    }
}
