package dev.intentapp.android.navigation

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf

val LocalOpenWorkspaceAgent = staticCompositionLocalOf<((String, String) -> Unit)?> { null }

/** A note to open in its workspace, once: the page that shows it calls [consume]. */
class LinkedNote(val workspaceId: String, val noteId: String, val consume: () -> Unit)

val LocalLinkedNote = staticCompositionLocalOf<LinkedNote?> { null }

internal val LocalCancelPendingLink = staticCompositionLocalOf<() -> Unit> { {} }

/** Drops a link that is still being looked up once the user leaves [place]. */
@Composable
internal fun CancelPendingLinkOnLeave(place: Any?) {
    val cancel = LocalCancelPendingLink.current
    DisposableEffect(place) { onDispose { cancel() } }
}

internal fun Context.showUnavailableLink() =
    Toast.makeText(this, "This link is not available.", Toast.LENGTH_SHORT).show()

val LocalConnectionReady = staticCompositionLocalOf { true }

val LocalConnectionName = staticCompositionLocalOf { "Connected host" }
