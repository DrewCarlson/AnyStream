/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.client.api

import anystream.client.SessionDataStore
import anystream.client.json
import anystream.client.readJson
import anystream.models.api.Notification
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.NotModified
import io.ktor.http.etag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val LIBRARIES_PATH = "/api/library"
internal const val COLLECTIONS_PATH = "/api/collections"
internal const val PLAYLISTS_PATH = "/api/playlists"
internal const val MUSIC_PLAYLISTS_PATH = "/api/music/playlists"
internal const val HOME_PATH = "/api/home"
internal const val SETTING_PAGES_PATH = "/api/settings/pages"
internal const val SETTING_VALUES_PATH = "/api/settings/values"

/** What was stored for which owner. */
private const val INDEX_KEY = "CACHED_REQUESTS"
private const val VALUE_KEY = "CACHED:"

/** Answers are used without asking the server again for this time. */
private val FRESH_TIME = 30.seconds

/** Browsers have little space, and all of it has to be read at the start. */
private const val MAX_STORED_LENGTH = 200_000

/** Whose answers they are. Each profile is a user of its own. */
internal data class CacheOwner(
    val userId: String?,
    val serverUrl: String?,
    /** Only while the user isn't known. */
    val token: String?,
) {
    /** Null when nothing may be stored. */
    val storedId: String? get() = userId?.let { "$it@$serverUrl" }
}

@Serializable
private data class StoredIndex(
    val owner: String,
    val keys: Set<String>,
)

@Serializable
private class StoredValue<T>(
    val owner: String,
    /** Some platforms shorten or change the keys. */
    val key: String,
    val value: T,
)

/**
 * Small answers that many screens need, so each of them shows the last one at once and asks the server only when it is old
 * or something has changed. Nobody ever gets the answers of another user or server.
 */
