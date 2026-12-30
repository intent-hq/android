package dev.intentapp.android.attachments

import dev.intent.core.protocol.media.MediaTicketSource
import dev.intentapp.android.files.WorkspacePreviewKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkspaceAssetTest {
    @Test
    fun decodesOnceAndIgnoresBackendHints() {
        assertEquals(
            WorkspaceAsset("linked-workspace", "chart #?.png"),
            noteMediaReference(
                "workspace-asset://linked-workspace/chart%20%23%3F.png?v=2&backend=other#hint",
                "Chart",
                true
            )?.asset
        )
        assertEquals(
            WorkspaceAsset("ws-1", "chart%2Epng"),
            noteMediaReference("WORKSPACE-ASSET://ws-1/chart%252Epng", "Chart", true)?.asset
        )
    }

    @Test
    fun rejectsMalformedAndRemoteAssets() {
        listOf(
            "workspace-asset:///picture.png", "workspace-asset://ws-1",
            "workspace-asset://ws-1/", "workspace-asset://ws-1//picture.png",
            "workspace-asset://ws-1/picture.png/", "workspace-asset://ws-1/folder/picture.png",
            "workspace-asset://ws-1/..", "workspace-asset://ws-1/%2E",
            "workspace-asset://ws-1/%2e%2e", "workspace-asset://ws-1/../picture.png",
            "workspace-asset://ws-1/folder%2Fpicture.png",
            "workspace-asset://ws-1/folder%5Cpicture.png",
            "workspace-asset://ws-1/%00.png", "workspace-asset://ws-1/%20",
            "workspace-asset://ws-1/%FF.png", "workspace-asset://ws-1/%0A.png",
            "workspace-asset://user@ws-1/picture.png", "workspace-asset://ws-1:80/picture.png",
            "https://example.com/picture.png", "file:///private/picture.png"
        ).forEach { assertNull(it, noteMediaReference(it, "Image", true)) }
    }

    @Test
    fun mapsSafeAssetsAndFilesToMediaTicketTargetsAndDetectsAssetVideos() {
        val assetRef = noteMediaReference("workspace-asset://linked/demo.mp4", "Demo", true)!!
        assertEquals(WorkspacePreviewKind.VIDEO, mediaPreviewKind(assetRef))
        assertEquals(
            "linked" to MediaTicketSource.Asset("demo.mp4"),
            assetRef.mediaTicketTarget("current")
        )

        val opaqueAssetRef = noteMediaReference("workspace-asset://linked/abc123", "Shot", true)!!
        assertEquals(WorkspacePreviewKind.IMAGE, mediaPreviewKind(opaqueAssetRef))
        assertEquals(
            "linked" to MediaTicketSource.Asset("abc123"),
            opaqueAssetRef.mediaTicketTarget("current")
        )

        val fileRef = noteMediaReference("intent://local/file/media/photo.png", "Photo", true)!!
        assertEquals(
            "current" to MediaTicketSource.File("media/photo.png"),
            fileRef.mediaTicketTarget("current")
        )

        val unsafeFile = MediaReference("Bad", true, path = "../escape.png")
        assertNull(unsafeFile.mediaTicketTarget("current"))

        val unsafeAsset = WorkspaceAsset("ws", "../bad.png")
        assertThrows(IllegalArgumentException::class.java) { unsafeAsset.toMediaTicketSource() }
    }
}
