package dev.intentapp.android.attachments

import androidx.compose.runtime.staticCompositionLocalOf
import dev.intentapp.android.files.WorkspacePreviewKind
import dev.intentapp.android.markdown.markdownRuns
import org.commonmark.node.Node

/** Images on the current screen in reading order, so the viewer can page between them. */
val LocalMediaGallery = staticCompositionLocalOf<List<MediaReference>> { emptyList() }

fun MediaReference.isGalleryImage(): Boolean = mediaPreviewKind(this) == WorkspacePreviewKind.IMAGE

fun markdownImages(document: Node): List<MediaReference> =
    markdownRuns(document).mapNotNull { it.media }.filter { it.isGalleryImage() }

/** The viewer's pages: the whole gallery when it contains the opened image, else that image. */
fun galleryPages(reference: MediaReference, gallery: List<MediaReference>): List<MediaReference> =
    gallery.distinct().takeIf { reference in it } ?: listOf(reference)
