package dev.intentapp.android.workspaces

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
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
        val recent = if (query.isBlank()) {
            runCatching { operations.request("repo.list").rows("repos") }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val result = operations.request(
            if (query.isBlank()) "github.repos.list" else "github.repos.search",
            buildJsonObject {
                put("limit", REPOSITORY_PAGE_SIZE)
                if (query.isNotBlank()) put("query", repositoryQuery(query))
            }
        ).rows("repos")
        return (
            recent.map {
                it to true
            } + result.map { it to false }
            ).mapNotNull { (row, isRecent) ->
            val owner = (row["owner"] as? JsonPrimitive)?.contentOrNull
            val name = (row["name"] as? JsonPrimitive)?.contentOrNull
            if (owner.isNullOrBlank() || name.isNullOrBlank()) {
                null
            } else {
                CreationRepository(
                    owner,
                    name,
                    (row["defaultBranch"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    recent = isRecent
                )
            }
        }.distinctBy { it.fullName }
    }

    fun branches(repository: CreationRepository, query: String): List<String> =
        branchChoices(repository, query).branches

    fun branchChoices(repository: CreationRepository, query: String): CreationBranchChoices {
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