class RequestCache internal constructor(
    internal val core: AnyStreamApiCore,
    private val dataStore: SessionDataStore,
    internal val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val requests = MutableStateFlow<Map<String, CachedRequest<*>>>(emptyMap())
    private val storage = Mutex()

    internal val owner: CacheOwner
        get() {
            val userId = core.sessionManager.fetchUser()?.id
            return CacheOwner(userId?.value, core.serverUrl, if (userId == null) core.sessionManager.fetchToken() else null)
        }

    internal val owners: Flow<CacheOwner> =
        combine(core.serverUrlFlow, core.sessionManager.userFlow, core.sessionManager.tokenFlow) { _, _, _ -> owner }
            .distinctUntilChanged()

    init {
        core.scope.launch {
            owners.collect {
                requests.value.values.forEach { it.forgetOthers() }
                storage.withLock { removeOthers() }
            }
        }
    }

    /** @param isStored whether it is also shown at once after the next start. */
    internal inline fun <reified T : Any> request(
        path: String,
        key: String = path,
        isStored: Boolean = false,
        noinline parameters: HttpRequestBuilder.() -> Unit = {},
    ): CachedRequest<T> =
        findOrAdd(key) {
            CachedRequest(
                cache = this,
                key = key,
                serializer = if (isStored) serializer<T>() else null,
                send = { etag ->
                    core.http.get(path) {
                        parameters()
                        if (etag != null) header(HttpHeaders.IfNoneMatch, etag)
                    }
                },
                read = { it.bodyOrThrow() },
            )
        }

    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> findOrAdd(
        key: String,
        create: () -> CachedRequest<T>,
    ): CachedRequest<T> {
        requests.value[key]?.let { return it as CachedRequest<T> }
        val new = create()
        requests.update { if (key in it) it else it + (key to new) }
        return requests.value.getValue(key) as CachedRequest<T>
    }

    /** The answers of all paths that start with one of [prefixes] may have changed. */
    internal fun invalidate(vararg prefixes: String) {
        requests.value.forEach { (key, request) -> if (prefixes.any(key::startsWith)) request.invalidate() }
    }

    /** Runs a change of the user, which can also have reached the server when it fails. */
    internal inline fun <T> changing(
        vararg prefixes: String,
        change: () -> T,
    ): T =
        try {
            change()
        } finally {
            invalidate(*prefixes)
        }

    /** Changes of others and of the server itself. */
    internal fun follow(notifications: Flow<Notification>) {
        core.scope.launch {
            notifications.collect { notification ->
                when (notification) {
                    // Everything could have changed while there was no connection.
                    is Notification.SessionReady, is Notification.ResyncRequired -> invalidate("")

                    is Notification.MediaChanged -> invalidate("$LIBRARIES_PATH/${notification.libraryId.value}/", COLLECTIONS_PATH)

                    is Notification.PlaylistChanged -> invalidate(PLAYLISTS_PATH, MUSIC_PLAYLISTS_PATH)

                    is Notification.SettingsChanged -> invalidate(SETTING_VALUES_PATH)

                    else -> Unit
                }
            }
        }
    }

    internal fun <T : Any> readStored(
        key: String,
        serializer: KSerializer<T>,
        owner: CacheOwner,
    ): T? {
        val ownerId = owner.storedId ?: return null
        return runCatching {
            dataStore
                .read(VALUE_KEY + key)
                ?.let { json.decodeFromString(StoredValue.serializer(serializer), it) }
                ?.takeIf { it.owner == ownerId && it.key == key }
                ?.value
        }.getOrNull()
    }

    /** @param value null removes it. */
    internal suspend fun <T : Any> store(
        key: String,
        serializer: KSerializer<T>,
        owner: CacheOwner,
        value: T?,
    ) = storage.withLock {
        val ownerId = owner.storedId
        if (ownerId == null || owner != this.owner) return@withLock
        removeOthers()
        val text = value?.let { json.encodeToString(StoredValue.serializer(serializer), StoredValue(ownerId, key, it)) }
        if (text == null || text.length > MAX_STORED_LENGTH) {
            dataStore.remove(VALUE_KEY + key)
            return@withLock
        }
        try {
            val keys = dataStore.readJson<StoredIndex>(INDEX_KEY)?.keys.orEmpty()
            if (key !in keys) dataStore.write(INDEX_KEY, json.encodeToString(StoredIndex(ownerId, keys + key)))
            dataStore.write(VALUE_KEY + key, text)
        } catch (_: Throwable) {
            // There is no space left, the next start just has to wait for the server.
            dataStore.remove(VALUE_KEY + key)
        }
    }

    private fun removeOthers() {
        val index = dataStore.readJson<StoredIndex>(INDEX_KEY) ?: return
        if (index.owner == owner.storedId) return
        index.keys.forEach { dataStore.remove(VALUE_KEY + it) }
        dataStore.remove(INDEX_KEY)
    }
}

/** What is known of an answer, and how the last try to ask for it ended. */
internal class CachedState<T>(
    val value: T?,
    /** The server was asked. Before that [value] can be old. */
    val isCurrent: Boolean,
    val error: Throwable?,
)

