/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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

import anystream.client.AnyStreamClientException
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import anystream.client.readJson
import anystream.models.UserId
import anystream.models.api.Notification
import anystream.models.api.TvReminder
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The server tells what starts within ten minutes. */
private val CHECK_INTERVAL = 4.minutes

/** After a failure, doubled each time. */
private val FIRST_RETRY = 5.seconds

/** A server that is too old can be updated while the app is open. */
private val UNSUPPORTED_INTERVAL = 1.hours

/** How long before the start somebody is reminded. */
private val LEAD = 2.minutes

/** Programs that the user wants to be reminded of. Only works while the app is open. */
class TvReminders(
    private val api: LiveTvApiClient,
    private val sessionManager: SessionManager,
    private val dataStore: SessionDataStore,
    private val notifications: Flow<Notification>,
) {
    private val _isSupported = MutableStateFlow<Boolean?>(null)

    /** Whether the server has live TV, null while that isn't known. Up to date during [keep]. */
    val isSupported: StateFlow<Boolean?> = _isSupported.asStateFlow()

    private val _due = MutableStateFlow<TvReminder?>(null)

    /** The first one that wasn't told yet of what is about to start or is on. */
    val due: StateFlow<TvReminder?> = _due.asStateFlow()

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var latest = emptyList<TvReminder>()

    /** After the user has changed a reminder. */
    fun refresh() {
        changes.trySend(Unit)
    }

    /** Keeps [due] up to date for whoever is signed in, until it is cancelled. */
    suspend fun keep(): Unit =
        coroutineScope {
            launch {
                // The server can be reached again, or has started again.
                notifications.filter { it is Notification.SessionReady || it is Notification.ResyncRequired }.collect { refresh() }
            }
            sessionManager.userFlow
                .map { it?.id }
                .distinctUntilChanged()
                .collectLatest { userId ->
                    latest = emptyList()
                    _due.value = null
                    _isSupported.value = null
                    if (userId != null) keep(userId)
                }
        }

    private suspend fun keep(userId: UserId) {
        var pause = FIRST_RETRY
        while (true) {
            val isLoaded = load()
            val interval = when {
                !isLoaded -> pause
                _isSupported.value == false -> UNSUPPORTED_INTERVAL
                else -> CHECK_INTERVAL
            }
            pause = if (isLoaded) FIRST_RETRY else minOf(pause * 2, CHECK_INTERVAL)
            withTimeoutOrNull(interval) {
                while (true) {
                    val next = update(userId) ?: break
                    // Somebody who was told about one, or another change, doesn't wait for the next start.
                    val wait = (next - api.now()).coerceAtLeast(1).milliseconds
                    if (withTimeoutOrNull(wait) { changes.receive() } != null) return@withTimeoutOrNull
                }
                changes.receive()
            }
        }
    }

    /** @return false when it's worth another try. */
    private suspend fun load(): Boolean {
        try {
            latest = api.reminders()
            _isSupported.value = true
        } catch (failure: Throwable) {
            // Browsers report a lost connection as an error.
            currentCoroutineContext().ensureActive()
            if (!failure.isMissingLiveTv) return false
            latest = emptyList()
            _isSupported.value = false
        }
        return true
    }

    /** @return when something changes without the server. */
    private fun update(userId: UserId): Long? {
        val now = api.now()
        val told = readTold(userId)
        val waiting = latest.filter { now < it.airing.end && it.airing.id !in told }.sortedBy { it.airing.start }
        _due.value = waiting.firstOrNull { now >= it.tellAt }
        return waiting.flatMap { listOf(it.tellAt, it.airing.end) }.filter { it > now }.minOrNull()
    }

    private val TvReminder.tellAt: Long get() = airing.start - LEAD.inWholeMilliseconds

    private fun keyOf(userId: UserId) = "TOLD_TV_REMINDERS_${userId.value}"

    private fun readTold(userId: UserId): Map<String, Long> = dataStore.readJson<Map<String, Long>>(keyOf(userId)).orEmpty()

    /** Whether this device has told it, also in another tab of the browser. */
    fun wasTold(reminder: TvReminder): Boolean = sessionManager.fetchUser()?.let { reminder.airing.id in readTold(it.id) } == true

    /** Each one is only told once. */
    fun markTold(reminder: TvReminder) {
        val userId = sessionManager.fetchUser()?.id ?: return
        val now = api.now()
        val told = readTold(userId).filterValues { it > now } + (reminder.airing.id to reminder.airing.end)
        dataStore.write(keyOf(userId), json.encodeToString(told))
        if (_due.value == reminder) _due.value = null
        refresh()
    }
}

/** Servers that don't know an address answer with the web client, if they have one. */
val Throwable.isMissingLiveTv: Boolean
    get() = this is NoTransformationFoundException || (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
