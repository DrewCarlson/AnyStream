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

import anystream.models.api.ChannelBlock
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelTemplate
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

internal const val MINUTE = 60_000L
internal const val DAY = 1440 * MINUTE

internal data class Program(
    val file: String,
    val titleId: String,
    val itemId: String,
    val title: String,
    val duration: Long,
    val movie: Boolean,
    val episode: String? = null,
    val season: Int? = null,
    val number: Int? = null,
    val tmdb: Int? = null,
    val networks: Set<Int> = emptySet(),
    val genres: Set<String> = emptySet(),
    val library: String = "",
    val year: Int? = null,
    val age: Int? = null,
    val rating: String? = null,
    val sources: Set<String> = emptySet(),
    val facets: Map<String, String> = emptyMap(),
    /** The episodes of the file after [itemId]. */
    val also: List<String> = emptyList(),
) {
    /** Choosing any of these includes it. */
    val ids: List<String> = listOf(titleId, itemId, "file:$file") + sources + also

    fun matches(rule: ChannelTemplate): Boolean {
        if ((if (movie) "Movies" else "Shows") !in rule.formats) return false
        if (!movie && tmdb in rule.excludeShows) return false
        rule.maxAge?.let { if ((age ?: Int.MAX_VALUE) > it) return false }
        rule.yearFrom?.let { if ((year ?: Int.MIN_VALUE) < it) return false }
        rule.yearTo?.let { if ((year ?: Int.MAX_VALUE) > it) return false }
        rule.maxMinutes?.let { if (duration > it * MINUTE) return false }
        if (!facets.keys.containsAll(rule.allOf)) return false
        if (rule.allOf.isNotEmpty() && rule.networks.isEmpty() && rule.genres.isEmpty() &&
            rule.movies.isEmpty() && rule.shows.isEmpty()
        ) {
            return true
        }
        return tmdb in (if (movie) rule.movies else rule.shows) ||
            networks.any(rule.networks::contains) || (rule.networks.size == 1 && facets.hasOnlyNetworkName(rule.name)) ||
            genres.any(rule.genres::contains)
    }
}

/** The pool that it was taken from tells it from fillers, bumpers and breaks. */
internal data class Slot(
    val start: Long,
    val end: Long,
    val file: String? = null,
    val item: String? = null,
    val pool: String? = null,
)

/** How far a list was played. It names what was on last, as numbers mean something else once files come or go. */
@Serializable
internal data class Mark(
    /** The last one in the order of the list. */
    val item: String,
    /** Its place in that order, for when it's gone. */
    val place: String,
    val cycle: Int = 0,
    /** Passed over because they didn't fit, the oldest first. */
    val due: List<String> = emptyList(),
    /** What was on last, which can also be one that was [due]. */
    val latest: String = item,
)

@Serializable
internal data class PoolState(
    val marks: Map<String, Mark> = emptyMap(),
    /** How many episodes of the present show were on in a row. */
    val run: Int = 0,
    /** The episodes since the last movie. */
    val episodes: Int = 0,
    val until: Long = 0,
)

/** What follows next, at the time of one airing. For later times, the airings since then are added to it. */
@Serializable
internal data class Rotation(
    val pools: Map<String, PoolState> = emptyMap(),
    /** When programs ended, for the repeat delay. */
    val last: Map<String, Long> = emptyMap(),
    /** When fillers and bumpers ended, so that they take turns. */
    val clips: Map<String, Long> = emptyMap(),
    val isBumperDue: Boolean = false,
)

/** [message] is for the user. */
internal class RefusedChannel(
    override val message: String,
) : IllegalArgumentException(message)

private inline fun demand(
    isFine: Boolean,
    problem: () -> String,
) {
    if (!isFine) throw RefusedChannel(problem())
}

private data class Window(
    val block: ChannelBlock,
    val start: Long,
    val end: Long,
) {
    val length: Long get() = end - start
}

/** A block on one day, in local time. */
private class Occurrence(
    val block: ChannelBlock,
    day: LocalDate,
) {
    val start: LocalDateTime = day.atStartOfDay().plusMinutes(block.startMinute.toLong())
    val end: LocalDateTime = start.plusMinutes(block.minutes.toLong())
}

private fun List<ChannelBlock>.dated(): List<Occurrence> =
    mapNotNull { block -> block.date?.let { Occurrence(block, LocalDate.parse(it)) } }.sortedBy { it.start }

