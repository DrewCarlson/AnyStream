/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.db.statistics

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.UserId
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import anystream.models.api.StatsReason

/** For everything that isn't known in the columns of [Plays]. */
internal const val UNKNOWN = -1

/** Where an entry is stored. */
internal enum class PlaySource {
    VIDEO,
    MUSIC,
    AUDIOBOOK,

    /** Only known as watched on another server. */
    IMPORTED,
}

/** What was played: a movie, an episode, a track or an audiobook. */
internal class PlayedItem(
    val id: MetadataId,
    /** The position in [Plays.titles]. */
    val title: Int,
    val name: String,
    val season: Int?,
    val episode: Int?,
    /** Only for files with several episodes. */
    val lastEpisode: Int?,
) {
    /** The numbers of its episodes, empty when there are none. */
    val episodes: IntRange get() = if (episode == null) IntRange.EMPTY else episode..maxOf(episode, lastEpisode ?: episode)
}

/** What it counts for: a movie, a show, an album or an audiobook. */
internal class PlayedTitle(
    val id: MetadataId,
    val kind: StatsKind,
    val name: String,
    /** The artist or authors. */
    val creator: String?,
    val year: Int?,
    /** Whether the server still knows it. */
    val exists: Boolean,
    /** Positions in [Plays.genres]. */
    val genres: IntArray,
)

/**
 * The history of one user or the whole server, sorted by time. It is kept in columns of numbers, as everything that can
 * be asked about it reads all of it: half a million entries need 25 MB and some milliseconds that way.
 */
internal class Plays(
    val size: Int,
    /** Of [PlaySource]. */
    val source: ByteArray,
    /** In its table. Entries that start at the same time are sorted by their source and this. */
    val id: IntArray,
    /** In milliseconds since 1970. */
    val start: LongArray,
    /** In milliseconds, without pauses. */
    val played: IntArray,
    /** In milliseconds from the start to the end. */
    val span: IntArray,
    val isComplete: BooleanArray,
    val user: IntArray,
    val item: IntArray,
    val device: IntArray,
    val library: IntArray,
    /** Of [StatsMethod]. */
    val method: ByteArray,
    /** One bit for each [StatsReason], only of what was transcoded. */
    val reasons: ByteArray,
    /** 1 when it was played outside the home network. */
    val remote: ByteArray,
    val users: List<UserId>,
    val items: List<PlayedItem>,
    val titles: List<PlayedTitle>,
    val devices: List<String>,
    val libraries: List<LibraryId>,
    val genres: List<String>,
    /** The servers from which entries were imported, by their [id]. */
    val importedFrom: List<String>,
) {
    fun titleOf(row: Int): Int = items[item[row]].title

    fun kindOf(row: Int): StatsKind = titles[titleOf(row)].kind

    fun endOf(row: Int): Long = start[row] + span[row]

    fun isFrom(
        row: Int,
        source: PlaySource,
    ): Boolean = this.source[row] == source.ordinal.toByte()

    /** The largest id of a [source], 0 without any. */
    fun lastId(source: PlaySource): Int {
        var last = 0
        for (row in 0..<size) if (isFrom(row, source)) last = maxOf(last, id[row])
        return last
    }

    /** The same entries, of which some have gone on in the meantime. */
    fun with(changes: Map<PlaySource, Map<Int, PlayChange>>): Plays {
        if (changes.values.all { it.isEmpty() }) return this
        val (played, span, isComplete) = Triple(played.clone(), span.clone(), isComplete.clone())
        val (method, reasons) = method.clone() to reasons.clone()
        for (row in 0..<size) {
            val change = changes[PlaySource.entries[source[row].toInt()]]?.get(id[row]) ?: continue
            played[row] = change.played
            span[row] = change.span
            isComplete[row] = change.isComplete
            method[row] = change.method
            reasons[row] = change.reasons
        }
        return Plays(
            size,
            source,
            id,
            start,
            played,
            span,
            isComplete,
            user,
            item,
            device,
            library,
            method,
            reasons,
            remote,
            users,
            items,
            titles,
            devices,
            libraries,
            genres,
            importedFrom,
        )
    }
}

