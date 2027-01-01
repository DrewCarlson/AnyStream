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
package anystream.service.livetv

import anystream.data.UserSession
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvReminder
import anystream.models.api.TvRow
import anystream.models.api.TvTune
import anystream.util.findAccess
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import kotlin.time.Clock

data class TvViewer(
    val session: UserSession,
    val access: ContentAccess,
) {
    val manages: Boolean get() = Permission.check(Permission.ConfigureSystem, session.permissions)
}

/**
 * The directory owns sorting and profile state. Sources own rights checks and time windows. While the viewer can't watch
 * anything at a time, [tune] answers without a file and never tells what is on.
 */
interface TvProvider {
    suspend fun channels(
        viewer: TvViewer,
        now: Long,
    ): List<TvChannel>

    suspend fun guide(
        viewer: TvViewer,
        channels: List<TvChannel>,
        from: Long,
        until: Long,
        now: Long,
    ): List<TvRow>

    suspend fun tune(
        viewer: TvViewer,
        channel: TvChannel,
        at: Long,
        now: Long,
    ): TvPlayback?

    /** The reminders for a channel at the present times of their programs, without those that are over. */
    suspend fun reminders(
        channel: String,
        reminders: Set<String>,
        now: Long,
    ): Set<String> = reminders
}

/** How early somebody is reminded. */
private const val REMINDER_TIME = 10 * MINUTE

@SingleIn(ServerScope::class)
@Inject
class LiveDirectory(
    private val providers: Set<TvProvider>,
    private val store: ChannelStore,
    private val users: UserAccessDao,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    private suspend fun <T> isolated(block: suspend () -> List<T>): List<T> =
        try {
            block()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("Live TV source unavailable ({})", failure.javaClass.simpleName)
            emptyList()
        }

    private suspend fun directory(
        viewer: TvViewer,
        now: Long,
    ) = providers.flatMap { provider ->
        isolated { provider.channels(viewer, now) }.map { it to provider }
    }

    suspend fun guide(
        session: UserSession,
        from: Long?,
        until: Long?,
        page: Int,
        ids: Set<String>,
    ): TvGuide {
        val now = Clock.System.now().toEpochMilliseconds()
        val start = from ?: now
        val end = until ?: (start + 180 * MINUTE)
        require(start in now - DAY..now + 7 * DAY && end > start && end <= start + DAY && page in 0..10000 && ids.size <= 200)
        val viewer = TvViewer(session, users.findAccess(session))
        val prefs = store.preferences(session.userId)
        val entries = directory(viewer, now)
            .filter { ids.isEmpty() || it.first.id in ids }
            .sortedWith(
                compareBy(
                    { prefs[it.first.id]?.position ?: Int.MAX_VALUE },
                    { it.first.number.toDoubleOrNull() ?: Double.MAX_VALUE },
                    { it.first.name },
                    { it.first.id },
                ),
            )
        val selected = entries.drop(page * 50).take(50)
        val rows = selected
            .groupBy({ it.second }, { it.first })
            .flatMap { (provider, list) ->
                isolated { provider.guide(viewer, list, start, end, now) }
            }.associateBy { it.channel.id }
        return TvGuide(
            now,
            selected.map { (channel, _) ->
                val row = rows[channel.id] ?: TvRow(channel.copy(actions = emptySet(), unavailable = "Guide unavailable"))
                row.copy(preference = prefs[channel.id] ?: TvPreference())
            },
            viewer.manages,
            (page + 1).takeIf { it * 50 < entries.size },
        )
    }

    suspend fun preference(
        session: UserSession,
        id: String,
        preference: TvPreference,
    ): TvPreference {
        val now = Clock.System.now().toEpochMilliseconds()
        val viewer = TvViewer(session, users.findAccess(session))
        val provider = requireNotNull(directory(viewer, now).firstOrNull { it.first.id == id }).second
        require(preference.reminders.size <= 1000 && preference.reminders.all { it.length <= 128 })
        val reminders = provider.reminders(id, preference.reminders, now)
        if (reminders.size > 200) throw RefusedChannel("A channel can have up to 200 reminders.")
        return store.update(session.userId, id) {
            if (preference.revision != it.revision) throw StaleChannel()
            preference.copy(lastViewed = it.lastViewed, reminders = reminders)
        }
    }

    /** What starts soon or is on now, of what the user wants to be reminded of and can watch. */
    suspend fun reminders(session: UserSession): List<TvReminder> {
        val wanted = store.preferences(session.userId).mapValues { it.value.reminders }.filterValues { it.isNotEmpty() }
        if (wanted.isEmpty()) return emptyList()
        val now = Clock.System.now().toEpochMilliseconds()
        val viewer = TvViewer(session, users.findAccess(session))
        return directory(viewer, now)
            .filter { it.first.id in wanted }
            .groupBy({ it.second }, { it.first })
            .flatMap { (provider, channels) -> isolated { provider.guide(viewer, channels, now, now + REMINDER_TIME, now) } }
            .flatMap { row -> row.programs.map { TvReminder(row.channel, it) } }
            .filter { (channel, airing) ->
                airing.id in wanted.getValue(channel.id) && ("watch" in airing.actions || "remind" in airing.actions)
            }.sortedBy { it.airing.start }
    }

    suspend fun tune(
        session: UserSession,
        request: TvTune,
        remember: Boolean = true,
    ): TvPlayback? {
        val now = Clock.System.now().toEpochMilliseconds()
        val at = request.at ?: now
        if (at !in now - DAY..now) return null
        val viewer = TvViewer(session, users.findAccess(session))
        val (channel, provider) = directory(viewer, now).singleOrNull { it.first.id == request.channelId } ?: return null
        if (channel.unavailable != null || "watch" !in channel.actions) return null
        val playback = provider.tune(viewer, channel, at, now) ?: return null
        if (remember && playback.isPlayable) store.update(session.userId, channel.id) { it.copy(lastViewed = now) }
        return playback
    }
}