/** A weekly block on one of its days, in minutes since the start of Monday. */
private data class WeekBlock(
    val block: ChannelBlock,
    val start: Int,
) {
    val end: Int get() = start + block.minutes
}

private const val WEEK_MINUTES = 7 * 1440

/** The first one is repeated at the end, in the next week. */
private fun List<ChannelBlock>.weekly(): List<WeekBlock> {
    val blocks = filter { it.date == null }
        .flatMap { block -> block.days.map { WeekBlock(block, (it - 1) * 1440 + block.startMinute) } }
        .sortedBy { it.start }
    return blocks + blocks.take(1).map { it.copy(start = it.start + WEEK_MINUTES) }
}

/** Times that a time change skips move forward. */
private fun LocalDateTime.toMillis(zone: ZoneId): Long {
    val time = zone.rules
        .getTransition(this)
        ?.takeIf { it.isGap }
        ?.dateTimeAfter ?: this
    return time.atZone(zone).toInstant().toEpochMilli()
}

/** The hour that a time change repeats isn't part of a block that ends there. */
private fun LocalDateTime.toEndMillis(zone: ZoneId): Long =
    zone.rules
        .getTransition(minusNanos(1))
        ?.takeIf { it.isOverlap && it.dateTimeBefore == this }
        ?.toEpochSecond()
        ?.times(1000) ?: toMillis(zone)

/** Never fails: a dated block replaces the weekly ones it overlaps, and time changes only make the earlier one shorter. */
private fun ChannelDefinition.windows(
    from: Long,
    until: Long,
): List<Window> {
    val tz = ZoneId.of(zone)

    fun dateOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(tz).toLocalDate()
    val first = dateOf(from).minusDays(1)
    val last = dateOf(until).plusDays(1)
    val dated = blocks.dated()
    val weekly = generateSequence(first) { it.plusDays(1) }
        .takeWhile { it <= last }
        .flatMap { day -> blocks.filter { it.date == null && day.dayOfWeek.value in it.days }.map { Occurrence(it, day) } }
        .filter { usual -> dated.none { it.start < usual.end && it.end > usual.start } }
    val sorted = (weekly + dated.filter { it.start.toLocalDate() >= first && it.start.toLocalDate() <= last })
        .sortedBy { it.start }
        .toList()
    return sorted
        .mapIndexed { index, occurrence ->
            val start = occurrence.start.toMillis(tz)
            val next = sorted.getOrNull(index + 1)
            val nextStart = next?.start?.toMillis(tz) ?: Long.MAX_VALUE
            // Two adjacent blocks stay adjacent, also around a repeated hour.
            val end = if (next?.start == occurrence.end) nextStart else occurrence.end.toEndMillis(tz)
            Window(occurrence.block, start, minOf(if (end > start) end else start + occurrence.block.minutes * MINUTE, nextStart))
        }.filter { it.end > it.start }
}

private const val MAX_PICKS = 5000
private const val MAX_BLOCKS = 100
private val mediaFormats = setOf("Shows", "Movies")

private fun clock(minute: Int): String = "%02d:%02d".format(minute / 60 % 24, minute % 60)

private fun Collection<String>.areShort(length: Int = 128): Boolean = all { it.length <= length }

internal fun ChannelDefinition.validate() {
    demand(name.isNotBlank()) { "Enter a name." }
    demand(name.length <= 100) { "The name can have up to 100 characters." }
    demand(number.length <= 16) { "The number can have up to 16 characters." }
    demand(logo.length <= 32) { "The logo text can have up to 32 characters." }
    demand(group.length <= 80) { "The group can have up to 80 characters." }
    demand(turns in 1..100) { "Choose 1 to 100 episodes in a row." }
    demand(movieEvery in 1..100) { "Choose 1 to 100 episodes between movies." }
    demand(cooldownMinutes in 0..10080) { "The repeat delay can be up to 7 days." }
    demand(order in setOf("Rotate", "Shuffle", "In order", "Marathon")) { "Choose an order." }
    demand(format in mediaFormats + "Both") { "Choose shows, movies or both." }
    demand(zone.length <= 64 && zone in ZoneId.getAvailableZoneIds()) { "The time zone \"${zone.take(64)}\" doesn't exist." }
    val picks = include.size + exclude.size + filler.size + bumpers.size + blocks.sumOf { it.titles.size }
    demand(picks <= MAX_PICKS && weights.size <= MAX_PICKS) { "A channel can have up to $MAX_PICKS chosen titles." }
    demand(blocks.size <= MAX_BLOCKS) { "A channel can have up to $MAX_BLOCKS blocks." }
    demand(weights.values.all { it in 1..20 }) { "Choose a weight from 1 to 20." }
    demand(viewers.size <= 1000 && libraries.size <= 1000) { "A channel can have up to 1000 profiles and libraries." }
    demand(requiredGenres.size <= 100 && excludedGenres.size <= 100) { "A channel can have up to 100 genres." }
    val keys = include + exclude + filler + bumpers + weights.keys + viewers + libraries + requiredGenres + excludedGenres
    demand(keys.areShort()) { "One of the chosen titles, genres or profiles isn't valid." }
    demand(continuous || blocks.isNotEmpty()) { "Add a block, or turn on playing between blocks." }
    blocks.validate()
    template?.validate()
    previousTemplate?.validate()
}

