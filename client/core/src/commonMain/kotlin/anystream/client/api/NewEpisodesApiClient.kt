/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.MetadataId
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.NewEpisodesCount
import anystream.models.api.NewEpisodesResponse
import anystream.models.api.NewEpisodesSettings
import anystream.models.api.Notification
import anystream.models.api.SeenEpisodesBody
import anystream.models.api.UpcomingEpisodesResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val COUNT_INTERVAL = 30.minutes

/** A scan reports many changes in a row. */
private val COUNT_DEBOUNCE = 5.seconds

/** The shows that the current user follows, and what arrived of them. */
class NewEpisodesApiClient(
    private val core: AnyStreamApiCore,
    private val notifications: NotificationsClient,
) {
    private val _unseenCount = MutableStateFlow<Int?>(null)

    /** Up to date during [keepUnseenCount], null when it isn't known or the server is too old. */
    val unseenCount: StateFlow<Int?> = _unseenCount.asStateFlow()

    suspend fun get(): NewEpisodesResponse = core.http.get("/api/new-episodes").bodyOrThrow()

    /** What airs next of the shows that the user follows. */
    suspend fun getUpcoming(): UpcomingEpisodesResponse = core.http.get("/api/new-episodes/upcoming").bodyOrThrow()

    /** Where calendar apps can read [getUpcoming] without a login. */
    suspend fun getCalendar(): CalendarFeedResponse = core.http.get("/api/new-episodes/calendar").bodyOrThrow()

    /** Turns the calendar on, or changes its address so that the one before no longer works. */
    suspend fun renewCalendar(): CalendarFeedResponse = core.http.post("/api/new-episodes/calendar").bodyOrThrow()

    suspend fun removeCalendar() {
        core.http.delete("/api/new-episodes/calendar").orThrow()
    }

    /** @param until when the newest episode arrived that the user has seen. */
    suspend fun markSeen(until: Instant) {
        core.http
            .put("/api/new-episodes/seen") {
                contentType(ContentType.Application.Json)
                setBody(SeenEpisodesBody(until))
            }.orThrow()
        refreshCount()
    }

    /** Whether shows are followed because an episode was watched. */
    suspend fun setFollowsWatched(followsWatched: Boolean) {
        core.http
            .put("/api/new-episodes/settings") {
                contentType(ContentType.Application.Json)
                setBody(NewEpisodesSettings(followsWatched))
            }.orThrow()
        refreshCount()
    }

    suspend fun setFollowing(
        showId: MetadataId,
        isFollowing: Boolean,
    ) {
        val path = "/api/new-episodes/shows/$showId"
        val response = if (isFollowing) core.http.put(path) else core.http.delete(path)
        response.orThrow()
        refreshCount()
    }

    /** Keeps [unseenCount] up to date for whoever is signed in, until it is cancelled. */
    @OptIn(FlowPreview::class)
    suspend fun keepUnseenCount() {
        val changes = notifications.notifications
            .filter { it is Notification.MediaChanged || it is Notification.SessionReady || it is Notification.ResyncRequired }
            .debounce(COUNT_DEBOUNCE)
            .map { }
        // Only some users are told about changes.
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(COUNT_INTERVAL)
            }
        }
        core.sessionManager.userFlow
            .map { it?.id }
            .distinctUntilChanged()
            .collectLatest { userId ->
                _unseenCount.value = null
                if (userId != null) merge(ticks, changes).collect { refreshCount() }
            }
    }

    suspend fun refreshCount() {
        val userId = core.sessionManager.fetchUser()?.id
        val count = try {
            core.http
                .get("/api/new-episodes/count")
                .bodyOrThrow<NewEpisodesCount>()
                .count
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Browsers report a lost connection as an error, and older servers answer with the web client.
            return
        }
        if (core.sessionManager.fetchUser()?.id == userId) _unseenCount.value = count
    }
}