/** With the entries of [newer], which also knows the latest names. */
internal operator fun Plays.plus(newer: Plays): Plays {
    if (newer.size == 0) return this
    val users = Merged(users, newer.users) { it }
    val devices = Merged(devices, newer.devices) { it }
    val libraries = Merged(libraries, newer.libraries) { it }
    val genres = Merged(genres, newer.genres) { it }
    val titles = Merged(titles, newer.titles, { it.withGenres(genres) }) { it.id }
    val items = Merged(items, newer.items, { it.withTitle(titles.numbers[it.title]) }) { it.id }

    // Both are sorted. Positions in the newer ones are negative.
    val rows = IntArray(size + newer.size)
    var (index, next) = 0 to 0
    for (row in rows.indices) {
        val isNewer = index == size || (next < newer.size && newer.isBefore(next, this, index))
        rows[row] = if (isNewer) next++.inv() else index++
    }

    fun ints(
        column: (Plays) -> IntArray,
        numbers: IntArray? = null,
    ): IntArray {
        val (old, new) = column(this) to column(newer)
        return IntArray(rows.size) { index ->
            val row = rows[index]
            if (row >= 0) old[row] else new[row.inv()].let { if (numbers == null || it == UNKNOWN) it else numbers[it] }
        }
    }

    fun bytes(column: (Plays) -> ByteArray): ByteArray {
        val (old, new) = column(this) to column(newer)
        return ByteArray(rows.size) { index -> rows[index].let { if (it >= 0) old[it] else new[it.inv()] } }
    }
    return Plays(
        size = rows.size,
        source = bytes(Plays::source),
        id = ints(Plays::id),
        start = LongArray(rows.size) { index -> rows[index].let { if (it >= 0) start[it] else newer.start[it.inv()] } },
        played = ints(Plays::played),
        span = ints(Plays::span),
        isComplete = BooleanArray(rows.size) { index -> rows[index].let { if (it >= 0) isComplete[it] else newer.isComplete[it.inv()] } },
        user = ints(Plays::user, users.numbers),
        item = ints(Plays::item, items.numbers),
        device = ints(Plays::device, devices.numbers),
        library = ints(Plays::library, libraries.numbers),
        method = bytes(Plays::method),
        reasons = bytes(Plays::reasons),
        remote = bytes(Plays::remote),
        users = users.values,
        items = items.values,
        titles = titles.values,
        devices = devices.values,
        libraries = libraries.values,
        genres = genres.values,
        // They are always read together.
        importedFrom = importedFrom,
    )
}

private fun Plays.isBefore(
    row: Int,
    other: Plays,
    otherRow: Int,
): Boolean =
    if (start[row] != other.start[otherRow]) {
        start[row] < other.start[otherRow]
    } else {
        source[row] < other.source[otherRow] || (source[row] == other.source[otherRow] && id[row] < other.id[otherRow])
    }

private fun PlayedTitle.withGenres(genres: Merged<String, String>) =
    PlayedTitle(id, kind, name, creator, year, exists, IntArray(this.genres.size) { genres.numbers[this.genres[it]] })

private fun PlayedItem.withTitle(title: Int) = PlayedItem(id, title, name, season, episode, lastEpisode)

/** The [old] values keep their positions, unless a newer one with the same key replaces them there. */
private class Merged<T, K>(
    old: List<T>,
    new: List<T>,
    convert: (T) -> T = { it },
    key: (T) -> K,
) {
    val values: List<T>

    /** Where the new values are now. */
    val numbers = IntArray(new.size)

    init {
        val merged = old.toMutableList()
        val known = HashMap<K, Int>(old.size * 2)
        old.forEachIndexed { index, value -> known[key(value)] = index }
        new.forEachIndexed { index, value ->
            val number = known[key(value)]
            if (number == null) merged += convert(value) else merged[number] = convert(value)
            numbers[index] = number ?: (merged.size - 1)
        }
        values = merged
    }
}

/** What can change about an entry while it is played. */
internal data class PlayChange(
    val played: Int,
    val span: Int,
    val isComplete: Boolean,
    val method: Byte,
    val reasons: Byte,
)

internal val PlaybackMethod.group: StatsMethod
    get() = when (this) {
        PlaybackMethod.DIRECT -> StatsMethod.DIRECT
        PlaybackMethod.HLS_COPY -> StatsMethod.STREAM
        PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL -> StatsMethod.TRANSCODE
    }

internal val PlaybackReason.group: StatsReason
    get() = when (this) {
        PlaybackReason.VIDEO_CODEC, PlaybackReason.VIDEO_PROFILE, PlaybackReason.VIDEO_LEVEL, PlaybackReason.VIDEO_BIT_DEPTH,
        PlaybackReason.VIDEO_SIZE, PlaybackReason.VIDEO_DYNAMIC_RANGE, PlaybackReason.VIDEO_TAG, PlaybackReason.VIDEO_INTERLACED,
        PlaybackReason.VIDEO_ROTATION,
        -> StatsReason.VIDEO

        PlaybackReason.AUDIO_CODEC, PlaybackReason.AUDIO_PROFILE, PlaybackReason.AUDIO_CHANNELS, PlaybackReason.AUDIO_TRACK,
        PlaybackReason.AUDIO_MODE,
        -> StatsReason.AUDIO

        PlaybackReason.SUBTITLES, PlaybackReason.STREAMED_SUBTITLES -> StatsReason.SUBTITLES

        PlaybackReason.BANDWIDTH_LIMIT -> StatsReason.BANDWIDTH

        PlaybackReason.QUALITY -> StatsReason.QUALITY

        PlaybackReason.CONTAINER, PlaybackReason.KEYFRAMES -> StatsReason.FORMAT

        PlaybackReason.PLAYER_FAILED -> StatsReason.PLAYER
    }

/** Those of a column with their names, without what only newer versions know. */
internal fun parseReasons(names: String?): Set<StatsReason> =
    names
        ?.split(',')
        .orEmpty()
        .mapNotNull { name -> PlaybackReason.entries.find { it.name == name }?.group }
        .toSet()

internal val StatsReason.bit: Int get() = 1 shl ordinal