/** One request of the [RequestCache] for whoever is signed in. */
class CachedRequest<T : Any> internal constructor(
    private val cache: RequestCache,
    private val key: String,
    /** Null when the answer isn't stored. */
    private val serializer: KSerializer<T>?,
    private val send: suspend (etag: String?) -> HttpResponse,
    private val read: suspend (HttpResponse) -> T,
) {
    private class Answer<T>(
        val owner: CacheOwner,
        val value: T?,
        val etag: String? = null,
        /** Null when it is from the time before the start. */
        val loadedAt: TimeMark? = null,
        val version: Int = 0,
        val isStored: Boolean = false,
    )

    private class Running<T>(
        val owner: CacheOwner,
        val version: Int,
        val result: Deferred<Result<T>>,
    )

    private val answer = MutableStateFlow<Answer<T>?>(null)

    /** Another one each time something has changed. */
    private val version = MutableStateFlow(0)
    private val starting = Mutex()
    private var running: Running<T>? = null

    /** The last answer, which can be old, or null when there is none. */
    val value: T? get() = current().value

    /** The same as [value], again each time its content changes. */
    internal val values: Flow<T?> = combine(cache.owners, answer) { _, _ -> value }.distinctUntilChanged()

    /** Runs [load] at first and each time the answer is outdated. */
    internal suspend fun onOutdated(load: suspend () -> Unit) = combine(cache.owners, version, ::Pair).collectLatest { load() }

    /** Asks the server when needed as long as it is collected, and keeps the last answer when that fails. */
    internal val states: Flow<CachedState<T>> = channelFlow {
        val outcome = MutableStateFlow<Result<Unit>?>(null)
        launch {
            onOutdated {
                // The one before was for somebody else.
                if (value == null) outcome.value = null
                outcome.value = try {
                    get()
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
        }
        combine(values, outcome) { value, last ->
            CachedState(value, isCurrent = value != null && last?.isSuccess == true, error = last?.exceptionOrNull())
        }.collect { send(it) }
    }

    /** [value] and its changes, see [states]. */
    val updates: Flow<T?> = states.map { it.value }.distinctUntilChanged()

    /** The last answer if it is new enough, or a new one. */
    suspend fun get(): T {
        val last = current()
        val isFresh = last.version == version.value && last.loadedAt != null && last.loadedAt.elapsedNow() < FRESH_TIME
        return last.value?.takeIf { isFresh } ?: refresh()
    }

    /** Asks the server, together with everybody else who does so at the same time. */
    suspend fun refresh(): T {
        val request = starting.withLock {
            val owner = cache.owner
            val latest = version.value
            running?.takeIf { it.owner == owner && it.version == latest && it.result.isActive }
                ?: Running(owner, latest, cache.core.scope.async { runCatching { load(owner, latest) } }).also { running = it }
        }
        return request.result.await().getOrThrow()
    }

    /** The next [get] asks the server, and so do all who collect [updates]. */
    fun invalidate() = version.update { it + 1 }

    /** Adds what the server answered to a change. Answers that were asked for before it are dropped. */
    internal suspend fun change(
        owner: CacheOwner,
        transform: (T) -> T,
    ) {
        while (true) {
            val last = current()
            if (last.owner != owner || last.value == null) return invalidate()
            val value = transform(last.value)
            // Newer than every request that is still running, not only than the last answer.
            val next = Answer(owner, value, loadedAt = last.loadedAt, version = version.value + 1, isStored = true)
            if (!answer.compareAndSet(last, next)) continue
            version.update { it + 1 }
            store(owner, value)
            return
        }
    }

    /** Starts with a [value] that was stored elsewhere. */
    internal fun seed(value: T) {
        val last = current()
        if (last.value == null && answer.compareAndSet(last, Answer(last.owner, value, version = last.version))) {
            cache.core.scope.launch { store(last.owner, value) }
        }
    }

    internal fun forgetOthers() = answer.update { last -> last?.takeIf { it.owner == cache.owner } }

    private fun current(): Answer<T> {
        while (true) {
            val owner = cache.owner
            val last = answer.value
            if (last?.owner == owner) return last
            val stored = serializer?.let { cache.readStored(key, it, owner) }
            val next = Answer(owner, stored, isStored = stored != null)
            if (answer.compareAndSet(last, next)) return next
        }
    }

    private suspend fun load(
        owner: CacheOwner,
        version: Int,
    ): T {
        val known = answer.value?.takeIf { it.owner == owner && it.value != null }
        val response = send(known?.etag)
        if (response.status == NotModified && known?.value != null) {
            keep(owner, version, known.value, known.etag)
            return known.value
        }
        if (response.status == Forbidden || response.status == NotFound) keep(owner, version, null, null)
        val previous = known?.value
        val value = read(response).let { if (previous != null && it == previous) previous else it }
        keep(owner, version, value, response.etag())
        return value
    }

    /** Does nothing if somebody else is signed in now, or for an answer from before a newer one. */
    private suspend fun keep(
        owner: CacheOwner,
        version: Int,
        value: T?,
        etag: String?,
    ) {
        while (true) {
            val last = current()
            if (last.owner != owner || last.version > version) return
            val isStored = last.isStored && last.value == value
            val next = Answer(owner, value, etag, cache.timeSource.markNow(), version, isStored = isStored || value != null)
            if (!answer.compareAndSet(last, next)) continue
            if (!isStored) store(owner, value)
            return
        }
    }

    private suspend fun store(
        owner: CacheOwner,
        value: T?,
    ) {
        if (serializer != null) cache.store(key, serializer, owner, value)
    }
}
