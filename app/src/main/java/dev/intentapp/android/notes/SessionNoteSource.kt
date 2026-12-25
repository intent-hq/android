package dev.intentapp.android.notes

import dev.intent.core.protocol.models.NoteListResult
import dev.intent.core.protocol.models.NoteResult
import dev.intent.core.protocol.models.NoteTaskPage
import dev.intent.core.protocol.models.NoteTaskRow
import dev.intent.core.protocol.models.TaskUpdateNoteStatusParams
import dev.intent.core.protocol.models.TaskUpdateNoteStatusResult
import dev.intent.core.protocol.models.TaskUpdateParams
import dev.intent.core.protocol.models.TaskUpdateResult
import dev.intent.core.protocol.models.WireJson
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SubscriptionSpec
import dev.intentapp.android.comments.RpcCommentSession
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Suppress("TooManyFunctions") // One RPC for each NoteSource operation.
class SessionNoteSource(private val session: RpcSession) : NoteSource {
    fun comments(workspaceId: String, noteId: String) =
        RpcCommentSession(session, workspaceId, noteId)

    override fun note(workspaceId: String, noteId: String) = session.request(
        "note.get",
        params(workspaceId, noteId),
        NoteResult.serializer()
    ).thenApply {
        it.note
    }

    override fun tasks(workspaceId: String, noteId: String) =
        taskPages(params(workspaceId, noteId), emptyList(), null)

    /** Reads every page. Daemons without bounded reads answer the whole list as an array. */
    private fun taskPages(
        params: JsonObject,
        loaded: List<NoteTaskRow>,
        token: String?
    ): CompletableFuture<List<NoteTaskRow>> {
        val request = token?.let { JsonObject(params + ("nextToken" to JsonPrimitive(it))) }
        return session.request("note.listTasks", request ?: params).thenCompose { result ->
            val page = (result as? JsonArray)?.let { NoteTaskPage(decodeRows(it)) }
                ?: WireJson.decodeFromJsonElement(NoteTaskPage.serializer(), result)
            val rows = loaded.continuedBy(page.tasks)
            val next = page.nextToken?.takeUnless { it == token }
            if (next == null) {
                CompletableFuture.completedFuture(rows)
            } else {
                taskPages(params, rows, next)
            }
        }
    }

    private fun decodeRows(rows: JsonArray) =
        WireJson.decodeFromJsonElement(ListSerializer(NoteTaskRow.serializer()), rows)

    /** A row too long for one page resumes at the top of the next with the rest of its text. */
    private fun List<NoteTaskRow>.continuedBy(next: List<NoteTaskRow>): List<NoteTaskRow> {
        val cut = lastOrNull()?.takeIf { it.lineNumber == next.firstOrNull()?.lineNumber }
            ?: return this + next
        return dropLast(1) + cut.copy(text = cut.text + next.first().text) + next.drop(1)
    }

    override fun relatedNotes(workspaceId: String) = session.request(
        "note.list",
        buildJsonObject {
            put("workspaceId", workspaceId)
            put("projection", "slim")
        },
        NoteListResult.serializer()
    ).thenApply { it.notes }

    override fun updateLine(
        workspaceId: String,
        noteId: String,
        line: Int,
        status: String,
        expected: String?
    ) = session.request(
        "task.update",
        WireJson.encodeToJsonElement(
            TaskUpdateParams(workspaceId, noteId, line, status, expected)
        ).jsonObject,
        TaskUpdateResult.serializer()
    )

    override fun updateStatus(
        workspaceId: String,
        noteId: String,
        status: String,
        expectedVersion: Long
    ) = session.request(
        "task.updateNoteStatus",
        WireJson.encodeToJsonElement(
            TaskUpdateNoteStatusParams(workspaceId, noteId, status, expectedVersion)
        ).jsonObject,
        TaskUpdateNoteStatusResult.serializer()
    )

    override fun watch(
        workspaceId: String,
        onRefresh: () -> Unit,
        onEvent: (NoteEvent) -> Unit,
        onError: (Throwable) -> Unit
    ) = session.subscribe(
        SubscriptionSpec(
            "events.subscribe",
            buildJsonObject {
                put("workspaceId", workspaceId)
                put(
                    "eventTypes",
                    buildJsonArray {
                        add(JsonPrimitive("note:updated"))
                        add(JsonPrimitive("note:created"))
                        add(JsonPrimitive("note:deleted"))
                        add(JsonPrimitive("task:*"))
                    }
                )
            },
            notificationMethod = "events.event"
        ),
        onMessage = { payload ->
            val event = payload["event"]?.jsonObject ?: payload
            if (event["workspaceId"]?.jsonPrimitive?.content == workspaceId) {
                onEvent(
                    NoteEvent(
                        event["type"]?.jsonPrimitive?.content.orEmpty(),
                        event["data"]?.jsonObject?.get("noteId")?.jsonPrimitive?.content
                    )
                )
            }
        },
        onSubscribed = { onRefresh() },
        onError = onError
    )

    private fun params(workspaceId: String, noteId: String): JsonObject = buildJsonObject {
        put("workspaceId", workspaceId)
        put("noteId", noteId)
    }
}
