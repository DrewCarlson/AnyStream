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

import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelEditor
import anystream.models.api.ChannelPick
import anystream.models.api.ChannelPreview
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.models.api.TvRow
import anystream.util.ObjectId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.time.Clock

/** How far schedules are planned. */
private const val PLANNED = 7 * DAY

/** What is this close stays as it was announced, also when there is something new. */
private const val FIXED = 2 * DAY

/** How long to wait after a failure, or until the next look at a channel without a schedule. */
private const val PAUSE = 15 * MINUTE

private const val MAX_OMITTED = 200

private fun ChannelDefinition.channel() =
    TvChannel(
        id,
        name,
        number,
        logo = logo,
        logoPath = template?.takeIf { logo == it.initials }?.logoPath,
        watermark = watermark,
        groups = listOf(group).filter(String::isNotBlank),
        actions = setOf("watch", "restart", "live", "pause"),
        revision = revision,
    )

/** Without all that the schedule doesn't depend on. */
private fun ChannelDefinition.content() =
    copy(
        revision = 0,
        name = "",
        number = "",
        logo = "",
        group = "",
        shared = false,
        viewers = emptySet(),
        previousTemplate = null,
        watermark = false,
    )

/** @param program null when the viewer can't watch it, who then doesn't learn what it is. */
internal fun Slot.airing(
    channel: TvChannel,
    program: Program?,
    now: Long,
): TvAiring {
    val entry = program?.takeIf { it.itemId == item }
    val actions = when {
        entry == null -> emptySet()
        start > now -> setOfNotNull("remind".takeIf { pool != null }, "library")
        end <= now -> setOf("library")
        else -> setOf("watch", "restart", "library")
    }
    return TvAiring(
        airingId(channel.id, if (entry == null) copy(item = null) else this),
        channel.id,
        start,
        end,
        entry?.title ?: if (file == null) "Off air" else "Unavailable",
        entry?.episode,
        entry?.let { MetadataId(it.itemId) },
        entry?.rating,
        actions = actions,
        revision = channel.revision,
    )
}

