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
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelEditor
import anystream.models.api.ChannelPick
import anystream.models.api.ChannelPreview
import anystream.models.api.TvAiring
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvReminder
import anystream.models.api.TvTune
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LiveTvApiClient(
    private val core: AnyStreamApiCore,
    private val clock: Clock = Clock.System,
) {
    /** How much later it is on the server. The clock of this device can be wrong, but it goes on while the device sleeps. */
    private var clockOffset = Duration.ZERO

    private fun remember(now: Long) {
        clockOffset = Instant.fromEpochMilliseconds(now) - clock.now()
    }

    /** The time of the server. Only exact after the guide or a program was loaded. */
    fun now(): Long = (clock.now() + clockOffset).toEpochMilliseconds()

    private val base = "/api/live-tv"

    suspend fun guide(
        from: Long? = null,
        page: Int = 0,
    ): TvGuide =
        core.http
            .get("$base/guide") {
                from?.let { parameter("from", it) }
                parameter("page", page)
            }.bodyOrThrow<TvGuide>()
            .also { remember(it.now) }

    /** What starts soon or is on now, of what the user wants to be reminded of. */
    suspend fun reminders(): List<TvReminder> = core.http.get("$base/reminders").bodyOrThrow()

    suspend fun editor(): ChannelEditor = core.http.get("$base/editor").bodyOrThrow()

    /** @param channel the id of the channel that is edited, empty for a new one. */
    suspend fun search(
        query: String,
        channel: String,
    ): List<ChannelPick> =
        core.http
            .get("$base/search") {
                parameter("q", query)
                if (channel.isNotEmpty()) parameter("channel", channel)
            }.bodyOrThrow()

    suspend fun preference(
        id: String,
        value: TvPreference,
    ): TvPreference =
        core.http
            .put("$base/preferences/$id") {
                contentType(ContentType.Application.Json)
                setBody(value)
            }.bodyOrThrow()

    suspend fun delete(channel: ChannelDefinition) {
        core.http.delete("$base/channels/${channel.id}") { parameter("revision", channel.revision) }.orThrow()
    }

    private suspend inline fun <reified B, reified T> send(
        path: String,
        value: B,
    ): T {
        val response = core.http.post("$base/$path") {
            contentType(ContentType.Application.Json)
            setBody(value)
        }
        if (response.status == HttpStatusCode.UnprocessableEntity) {
            response.bodyAsText().takeIf(String::isNotBlank)?.let { throw ChannelRefusedException(it) }
        }
        return response.bodyOrThrow()
    }

    /** @throws ChannelRefusedException when something is wrong with the channel. */
    suspend fun preview(value: ChannelDefinition): ChannelPreview = send("preview", value)

    /** @throws ChannelRefusedException when something is wrong with the channel. */
    suspend fun save(value: ChannelDefinition): ChannelDefinition = send("channels", value)

    /** Also answers while nothing can be played, see [TvPlayback.isPlayable]. */
    suspend fun tune(
        id: String,
        at: Long? = null,
    ): TvPlayback = send<TvTune, TvPlayback>("tune", TvTune(id, at)).also { remember(it.now) }

    /**
     * Walk the profile's sorted lineup, skipping hidden and currently blocked programs.
     *
     * @param steps how many channels further, negative for the other direction.
     * @return null when there is no other channel.
     */
    suspend fun adjacent(
        id: String,
        steps: Int,
    ): TvPlayback? {
        val ids = mutableListOf<String>()
        var page: Int? = 0
        while (page != null) {
            val guide = guide(page = page)
            for (row in guide.rows) {
                val channel = row.channel
                val current = row.programs.firstOrNull { guide.now in it }
                val isWatchable = !row.preference.hidden && channel.unavailable == null &&
                    "watch" in channel.actions && (current == null || "watch" in current.actions)
                if (channel.id == id || isWatchable) ids.add(channel.id)
            }
            page = guide.nextPage
        }
        val index = ids.indexOf(id)
        if (ids.size < 2 || index < 0) return null
        return tune(ids[(index + steps).mod(ids.size)])
    }

    /**
     * What to do after [current] was played to its end: wait until its time is over, also through breaks and programs
     * that this viewer can't watch, then play. Collecting it again after a seek is fine.
     *
     * @param staysBehind whether the next program starts at its beginning although its time has come already. Otherwise
     * it goes on with what is live, so that slow starts and longer files don't add up.
     */
    fun follow(
        current: TvPlayback,
        staysBehind: Boolean,
    ): Flow<ChannelStep> = follow(current.channel.id, current.airing.end, next = null, staysBehind)

    /** Like [follow], but with what is on now. */
    fun live(channelId: String): Flow<ChannelStep> = follow(channelId, from = null, next = null)

    /** Like [follow], after [tune] has answered that nothing can be played now. */
    fun awaitProgram(waiting: TvPlayback): Flow<ChannelStep> = follow(waiting.channel.id, waiting.airing.end, waiting.next)

    private fun follow(
        channelId: String,
        from: Long?,
        next: TvAiring?,
        staysBehind: Boolean = false,
    ): Flow<ChannelStep> =
        flow {
            var start = from
            var upcoming = next
            while (true) {
                val end = start?.takeIf { it > now() }
                if (end != null) {
                    emit(ChannelStep.Wait((end - now()).milliseconds, upcoming))
                    waitUntil(end)
                }
                // Whoever had to wait isn't behind anymore, however long the device has slept meanwhile.
                val at = start?.takeIf { staysBehind && end == null && (now() - it).milliseconds < OLDEST_PROGRAM }
                var pause = 1.seconds
                val givenUpAt = now() + MAX_OUTAGE.inWholeMilliseconds
                var playback: TvPlayback? = null
                while (playback == null) {
                    try {
                        playback = tune(channelId, at)
                    } catch (failure: Throwable) {
                        // Browsers don't report a lost connection as an Exception.
                        currentCoroutineContext().ensureActive()
                        val status = (failure as? AnyStreamClientException)?.response?.status
                        if (status in GONE || now() >= givenUpAt) {
                            emit(ChannelStep.Closed)
                            return@flow
                        }
                        emit(ChannelStep.Reconnect)
                        delay(pause)
                        pause = (pause * 2).coerceAtMost(15.seconds)
                    }
                }
                if (playback.isPlayable) {
                    emit(ChannelStep.Play(playback))
                    return@flow
                }
                // Never ask again at once, whatever the server answers.
                start = maxOf(playback.airing.end, (at ?: now()) + 1000)
                upcoming = playback.next
            }
        }

    /** In parts, because a delay can stand still while the device sleeps. */
    private suspend fun waitUntil(time: Long) {
        while (now() < time) delay((time - now()).milliseconds.coerceAtMost(CLOCK_INTERVAL))
    }

    private companion object {
        val CLOCK_INTERVAL = 5.seconds

        /** The server forgets what was on before. */
        val OLDEST_PROGRAM = 23.hours
        val MAX_OUTAGE = 10.minutes
        val GONE = setOf(HttpStatusCode.NotFound, HttpStatusCode.Forbidden, HttpStatusCode.Unauthorized)
    }
}

/** How late a program can be only because starting it took its time. */
val MAX_SLOW_START = 30.seconds

/**
 * Whether [position] is that far behind what is live that it can't be by accident.
 *
 * @param now the time of the server.
 */
fun TvPlayback.isBehindLive(
    position: Duration = this.position.milliseconds,
    now: Long = this.now,
    tolerance: Duration = 5.seconds,
): Boolean = (now - airing.start).milliseconds - position > tolerance

sealed interface ChannelStep {
    /** @property next what this viewer can watch then, when it is known. */
    data class Wait(
        val remaining: Duration,
        val next: TvAiring?,
    ) : ChannelStep

    /** The server doesn't answer, it is tried again. */
    data object Reconnect : ChannelStep

    data class Play(
        val playback: TvPlayback,
    ) : ChannelStep

    /** The channel can't be watched anymore. */
    data object Closed : ChannelStep
}

/** @property message for the user. */
class ChannelRefusedException(
    override val message: String,
) : Exception(message)