internal fun ChannelTemplate.validate() {
    val isValid = id.length in 1..80 && name.isNotBlank() && name.length <= 100 && revision >= 1 &&
        initials.length <= 32 && category.length <= 80 && color.matches(Regex("#[0-9a-fA-F]{6}")) &&
        shows.size + movies.size + excludeShows.size <= MAX_PICKS && networks.size <= 100 &&
        genres.size <= 100 && genres.areShort() && allOf.size <= 12 && allOf.all { it.length in 1..180 } &&
        logoPath?.matches(Regex("/[a-zA-Z0-9_-]{1,100}[.](png|jpg|webp)")) != false &&
        formats.isNotEmpty() && formats.all(mediaFormats::contains) &&
        turns in 1..100 && blocks.size <= MAX_BLOCKS && (continuous || blocks.isNotEmpty())
    demand(isValid) { "The template of this channel isn't valid." }
    blocks.validate()
}

private fun List<ChannelBlock>.validate() {
    for (block in this) {
        demand(block.startMinute in 0..1439) { "A block has to start between 00:00 and 23:59." }
        val name = "The block at ${clock(block.startMinute)}"
        demand(block.minutes in 1..1440) { "$name can take 1 to 1440 minutes." }
        demand(block.label.length <= 100) { "$name can have a label with up to 100 characters." }
        demand(block.titles.size <= 1000 && block.titles.areShort()) { "$name can have up to 1000 titles." }
        demand(block.days.all { it in 1..7 }) { "$name has an unknown weekday." }
        val date = block.date
        demand(date != null || block.days.isNotEmpty()) { "Choose the days of the block at ${clock(block.startMinute)}." }
        demand(date == null || runCatching { LocalDate.parse(date) }.isSuccess) {
            "$name needs a date like 2027-01-31."
        }
    }
    for ((left, right) in weekly().zipWithNext()) {
        demand(left.end <= right.start) {
            "The blocks at ${clock(left.block.startMinute)} and ${clock(right.block.startMinute)} overlap."
        }
    }
    for ((left, right) in dated().zipWithNext()) {
        demand(left.end <= right.start) {
            "The blocks on ${left.block.date} at ${clock(left.block.startMinute)} and on " +
                "${right.block.date} at ${clock(right.block.startMinute)} overlap."
        }
    }
}

/** What somebody has chosen, in that order. */
private class Picks(
    ids: Collection<String>,
    groups: Map<String, List<String>>,
) {
    private val direct = ids.toSet()
    private val ranks = mutableMapOf<String, Int>().also { ranks ->
        ids.flatMap { groups[it] ?: listOf(it) }.forEach { ranks.putIfAbsent(it, ranks.size) }
    }

    operator fun contains(program: Program): Boolean = program.ids.any(ranks::containsKey)

    fun rank(program: Program): Int? = program.ids.mapNotNull(ranks::get).minOrNull()

    /** False when it's only in a chosen collection or playlist. */
    fun isNamed(program: Program): Boolean = program.ids.any(direct::contains)

    fun hasFile(program: Program): Boolean = "file:${program.file}" in ranks
}

/**
 * A list that is played over and over, sorted by [key].
 *
 * @param isOrdered whether what doesn't fit is waited for instead of passed over, unless it's too long for the whole block.
 */
