package dev.intentapp.android.navigation

import androidx.compose.runtime.staticCompositionLocalOf

val LocalOpenWorkspaceAgent = staticCompositionLocalOf<((String, String) -> Unit)?> { null }

/** A note opened from another workspace. [selection] changes on every request. */
data class LinkedNote(val workspaceId: String, val noteId: String, val selection: Long)

val LocalLinkedNote = staticCompositionLocalOf<LinkedNote?> { null }

val LocalConnectionReady = staticCompositionLocalOf { true }

val LocalConnectionName = staticCompositionLocalOf { "Connected host" }
