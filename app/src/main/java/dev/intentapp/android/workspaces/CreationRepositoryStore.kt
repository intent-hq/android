package dev.intentapp.android.workspaces

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class CreationBranchChoices(val branches: List<String>, val defaultBranch: String)

class CreationRepositoryStore(private val operations: WorkspaceOperations) {
    private var projects = PickerCache<List<CreationRepository>>()
    private val branches = mutableMapOf<String, PickerCache<CreationBranchChoices>>()

    internal val cached get() = projects.value

    internal fun clear() {
        projects = PickerCache()
        branches.clear()
    }

    internal suspend fun repositories(query: String): List<CreationRepository> =
        if (query.isBlank()) {
            projects.load({ it.isNotEmpty() }) { fetch("") }
        } else {
            withContext(Dispatchers.IO) { fetch(query) }
        }

    internal fun cachedBranches(repository: CreationRepository) =
        branches[repository.fullName]?.value

    internal suspend fun loadBranches(
        repository: CreationRepository,
        query: String
    ): CreationBranchChoices = if (query.isBlank()) {
        branches.getOrPut(repository.fullName) { PickerCache() }
            .load({ it.branches.isNotEmpty() }) { branchChoices(repository, "") }
    } else {
        withContext(Dispatchers.IO) { branchChoices(repository, query) }
    }

    private fun fetch(query: String): List<CreationRepository> {
        val prefix = query.trim()
        val recent = runCatching { operations.request("repo.list").rows("repos") }
            .getOrDefault(emptyList())
            .mapNotNull(::recentRepository)
            .filter { prefix.isEmpty() || (it.isLocal && it.matches(prefix)) }
        val remote = runCatching {
            operations.request(
                if (prefix.isEmpty()) "github.repos.list" else "github.repos.search",
                buildJsonObject {
                    put("limit", REPOSITORY_PAGE_SIZE)
                    if (prefix.isNotEmpty()) put("query", repositoryQuery(query))
                }
            ).rows("repos").mapNotNull(::githubRepository)
        }
        // Repositories on the host stay usable without GitHub sign-in.
        val rows = if (recent.isEmpty()) remote.getOrThrow() else remote.getOrDefault(emptyList())
        return (recent + rows).distinctBy { it.fullName }
    }

    fun branches(repository: CreationRepository, query: String): List<String> =
        branchChoices(repository, query).branches

    fun branchChoices(repository: CreationRepository, query: String): CreationBranchChoices {
        if (repository.isLocal) return localBranchChoices(repository.path, query.trim())
        val params = buildJsonObject {
            put("owner", repository.owner)
            put("repo", repository.name)
            put("limit", BRANCH_PAGE_SIZE)
            if (query.isNotBlank()) put("prefix", query.trim())
        }
        val result = operations.request("github.branches.list", params)
        val branches = (result["branches"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }
        val default = repository.defaultBranch.ifBlank {
            runCatching {
                operations.request("github.repos.get", params).obj("repo").string("defaultBranch")
            }.getOrDefault("")
        }
        val choices = (
            listOf(default).filter {
                it.isNotBlank() &&
                    (query.isBlank() || it.startsWith(query))
            } +
                branches
            ).distinct()
        return CreationBranchChoices(choices, default)
    }

    private fun localBranchChoices(path: String, query: String): CreationBranchChoices {
        val result = operations.request(
            "git.getBranches",
            buildJsonObject {
                put("repoPath", path)
                put("includeRemote", false)
            }
        )
        val branches = (result["branches"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }
        val named =
            listOfNotNull(result.optional("defaultBranch"), result.optional("currentBranch"))
        val default = named.firstOrNull { it in branches }
        val ordered = (listOfNotNull(default) + branches).distinct()
        return CreationBranchChoices(
            ordered.filter { it.contains(query, ignoreCase = true) },
            default.orEmpty()
        )
    }

    fun checkDestination(path: String) {
        val result = operations.request(
            "host.directoryStatus",
            buildJsonObject {
                put("path", path)
            }
        )
        check(result["exists"] == JsonPrimitive(false)) {
            "This folder exists or could not be checked. Choose another name or retry."
        }
    }
}

@Suppress("ReturnCount") // Rows that are not usable folders are skipped.
private fun recentRepository(row: JsonObject): CreationRepository? {
    val path = row.optional("path") ?: return githubRepository(row)?.copy(recent = true)
    val normalized = path.replace('\\', '/')
    // Checkouts that Intent manages are not the user's own folders.
    if ("/.clones/" in normalized || "/.repo-cache/" in normalized) return null
    val name = row.optional("name") ?: normalized.trimEnd('/').substringAfterLast('/')
    if (name.isBlank()) return null
    return CreationRepository(
        row.optional("owner").orEmpty(),
        name,
        row.optional("defaultBranch").orEmpty(),
        recent = true,
        path = path
    )
}

private fun githubRepository(row: JsonObject): CreationRepository? {
    val owner = row.optional("owner")
    val name = row.optional("name")
    return if (owner == null || name == null) {
        null
    } else {
        CreationRepository(owner, name, row.optional("defaultBranch").orEmpty())
    }
}

private fun JsonObject.optional(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }

internal fun repositoryQuery(query: String): String {
    val value = query.trim()
    if ('/' !in value || ' ' in value) return value
    val owner = value.substringBefore('/')
    val name = value.substringAfter('/')
    return listOf(name, owner.takeIf { it.isNotEmpty() }?.let { "user:$it" }.orEmpty())
        .filter { it.isNotEmpty() }.joinToString(" ")
}

private const val REPOSITORY_PAGE_SIZE = 50
private const val BRANCH_PAGE_SIZE = 100

private class PickerCache<T : Any> {
    private val mutex = Mutex()
    private var loadedAt = TimeSource.Monotonic.markNow()
    var value: T? = null
        private set

    suspend fun load(nonempty: (T) -> Boolean, fetch: () -> T): T = mutex.withLock {
        val previous = value
        if (previous != null && loadedAt.elapsedNow() < CACHE_DURATION) return@withLock previous
        val result = withContext(Dispatchers.IO) { fetch() }
        value = result.takeIf(nonempty)
        loadedAt = TimeSource.Monotonic.markNow()
        result
    }
}

private val CACHE_DURATION = 60.seconds