private class Queue(
    ids: Collection<String>,
    private val isOrdered: Boolean,
    private val isShuffled: Boolean,
    private val key: (id: String, cycle: Int) -> String,
) {
    private class Order(
        val keys: List<String>,
        val ids: List<String>,
    )

    private val ids = ids.toSet()
    private val orders = mutableMapOf<Int, Order>()

    operator fun contains(id: String): Boolean = id in ids

    private fun order(cycle: Int): Order =
        orders.getOrPut(if (isShuffled) cycle else 0) {
            val sorted = ids.map { key(it, cycle) to it }.sortedBy { it.first }
            Order(sorted.map { it.first }, sorted.map { it.second })
        }

    /** How many of this cycle are over. */
    private fun count(mark: Mark): Int {
        val place = if (mark.item in ids) key(mark.item, mark.cycle) else mark.place
        val index = order(mark.cycle).keys.binarySearch(place)
        return if (index >= 0) index + 1 else -index - 1
    }

    /** The rest of this cycle, and the next one. */
    private fun following(mark: Mark?): Pair<List<String>, List<String>> {
        if (mark == null) return order(0).ids to emptyList()
        val present = order(mark.cycle).ids
        return present.subList(count(mark), present.size) to order(mark.cycle + 1).ids
    }

    /** The same place as [mark] has in the [old] list, whose order can be another one. */
    fun takeOver(
        mark: Mark,
        old: Queue,
    ): Mark {
        val item = mark.item.takeIf(ids::contains)
            ?: old
                .order(mark.cycle)
                .ids
                .take(old.count(mark))
                .lastOrNull(ids::contains)
            ?: return mark.copy(place = "")
        return mark.copy(item = item, place = key(item, mark.cycle))
    }

    fun startAfter(id: String): Mark = Mark(id, key(id, 0))

    /** What is on last isn't repeated while something else fits. */
    fun next(
        mark: Mark?,
        canWait: Boolean = true,
        isTooLong: (String) -> Boolean = { false },
        fits: (String) -> Boolean,
    ): String? {
        val (rest, again) = following(mark)
        val due = mark?.due.orEmpty().filter(ids::contains)
        val all = due.asSequence() + rest.asSequence() + again.asSequence()
        if (isOrdered && canWait) return all.firstOrNull { !isTooLong(it) }?.takeIf(fits)
        return all.firstOrNull { it != mark?.latest && fits(it) } ?: mark?.latest?.takeIf { it in ids && fits(it) }
    }

    fun after(
        mark: Mark?,
        id: String,
        isTooLong: (String) -> Boolean = { false },
    ): Mark {
        val (rest, again) = following(mark)
        val isNext = id == (rest.firstOrNull() ?: again.firstOrNull())
        if (mark != null && id in mark.due && !isNext) return mark.copy(due = mark.due - id, latest = id)
        val index = rest.indexOf(id)
        val cycle = (mark?.cycle ?: 0) + if (index >= 0) 0 else 1
        val skipped = if (index >= 0) rest.take(index) else rest + again.takeWhile { it != id }
        // In an ordered list, the others that were skipped are new files.
        val passed = if (isOrdered) skipped.filter(isTooLong) else skipped
        val due = (mark?.due.orEmpty().filter(ids::contains) + passed).distinct() - id
        return Mark(id, key(id, cycle), cycle, due)
    }
}

/** The blocks without titles play the same as the time between blocks. */
private const val REGULAR = ""
private const val WHOLE = "*"
private const val MOVIES = "*movies"
private const val SHOWS = "*shows"

private val ChannelBlock.poolKey: String
    get() = if (titles.isEmpty()) REGULAR else UUID.nameUUIDFromBytes(titles.sorted().joinToString("\n").toByteArray()).toString()

/** A week of very short clips is cut off here. */
private const val MAX_SLOTS = 25000

/** Viewers of a longer version than planned miss this much of what follows at most. */
internal const val MAX_LONGER = 2 * MINUTE

/**
 * Plans the airings of a channel. The same library, rotation and time always give the same plan, and viewers don't
 * change it.
 *
 * @param groups the titles of the chosen collections and playlists, by their keys in [channel].
 * @param now dated blocks that are over by then don't count as time for a program.
 */