@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<TvProvider>())
@Inject
class LibraryChannels(
    private val store: ChannelStore,
    private val library: ChannelLibrary,
) : TvProvider {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val lock = Mutex()

    /** When the channels that couldn't be extended are tried again, by their ids. */
    private val retries = ConcurrentHashMap<String, Long>()

    private fun now() = Clock.System.now().toEpochMilliseconds()

    /** Every administrator takes care of what others watch. Only a channel that nobody else watches is private. */
    private fun Station.isEditable(user: UserId): Boolean = owner == user || config.shared || config.viewers.isNotEmpty()

    suspend fun editor(user: UserId): ChannelEditor {
        val source = store.catalog(now())
        val items = library.programs()
        val stations = store.stations().filter { it.isEditable(user) }
        val definitions = stations.map { it.config }
        val suggestions = discoverChannels(source, items, definitions.mapNotNull { it.template?.id }.toSet())
        val users = library.users()
        val names = users.associate { it.id to it.name }
        return ChannelEditor(
            definitions,
            suggestions.keys.toList(),
            suggestions.mapKeys { it.key.id },
            ZoneId.systemDefault().id,
            items.flatMap { it.genres }.distinct().sorted(),
            library.libraries(),
            users
                .filterNot { it.isDisabled }
                .sortedBy { it.name.lowercase() }
                .associate { it.id.value to it.name },
            library.findLabels(definitions.flatMap { it.keys }.toSet(), items, user),
            stations.filter { it.owner != user }.associate { it.config.id to names[it.owner].orEmpty() },
            pendingTitles = library.countPendingTitles(),
            userId = user.value,
        )
    }

    /** @param channel the one that is edited. Only what its owner sees can be used there. */
    suspend fun search(
        user: UserId,
        query: String,
        channel: String?,
    ): List<ChannelPick> {
        val station = store.stations().find { it.config.id == channel && it.isEditable(user) }
        return library.search(station?.owner ?: user, query)
    }

    private suspend fun schedule(
        owner: UserId,
        config: ChannelDefinition,
        items: List<Program>,
        now: Long,
    ) = ChannelSchedule(config, items, library.findGroups(config.keys, owner), now)

    /** Where a new plan of a channel begins. */
    private class Start(
        val position: Position,
        val before: Slot? = null,
    )

    /** [rows] are the airings since [position]. */
    private fun ChannelSchedule.moveUp(
        position: Position,
        rows: List<Slot>,
        now: Long,
    ): Position {
        if (position.time > now) return position
        val time = rows.lastOrNull { it.start <= now && it.end > now }?.start ?: now
        return Position(replay(position.rotation, rows.filter { it.start >= position.time && it.start < time }), time)
    }

    /** What is on now ends as planned, and everything goes on after it. */
    private suspend fun ChannelSchedule.findStart(
        previous: Station?,
        items: List<Program>,
        now: Long,
    ): Start {
        if (previous == null) return Start(Position(Rotation(), now))
        val id = previous.config.id
        val old = schedule(previous.owner, previous.config, items, now)
        val position = store.position(id)
        val rows = store.slots(setOf(id), minOf(position.time, now))[id].orEmpty()
        val present = old.moveUp(position, rows, now)
        val current = rows.lastOrNull { it.start <= now && it.end > now && it.file != null }
        val rotation = old.replay(present.rotation, listOfNotNull(current?.takeIf { it.start >= present.time }))
        return Start(Position(takeOver(rotation, old), current?.end ?: now), current)
    }

    /** Refuses what can't work, with a reason for the user. */
    private suspend fun verify(
        owner: UserId,
        config: ChannelDefinition,
    ) {
        config.validate()
        library.findForeignPlaylist(config.keys, owner)?.let { name ->
            throw RefusedChannel("Only playlists of the person who created this channel can be used. Remove \"$name\".")
        }
    }

    private suspend fun findEditable(
        user: UserId,
        config: ChannelDefinition,
    ): Station? {
        if (config.id.isEmpty()) return null
        return store.stations().singleOrNull { it.config.id == config.id && it.isEditable(user) } ?: throw StaleChannel()
    }

    suspend fun preview(
        user: UserId,
        config: ChannelDefinition,
    ): ChannelPreview {
        val now = now()
        val previous = findEditable(user, config)
        val owner = previous?.owner ?: user
        verify(owner, config)
        val items = library.programs()
        val schedule = schedule(owner, config, items, now)
        val start = schedule.findStart(previous, items, now)
        val slots = schedule.plan(start.position.rotation, start.position.time, now + PLANNED, start.before)
        val seen = mutableSetOf<String>()
        val repeat = slots.firstOrNull { it.pool != null && it.item != null && !seen.add(it.item) }
        val picks = schedule.matches.groupBy { it.titleId }.values.map { programs ->
            val title = programs.first()
            ChannelPick(title.titleId, title.title, schedule.findReason(title).orEmpty(), programs.sumOf { it.duration } / MINUTE)
        }
        val old = config.previousTemplate?.takeIf { it.id == config.template?.id }?.let { template ->
            schedule(owner, config.copy(template = template), items, now).matches.associate { it.titleId to it.title }
        }
        val current = picks.associate { it.id to it.title }
        val channel = config.channel()
        return ChannelPreview(
            picks,
            slots.map { it.airing(channel, schedule.files[it.file], now) },
            schedule.matches.sumOf { it.duration } / (60 * MINUTE),
            repeat?.start,
            omitted = schedule.omitted.take(MAX_OMITTED),
            added = if (old == null) emptyList() else (current - old.keys).values.toList(),
            removed = if (old == null) emptyList() else (old - current.keys).values.toList(),
        )
    }

    suspend fun save(
        user: UserId,
        input: ChannelDefinition,
    ): ChannelDefinition =
        lock.withLock {
            val now = now()
            val previous = findEditable(user, input)
            if (previous != null && previous.config.revision != input.revision) throw StaleChannel()
            val owner = previous?.owner ?: user
            if (owner != user && !input.shared && input.viewers.isEmpty()) {
                throw RefusedChannel("Choose at least one person who can watch this channel.")
            }
            val config = input.copy(
                id = previous?.config?.id ?: "library-${ObjectId.next()}",
                revision = (previous?.config?.revision ?: 0) + 1,
                name = input.name.trim(),
            )
            verify(owner, config)
            if (previous?.config?.content() == config.content()) {
                store.rename(config)
                return@withLock config
            }
            val items = library.programs()
            val schedule = schedule(owner, config, items, now)
            if (schedule.matches.isEmpty()) throw RefusedChannel("Nothing in the libraries matches this channel.")
            val start = schedule.findStart(previous, items, now)
            val slots = schedule.plan(start.position.rotation, start.position.time, now + PLANNED, start.before)
            if (slots.none { it.pool != null }) throw RefusedChannel("Nothing fits into the schedule of the next 7 days.")
            if (slots.last().end < now + PLANNED) throw RefusedChannel("The programs are too short for a channel.")
            store.publish(Station(owner, config, slots.last().end), start.position, slots, now)
            retries.remove(config.id)
            config
        }

    suspend fun delete(
        user: UserId,
        id: String,
        revision: Long,
    ) = lock.withLock {
        val isPresent = store.stations().any { it.isEditable(user) && it.config.id == id && it.config.revision == revision }
        if (!isPresent) throw StaleChannel()
        store.remove(id)
    }

    /** Called regularly by the server, so that there is always a schedule of a week. */
    suspend fun extend(now: Long = now()) {
        refreshLogos(now)
        extendAll(now) { it.through < now + PLANNED - 6 * 60 * MINUTE }
    }

    /** A network can get its logo later. Everything else of a template only changes when an administrator wants it. */
    private suspend fun refreshLogos(now: Long) {
        val logos = store.catalog(now).templates.associate { it.id to it.logoPath }
        lock.withLock {
            for (station in store.stations()) {
                val template = station.config.template ?: continue
                val logoPath = logos[template.id] ?: continue
                if (logoPath == template.logoPath) continue
                store.rename(station.config.copy(template = template.copy(logoPath = logoPath)))
            }
        }
    }

    private suspend fun extendAll(
        now: Long,
        isDue: (Station) -> Boolean,
    ): Unit =
        lock.withLock {
            val due = store.stations().filter(isDue)
            if (due.isEmpty()) return@withLock
            // Also when reading the library fails.
            due.forEach { retries[it.config.id] = now + PAUSE }
            val items = library.programs()
            for (station in due) {
                try {
                    if (extendOne(station, items, now)) {
                        retries.remove(station.config.id)
                    } else {
                        logger.warn("Nothing to play on channel {} now, its schedule stays as it is", station.config.id)
                    }
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    logger.warn("Channel {} could not be extended", station.config.id, failure)
                }
            }
        }

    /** @return false when nothing can be played now, which can be a drive that is missing for a while. */
    private suspend fun extendOne(
        station: Station,
        items: List<Program>,
        now: Long,
    ): Boolean {
        val id = station.config.id
        val schedule = schedule(station.owner, station.config, items, now)
        if (schedule.matches.isEmpty()) return false
        val position = store.position(id)
        val rows = store.slots(setOf(id), minOf(position.time, now))[id].orEmpty()
        val present = schedule.moveUp(position, rows, now)
        val upcoming = rows.filter { it.end > now }
        val kept = upcoming.takeWhile { it.start < now + FIXED }.dropLastWhile { it.file == null }
        val start = kept.lastOrNull()?.end ?: now
        val rotation = schedule.replay(present.rotation, kept.filter { it.start >= present.time })
        val slots = schedule.plan(rotation, start, now + PLANNED, kept.lastOrNull())
        if (slots.isEmpty()) return true
        if (slots.none { it.pool != null } && upcoming.drop(kept.size).any { it.pool != null }) return false
        // A break that is on now stays one.
        val first = slots.first()
        val pause = upcoming.firstOrNull()?.takeIf { kept.isEmpty() && it.file == null && it.start < start && first.file == null }
        val joined = if (pause == null) slots else listOf(first.copy(start = pause.start)) + slots.drop(1)
        store.publish(station, present, joined, now)
        return true
    }

    override suspend fun channels(
        viewer: TvViewer,
        now: Long,
    ): List<TvChannel> {
        fun hasRunOut(station: Station) = station.through <= now && (retries[station.config.id] ?: 0L) <= now
        var stations = store.stations()
        if (stations.any(::hasRunOut)) {
            try {
                extendAll(now, ::hasRunOut)
                stations = store.stations()
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                logger.warn("Channel schedules could not be extended", failure)
            }
        }
        val user = viewer.session.userId
        val visible = stations.filter { it.owner == user || it.config.shared || user.value in it.config.viewers }
        // Its name alone can tell what it shows.
        val watchable = if (viewer.access.isLimited && visible.isNotEmpty()) library.findWatchable(viewer.access, now) else null
        return visible.filter { watchable == null || it.config.id in watchable }.map { it.config.channel() }
    }

    /** The files that the viewer gets: the planned one, or else another version that fits into its time. */
    private suspend fun findPrograms(
        viewer: TvViewer,
        slots: List<Slot>,
    ): Map<Slot, Program> {
        val programs = library.programs(viewer.access, slots.mapNotNull { it.item }.toSet()).groupBy { it.itemId }
        return buildMap {
            for (slot in slots.distinct()) {
                val versions = programs[slot.item].orEmpty()
                val length = slot.end - slot.start
                val program = versions.find { it.file == slot.file }
                    ?: versions.filter { it.duration <= length + MAX_LONGER }.minByOrNull { abs(it.duration - length) }
                if (program != null) put(slot, program)
            }
        }
    }

    override suspend fun guide(
        viewer: TvViewer,
        channels: List<TvChannel>,
        from: Long,
        until: Long,
        now: Long,
    ): List<TvRow> {
        val slots = store.slots(channels.map { it.id }, from, until)
        val programs = findPrograms(viewer, slots.values.flatten())
        return channels.map { channel -> TvRow(channel, slots[channel.id].orEmpty().map { it.airing(channel, programs[it], now) }) }
    }

    override suspend fun tune(
        viewer: TvViewer,
        channel: TvChannel,
        at: Long,
        now: Long,
    ): TvPlayback {
        val slots = store.slots(setOf(channel.id), at, at + DAY)[channel.id].orEmpty()
        val slot = slots.firstOrNull { it.start <= at } ?: Slot(at, minOf(slots.firstOrNull()?.start ?: Long.MAX_VALUE, at + PAUSE))
        val program = findPrograms(viewer, listOf(slot))[slot]
        val airing = slot.airing(channel, program, now)
        val position = at - slot.start
        // Another version can be shorter than planned.
        if (program != null && position < program.duration) {
            return TvPlayback(channel, airing, now, position, MediaLinkId(program.file))
        }
        val next = slots.filter { it.start >= slot.end && it.pool != null }.chunked(200).firstNotNullOfOrNull { later ->
            val programs = findPrograms(viewer, later)
            later.firstOrNull { it in programs }?.let { it.airing(channel, programs[it], now) }
        }
        return TvPlayback(channel, airing, now, position, next = next)
    }

    override suspend fun reminders(
        channel: String,
        reminders: Set<String>,
        now: Long,
    ): Set<String> {
        if (reminders.isEmpty()) return reminders
        val upcoming = store.slots(setOf(channel), now)[channel].orEmpty().filter { it.pool != null }
        return followReminders(channel, reminders, upcoming, now)
    }
}
