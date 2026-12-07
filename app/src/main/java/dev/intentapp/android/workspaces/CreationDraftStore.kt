package dev.intentapp.android.workspaces

import android.content.Context
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private connection-scoped draft, excluded from Android backup. */
class CreationDraftStore(context: Context, connectionScope: String) {
    private val key = MessageDigest.getInstance("SHA-256").digest(connectionScope.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val directory = File(context.noBackupFilesDir, "creation-drafts/$key").also {
        it.mkdirs()
    }
    private val file = File(directory, "draft.json")
    private val specialistFile = File(directory, "last-specialist.txt")
    private val agentFile = File(directory, "last-agent.json")
    private val json = Json { ignoreUnknownKeys = true }
    fun load(): WorkspaceDraft = runCatching {
        json.decodeFromString<WorkspaceDraft>(file.readText())
    }.getOrDefault(WorkspaceDraft())

    @Synchronized
    fun save(draft: WorkspaceDraft) {
        val temporary = File(directory, "draft.tmp")
        temporary.writeText(json.encodeToString(draft))
        check(temporary.renameTo(file)) { "Cannot save creation draft" }
    }

    fun loadLastSpecialist(): String? = runCatching {
        if (specialistFile.isFile) specialistFile.readText() else null
    }.getOrNull()

    @Synchronized
    fun saveLastSpecialist(specialistId: String) {
        val temporary = File(directory, "last-specialist.tmp")
        temporary.writeText(specialistId)
        check(temporary.renameTo(specialistFile)) { "Cannot save last specialist" }
    }

    fun loadLastAgent(): CreationAgentChoice? = runCatching {
        json.decodeFromString<CreationAgentChoice>(agentFile.readText())
    }.getOrNull()

    @Synchronized
    fun saveLastAgent(choice: CreationAgentChoice) {
        val temporary = File(directory, "last-agent.tmp")
        temporary.writeText(json.encodeToString(choice))
        check(temporary.renameTo(agentFile)) { "Cannot save last agent choice" }
    }
}