internal class ChannelSchedule(
    private val channel: ChannelDefinition,
    library: List<Program>,
    private val groups: Map<String, List<String>> = emptyMap(),
    private val now: Long = 0,
) {
    private val isWhole = channel.order == "In order" || channel.order == "Marathon"
    private val included = Picks(channel.include, groups)
    private val blockPicks = channel.blocks.filter { it.titles.isNotEmpty() }.associate { it.poolKey to Picks(it.titles, groups) }
    private val available = Picks(channel.exclude, groups).let { excluded ->
        library.filter {
            it.duration in 1000..DAY && it !in excluded && (channel.libraries.isEmpty() || it.library in channel.libraries)
        }
    }
    private val matched = available.filter { findReason(it) != null }

    /** One file of everything that the channel plays. */
    val matches: List<Program> = matched
        .chooseFiles(Picks(channel.include + channel.blocks.flatMap { it.titles }, groups))
        .map { (included.rank(it) ?: Int.MAX_VALUE) to it }
        .sortedWith(
            compareBy(
                { it.first },
                { it.second.title.lowercase() },
                { it.second.year },
                { it.second.titleId },
                { it.second.season },
                { it.second.number },
            ),
        ).map { it.second }

    private val fillers = findClips(channel.filler).sortedByDescending { it.duration }
    private val bumpers = findClips(channel.bumpers)

    /** By their keys. Blocks with the same titles go on where the last one stopped. */
    private val pools: Map<String, Pool> = buildMap {
        for ((key, picks) in blockPicks) {
            val blocks = channel.blocks.filter { it.poolKey == key }
            put(key, Pool(matched.filter { it in picks }, picks, blocks.coming().ifEmpty { blocks }.findRoom()))
        }
        val open = channel.blocks.filter { it.titles.isEmpty() }
        if (channel.continuous || open.isNotEmpty()) {
            val regular = matched.filter { it in included || findRule(it) != null }
            val programs = if (open.isEmpty()) regular else regular.ifEmpty { matched }
            val blocks = open.coming().ifEmpty { if (channel.continuous) emptyList() else open }
            put(REGULAR, Pool(programs, included, maxOf(findRegularRoom(), blocks.findRoom())))
        }
    }

    private val blockTitles = channel.blocks.associate { it.poolKey to it.titles.toSet() }

    /** The names of what is longer than all the time it could ever get. */
    val omitted: List<String> = run {
        val programs = pools.values.flatMap { it.items.values }
        val played = programs.flatMap { it.also + it.itemId }.toSet()
        val titles = programs.map { it.titleId }.toSet()
        pools.values
            .flatMap { it.tooLong }
            .filterNot { played.containsAll(it.also + it.itemId) }
            .groupBy { it.titleId }
            .values
            .flatMap { items ->
                val isWhole = items.first().titleId !in titles
                if (isWhole) listOf(items.first().title) else items.map { listOfNotNull(it.title, it.episode).joinToString(" · ") }
            }.distinct()
    }

    /** Everything that can be in a plan, by its file. */
    val files: Map<String, Program> = (pools.values.flatMap { it.items.values } + fillers + bumpers).associateBy { it.file }

    private fun findClips(ids: List<String>): List<Program> {
        val picks = Picks(ids, groups)
        return available.filter { it in picks }.chooseFiles(picks).sortedBy { picks.rank(it) }
    }

    /** Why the channel plays it, null if it doesn't. */
    fun findReason(program: Program): String? {
        if ((channel.format == "Shows" && program.movie) || (channel.format == "Movies" && !program.movie)) return null
        if (program in included) return if (included.isNamed(program)) "Added by you" else "Collection or playlist"
        if (blockPicks.values.any { program in it }) return "Scheduled block"
        return findRule(program)
    }

    private fun findRule(program: Program): String? {
        if (!channel.specials && program.season == 0) return null
        if (program.genres.any(channel.excludedGenres::contains) || !program.genres.containsAll(channel.requiredGenres)) return null
        val rule = channel.template ?: return if (channel.requiredGenres.isEmpty()) null else "Genre"
        if (!program.matches(rule)) return null
        return if (rule.networks.isEmpty()) rule.name else "Network · ${rule.name}"
    }

    /** One version of everything, and no single episodes that are also in a chosen file with several. */
    private fun List<Program>.chooseFiles(picks: Picks): List<Program> {
        val chosen = sortedWith(compareBy({ !picks.hasFile(it) }, { -it.also.size })).distinctBy { it.itemId }
        val covered = chosen.flatMap { it.also }.groupingBy { it }.eachCount()
        return chosen.filterNot { program -> program.itemId in covered && program.also.all { covered.getValue(it) > 1 } }
    }

    /** Without the dated ones that are over. */
    private fun List<ChannelBlock>.coming(): List<ChannelBlock> {
        val zone = ZoneId.of(channel.zone)
        val over = dated().filter { it.end.toEndMillis(zone) <= now }.map { it.block }
        return this - over.toSet()
    }

    private fun List<ChannelBlock>.findRoom(): Long = (maxOfOrNull { it.minutes } ?: 0) * MINUTE

    /** The longest time that starts between two blocks and ends with an exact one. */
    private fun findRegularRoom(): Long {
        if (!channel.continuous) return 0
        val week = channel.blocks.weekly()
        if (week.none { it.block.exact }) return Long.MAX_VALUE
        val twice = week + week.drop(1).map { it.copy(start = it.start + WEEK_MINUTES) }
        val rooms = twice.indices.take(week.size - 1).filter { twice[it + 1].start > twice[it].end }.map { index ->
            twice.drop(index + 1).first { it.block.exact }.start - twice[index].end
        }
        return (rooms.maxOrNull() ?: 0) * MINUTE
    }

    /** What follows after [slots], which were on since the time of [rotation]. */
    fun replay(
        rotation: Rotation,
        slots: List<Slot>,
    ): Rotation {
        val end = slots.lastOrNull()?.end ?: return rotation
        val progress = Progress(rotation, channel.windows(slots.first().start, end))
        slots.forEach(progress::add)
        return progress.toRotation(end)
    }

    /**
     * The [rotation] of the [old] schedule for this one, so that an edit of the channel doesn't move its shows. A block
     * with other titles than before goes on where the most similar old one stopped.
     */
    fun takeOver(
        rotation: Rotation,
        old: ChannelSchedule,
    ): Rotation {
        val states = rotation.pools.toMutableMap()
        for ((key, pool) in pools) {
            val titles = blockTitles[key].orEmpty()

            fun countShared(other: String): Int = old.blockTitles[other].orEmpty().count(titles::contains)
            val source = if (key in old.pools) {
                key
            } else {
                old.pools.keys
                    .filter { it in rotation.pools && countShared(it) > 0 }
                    .maxWithOrNull(compareBy({ countShared(it) }, { rotation.pools.getValue(it).until }))
            }
            if (source == null) continue
            val state = rotation.pools[source] ?: continue
            val oldPool = old.pools.getValue(source)
            val marks = state.marks.mapValues { (name, mark) -> pool.takeOver(name, mark, oldPool) }
            val moved = if (isWhole != old.isWhole) pool.findMarks(rotation.last) else emptyMap()
            states[key] = state.copy(marks = rotation.pools[key]?.marks.orEmpty() + marks + moved)
        }
        return rotation.copy(pools = states)
    }

    /**
     * The airings from [from] to [until] without gaps, where the last one can end later.
     *
     * @param before what ends at [from].
     */
    fun plan(
        rotation: Rotation,
        from: Long,
        until: Long,
        before: Slot? = null,
    ): List<Slot> {
        if (from >= until) return emptyList()
        val progress = Progress(rotation, channel.windows(from, until))
        val slots = mutableListOf<Slot>()
        var time = from
        while (time < until && slots.size < MAX_SLOTS) {
            val slot = progress.next(time, until, slots.lastOrNull() ?: before)
            check(slot.end > time)
            slots.add(slot)
            progress.add(slot)
            time = slot.end
        }
        return slots
    }

    private inner class Progress(
        rotation: Rotation,
        private val windows: List<Window>,
    ) {
        private var index = 0
        private val states = rotation.pools.toMutableMap()
        val last = rotation.last.toMutableMap()
        private val clips = rotation.clips.toMutableMap()
        private var isBumperDue = rotation.isBumperDue

        fun toRotation(time: Long) =
            Rotation(
                // A block or the time between blocks can come back.
                states.filter { (key, state) -> key in pools || state.until > time - 30 * DAY },
                last.filterValues { it > time - 7 * DAY },
                clips.filterValues { it > time - 30 * DAY },
                isBumperDue,
            )

        /** Those that aren't over at [time], which never goes back. */
        private fun windowsAt(time: Long): List<Window> {
            while (index < windows.size && windows[index].end <= time) index++
            return windows.subList(index, windows.size)
        }

        fun add(slot: Slot) {
            isBumperDue = slot.pool != null
            val item = slot.item ?: return
            if (slot.pool == null) {
                clips[item] = slot.end
                return
            }
            last[item] = slot.end
            val pool = pools[slot.pool] ?: return
            // Without what was deleted since then, the next one is still the same.
            val program = pool.items[item] ?: return
            val window = windowsAt(slot.start).firstOrNull()?.takeIf { it.start <= slot.start }
            states[slot.pool] = pool.after(states[slot.pool] ?: PoolState(), program, slot.end, window?.length ?: Long.MAX_VALUE)
        }

        fun fits(
            program: Program,
            time: Long,
            room: Long,
        ): Boolean = program.duration <= room && (last[program.itemId]?.let { it + channel.cooldownMinutes * MINUTE <= time } ?: true)

        private fun List<Program>.nextClip(room: Long): Program? = filter { it.duration <= room }.minByOrNull { clips[it.itemId] ?: 0L }

        fun next(
            time: Long,
            until: Long,
            before: Slot?,
        ): Slot {
            val windows = windowsAt(time)
            val active = windows.firstOrNull()?.takeIf { it.start <= time }
            val exactStart = windows.firstOrNull { it.start > time && it.block.exact }?.start ?: Long.MAX_VALUE
            val boundary = active?.end ?: windows.firstOrNull()?.start ?: until
            // A block that starts late still has time for a program that takes all of it.
            val isLate = active != null && !active.block.exact && time > active.start && before != null && before.start < active.start
            val end = when {
                active == null -> exactStart
                isLate -> minOf(time + active.length, maxOf(active.end, exactStart))
                else -> active.end
            }
            val key = active?.block?.poolKey ?: REGULAR
            val pool = pools[key].takeIf { active != null || channel.continuous }
            val program = pool?.choose(this, states[key] ?: PoolState(), time, end - time, active?.length ?: Long.MAX_VALUE)
            if (program != null) {
                val bumper = if (isBumperDue && !isLate && time != active?.start) bumpers.nextClip(end - time - program.duration) else null
                return bumper?.toSlot(time) ?: program.toSlot(time, key)
            }
            if (pool != null && pool.items.isNotEmpty()) fillers.nextClip(boundary - time)?.let { return it.toSlot(time) }
            val repeat = pool
                ?.items
                ?.keys
                ?.mapNotNull { last[it] }
                ?.map { it + channel.cooldownMinutes * MINUTE }
                ?.filter { it > time }
                ?.minOrNull()
            return Slot(time, minOf(boundary, repeat ?: boundary, until))
        }

        private fun Program.toSlot(
            time: Long,
            pool: String? = null,
        ) = Slot(time, time + duration, file, itemId, pool)
    }

    /** Programs that are played in turns. [room] is the longest time that they ever get. */
    private inner class Pool(
        programs: List<Program>,
        private val picks: Picks,
        room: Long,
    ) {
        /** By their item. Without those that would be waited for forever. */
        val items: Map<String, Program> = programs.filter { it.duration <= room }.chooseFiles(picks).associateBy { it.itemId }

        /** Nothing when there is no time at all, as the length doesn't matter then. */
        val tooLong: List<Program> = if (room > 0) programs.filter { it.duration > room }.chooseFiles(picks) else emptyList()

        private val isShuffled = channel.order == "Shuffle"
        private val titles = items.values.groupBy { it.titleId }
        private val titlePlaces = titles.mapValues { (_, list) -> place(list.minOf { rank(it) }) + list.first().titlePlace() }
        private val whole = Queue(if (isWhole) items.keys else emptySet(), isOrdered = true, isShuffled = false) { id, _ ->
            val program = items.getValue(id)
            val isByTitle = channel.order == "Marathon"
            val title = if (isByTitle) titlePlaces.getValue(program.titleId) else place(rank(program)) + program.titlePlace()
            title + program.episodePlace()
        }
        private val movies = queue(items.values.filter { it.movie }.map { it.itemId }) {
            titlePlaces.getValue(items.getValue(it).titleId) + it
        }
        private val showTitles = titles.filterValues { !it.first().movie }
        private val shows = queue(showTitles.keys) { titlePlaces.getValue(it) }
        private val episodes = showTitles.mapValues { (_, list) ->
            queue(list.map { it.itemId }, isOrdered = !isShuffled) { items.getValue(it).episodePlace() }
        }

        private fun queue(
            ids: Collection<String>,
            isOrdered: Boolean = false,
            sortKey: (String) -> String,
        ) = Queue(ids, isOrdered, isShuffled) { id, cycle ->
            if (isShuffled) UUID.nameUUIDFromBytes("${channel.id}\n$cycle\n$id".toByteArray()).toString() else sortKey(id)
        }

        private fun rank(program: Program): Int = picks.rank(program) ?: 999_999

        private fun place(number: Int): String = number.toString().padStart(6, '0') + "\t"

        private fun Program.titlePlace(): String = "${title.lowercase()}\t${place(year ?: 999_999)}$titleId\t"

        private fun Program.episodePlace(): String = place(season ?: 999_999) + place(number ?: 999_999) + itemId

        private fun turns(show: String): Int = channel.turns * (channel.weights[show] ?: 1)

        private fun findQueue(name: String): Queue? =
            when (name) {
                WHOLE -> whole
                MOVIES -> movies
                SHOWS -> shows
                else -> episodes[name]
            }

        /** Goes on after what was on last. One list for everything and one for each show don't know each other's marks. */
        fun findMarks(last: Map<String, Long>): Map<String, Mark> =
            (episodes + mapOf(WHOLE to whole, MOVIES to movies))
                .mapNotNull { (name, queue) ->
                    last.keys
                        .filter(queue::contains)
                        .maxByOrNull(last::getValue)
                        ?.let { name to queue.startAfter(it) }
                }.toMap()

        fun takeOver(
            name: String,
            mark: Mark,
            old: Pool,
        ): Mark {
            val queue = findQueue(name) ?: return mark
            return queue.takeOver(mark, old.findQueue(name) ?: return mark)
        }

        /** @param length of the whole block, of which [room] is left. */
        fun choose(
            progress: Progress,
            state: PoolState,
            time: Long,
            room: Long,
            length: Long,
        ): Program? {
            val fits = { id: String -> progress.fits(items.getValue(id), time, room) }
            val isTooLong = { id: String -> items.getValue(id).duration > length }
            // After a week without any program, what doesn't fit is passed over instead.
            val canWait = state.until == 0L || time - state.until <= 7 * DAY
            val lastShow = state.marks[SHOWS]?.latest
            val justOn = lastShow?.takeIf { state.episodes > 0 }?.let { state.marks[it]?.latest }

            fun episode(show: String) = episodes[show]?.next(state.marks[show], canWait, isTooLong, fits)

            fun otherEpisode(show: String) = episode(show)?.takeIf { it != justOn }

            fun movie() = movies.next(state.marks[MOVIES], fits = fits)

            val id = if (isWhole) {
                whole.next(state.marks[WHOLE], canWait, isTooLong, fits)
            } else {
                (if (state.episodes >= channel.movieEvery) movie() else null)
                    ?: lastShow?.takeIf { state.run < turns(it) }?.let { otherEpisode(it) }
                    ?: shows.next(state.marks[SHOWS]) { otherEpisode(it) != null }?.let { otherEpisode(it) }
                    ?: movie()
                    ?: lastShow?.let { episode(it) }
            }
            return id?.let { items.getValue(it) }
        }

        fun after(
            state: PoolState,
            program: Program,
            end: Long,
            length: Long,
        ): PoolState {
            val marks = state.marks
            val isTooLong = { id: String -> items.getValue(id).duration > length }
            if (isWhole) return state.copy(marks = marks + (WHOLE to whole.after(marks[WHOLE], program.itemId, isTooLong)), until = end)
            if (program.movie) {
                return state.copy(marks = marks + (MOVIES to movies.after(marks[MOVIES], program.itemId)), episodes = 0, until = end)
            }
            val show = program.titleId
            val isSameTurn = marks[SHOWS]?.latest == show && state.run < turns(show)
            val episode = show to episodes.getValue(show).after(marks[show], program.itemId, isTooLong)
            return PoolState(
                marks = (if (isSameTurn) marks else marks + (SHOWS to shows.after(marks[SHOWS], show))) + episode,
                run = if (isSameTurn) state.run + 1 else 1,
                episodes = state.episodes + 1,
                until = end,
            )
        }
    }
}
