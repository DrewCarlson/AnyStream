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
import anystream.models.UserId
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.ResultSet
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** Rows that are sorted by one number each, which has room for 41 bits of time and 22 bits of position. */
private const val POSITION_BITS = 22
private const val MAX_ROWS = 1 shl POSITION_BITS

/** An entry that ended longer ago doesn't go on anymore, except after a very long pause. */
private val MAX_PAUSE = 1.days

/** The same title in this time is the same play, once here and once on the other server. */
internal val SAME_PLAY = 1.days

/**
 * Whether something that was [imported] is the same play as an [other] one of the same title. Both are from the start to
 * the end in milliseconds.
 */
internal fun isSamePlay(
    imported: LongRange,
    other: LongRange,
): Boolean {
    val near = SAME_PLAY.inWholeMilliseconds
    return imported.last in other.first - near..other.last + near || abs(imported.first - other.first) <= near
}

/** Imported without a time. */
private const val UNKNOWN_TIME = "1971"

/** Text and not a time, as SQLite only knows it in seconds otherwise. */
private fun millis(column: String) = "CAST(round(unixepoch($column, 'subsec') * 1000) AS INTEGER)"

/** Gives equal values the same number, in the order in which they come. */
private class Numbers<T> {
    private val numbers = HashMap<T, Int>()
    val values = ArrayList<T>()

    operator fun get(value: T?): Int =
        if (value == null) {
            UNKNOWN
        } else {
            numbers.getOrPut(value) {
                values += value
                values.size - 1
            }
        }
}

private class Row(
    val source: PlaySource,
    val id: Int,
    val user: Int,
    val item: Int,
    val start: Long,
    val played: Int,
    val span: Int,
    val isComplete: Boolean = false,
    val device: Int = UNKNOWN,
    val library: Int = UNKNOWN,
    val method: Byte = UNKNOWN.toByte(),
    val reasons: Byte = 0,
    val remote: Byte = UNKNOWN.toByte(),
)

private class ItemInfo(
    val titleId: String,
    val name: String?,
    /** Of the title when the entry was written, null to use the one that it has now. */
    val titleName: String?,
    val isEpisode: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
    val lastEpisode: Int? = null,
)

/**
 * What tells that entries were added or removed. Not that one goes on, which happens every few seconds while something
 * is played.
 */
internal data class HistoryVersion(
    val counts: Map<PlaySource, List<Long>>,
    val changedTitles: Long,
) {
    /** How many entries were added since the [earlier] one, null when something else has happened too. */
    fun countNew(earlier: HistoryVersion): Long? {
        if (changedTitles != earlier.changedTitles) return null
        if (counts[PlaySource.IMPORTED] != earlier.counts[PlaySource.IMPORTED]) return null
        return (counts - PlaySource.IMPORTED).entries.sumOf { (source, count) -> count[0] - earlier.counts.getValue(source)[0] }
    }
}

/**
 * Reads the history of [userId], or without music and audiobooks the one of all users when it is null. It can only be
 * loaded once, everything else has to be read afterwards.
 */
internal class PlayLoader(
    private val connection: Connection,
    private val userId: UserId?,
) {
    private val whereUser = if (userId == null) "" else "WHERE user_id = ?"

    private fun whereNew(after: Int) = if (userId == null) "WHERE id > $after" else "$whereUser AND id > $after"

    private val ownParameters = listOfNotNull(userId?.value)
    private val users = Numbers<String>()
    private val items = Numbers<String>()
    private val devices = Numbers<String>()
    private val libraries = Numbers<String>()

    /** The other servers, by the id of what was imported. */
    private val importedFrom = ArrayList<String>()

    fun readVersion(changedTitles: Long): HistoryVersion {
        val counts = buildMap {
            put(PlaySource.VIDEO, count("count(*), max(id)", "playback_history"))
            if (userId != null) {
                put(PlaySource.MUSIC, count("count(*), max(id)", "music_listen"))
                put(PlaySource.AUDIOBOOK, count("count(*), max(id)", "audiobook_listen"))
            }
            put(PlaySource.IMPORTED, count("count(*), sum(is_in_history), max(unixepoch(changed_at))", "imported_state"))
        }
        return HistoryVersion(counts, changedTitles)
    }

    private fun count(
        columns: String,
        table: String,
    ): List<Long> =
        query("SELECT $columns FROM $table $whereUser", ownParameters) { row -> (1..row.metaData.columnCount).map(row::getLong) }.single()

    /** The entries that may have gone on since they were loaded, by their source and id. */
    fun readChanges(plays: Plays): Map<PlaySource, Map<Int, PlayChange>> {
        val last = (0..<plays.size).maxOfOrNull(plays::endOf) ?: return emptyMap()
        val recent = (0..<plays.size)
            .filter { row -> !plays.isFrom(row, PlaySource.IMPORTED) && plays.endOf(row) >= last - MAX_PAUSE.inWholeMilliseconds }
            .groupBy { row -> PlaySource.entries[plays.source[row].toInt()] }
        return recent.mapValues { (source, rows) ->
            val known = rows.associate { row ->
                plays.id[row] to
                    PlayChange(plays.played[row], plays.span[row], plays.isComplete[row], plays.method[row], plays.reasons[row])
            }
            val select = if (source == PlaySource.VIDEO) SELECT_VIDEOS else selectListens(source)
            query("$select WHERE id IN (SELECT value FROM json_each(?))", listOf(known.keys.joinToString(",", "[", "]"))) { result ->
                if (source == PlaySource.VIDEO) result.toVideo() else result.toListen(source)
            }.associate { row -> row.id to PlayChange(row.played, row.span, row.isComplete, row.method, row.reasons) }
                .filter { (id, change) -> known[id] != change }
        }
    }

    /** Only what was added after the [known] ones, without what was imported. */
    fun loadAfter(known: Plays): Plays = load(known::lastId, withImported = false)

    fun load(): Plays = load({ 0 }, withImported = true)

    private fun load(
        lastId: (PlaySource) -> Int,
        withImported: Boolean,
    ): Plays {
        val videos = Videos(lastId(PlaySource.VIDEO))
        val others = ArrayList<Row>()
        val infos = HashMap<Int, ItemInfo>()
        if (userId != null) {
            others += readListens(PlaySource.MUSIC, lastId(PlaySource.MUSIC))
            others += readListens(PlaySource.AUDIOBOOK, lastId(PlaySource.AUDIOBOOK))
        }
        if (withImported) others += readImported(videos, infos)
        infos += readVideoInfos(videos.newest)
        infos +=
            readAudioInfos(others.filter { it.source == PlaySource.MUSIC || it.source == PlaySource.AUDIOBOOK }.map { it.item }.toSet())
        return build(videos.rows, others, infos)
    }

    private fun build(
        videos: List<Row>,
        others: List<Row>,
        infos: Map<Int, ItemInfo>,
    ): Plays {
        // Something can have been removed between two queries.
        val rows = (videos + others).filter { it.item in infos }
        check(rows.size < MAX_ROWS) { "The history has too many entries" }
        val order = LongArray(rows.size) { (rows[it].start shl POSITION_BITS) or it.toLong() }.apply { sort() }

        fun row(index: Int): Row = rows[(order[index] and (MAX_ROWS - 1).toLong()).toInt()]
        val genres = Numbers<String>()
        val (titles, titleNumbers) = readTitles(infos.values, genres)
        return Plays(
            size = rows.size,
            source = ByteArray(rows.size) { row(it).source.ordinal.toByte() },
            id = IntArray(rows.size) { row(it).id },
            start = LongArray(rows.size) { row(it).start },
            played = IntArray(rows.size) { row(it).played },
            span = IntArray(rows.size) { row(it).span },
            isComplete = BooleanArray(rows.size) { row(it).isComplete },
            user = IntArray(rows.size) { row(it).user },
            item = IntArray(rows.size) { row(it).item },
            device = IntArray(rows.size) { row(it).device },
            library = IntArray(rows.size) { row(it).library },
            method = ByteArray(rows.size) { row(it).method },
            reasons = ByteArray(rows.size) { row(it).reasons },
            remote = ByteArray(rows.size) { row(it).remote },
            users = users.values.map(::UserId),
            items = items.values.mapIndexed { index, id ->
                val info = infos[index]
                PlayedItem(
                    id = MetadataId(id),
                    title = titleNumbers[info?.titleId] ?: UNKNOWN,
                    name = info?.name.orEmpty(),
                    season = info?.season,
                    episode = info?.episode,
                    lastEpisode = info?.lastEpisode,
                )
            },
            titles = titles,
            devices = devices.values,
            libraries = libraries.values.map(::LibraryId),
            genres = genres.values,
            importedFrom = importedFrom,
        )
    }

    // What was played

    private inner class Videos(
        after: Int,
    ) {
        val rows = ArrayList<Row>()

        /** The last entry of each item, which has its latest name. */
        val newest = HashMap<Int, Int>()

        init {
            query("$SELECT_VIDEOS ${whereNew(after)} ORDER BY id", ownParameters) { result ->
                val row = result.toVideo()
                rows += row
                newest[row.item] = row.id
            }
        }
    }

    private fun ResultSet.toVideo(): Row {
        val start = getLong(4)
        val played = getLong(5)
        val methodName = getString(11)
        val method = methodName?.let { name -> PlaybackMethod.entries.find { it.name == name }?.group }
        return Row(
            source = PlaySource.VIDEO,
            id = getInt(1),
            user = users[getString(2)],
            item = items[getString(3)],
            start = start,
            played = played.toMillis(),
            span = maxOf(getLong(6) - start, played).toMillis(),
            isComplete = getBoolean(7),
            device = devices[getString(8)],
            library = libraries[getString(9)],
            method = (method?.ordinal ?: UNKNOWN).toByte(),
            reasons = if (method == StatsMethod.TRANSCODE) parseReasons(getString(12)).sumOf { it.bit }.toByte() else 0,
            remote = getInt(10).toByte().takeUnless { wasNull() } ?: UNKNOWN.toByte(),
        )
    }

    private fun readListens(
        source: PlaySource,
        after: Int,
    ): List<Row> = query("${selectListens(source)} ${whereNew(after)} ORDER BY id", ownParameters) { it.toListen(source) }

    private fun selectListens(source: PlaySource): String {
        val (table, end) = if (source == PlaySource.MUSIC) "music_listen" to "NULL" else "audiobook_listen" to millis("ended_at")
        return """
            SELECT id, user_id, metadata_id, ${millis("started_at")}, listened_ms, $end, device,
                   (SELECT min(directory.library_id)
                    FROM media_link
                             JOIN directory ON directory.id = media_link.directory_id
                    WHERE media_link.metadata_id = $table.metadata_id)
            FROM $table
            """.trimIndent()
    }

    private fun ResultSet.toListen(source: PlaySource): Row {
        val start = getLong(4)
        val played = getLong(5)
        return Row(
            source = source,
            id = getInt(1),
            user = users[getString(2)],
            item = items[getString(3)],
            start = start,
            played = played.toMillis(),
            span = maxOf(getLong(6) - start, played).toMillis(),
            device = devices[getString(7)],
            library = libraries[getString(8)],
        )
    }

    /** One finished play for each title, unless there is an entry for it already. */
    private fun readImported(
        videos: Videos,
        infos: MutableMap<Int, ItemInfo>,
    ): List<Row> {
        val imported = ArrayList<Row>()
        query(
            """
            SELECT imported_state.user_id, metadata.id, ${millis("imported_state.changed_at")}, metadata.runtime, metadata.root_id,
                   metadata.title, metadata.parent_index, metadata.`index`,
                   (SELECT min(directory.library_id)
                    FROM media_link
                             JOIN directory ON directory.id = media_link.directory_id
                    WHERE media_link.metadata_id = metadata.id),
                   imported_state.server_id
            FROM imported_state
                     JOIN metadata ON metadata.id = imported_state.metadata_id
            WHERE imported_state.kind = 'WATCHED'
              AND imported_state.is_in_history
              AND imported_state.changed_at > '$UNKNOWN_TIME'
              AND metadata.media_type IN ('MOVIE', 'TV_EPISODE') ${if (userId == null) "" else "AND imported_state.user_id = ?"}
            ORDER BY imported_state.changed_at, imported_state.user_id, metadata.id, imported_state.server_id
            """,
            ownParameters,
        ) { result ->
            val length = result
                .getString(4)
                ?.let(Duration::parseIsoStringOrNull)
                ?.inWholeMilliseconds
                ?.toMillis() ?: 0
            val item = items[result.getString(2)]
            imported += Row(
                source = PlaySource.IMPORTED,
                id = imported.size,
                user = users[result.getString(1)],
                item = item,
                start = result.getLong(3) - length,
                played = length,
                span = length,
                isComplete = true,
                library = libraries[result.getString(9)],
            )
            importedFrom += result.getString(10)
            infos[item] = ItemInfo(
                titleId = result.getString(5) ?: result.getString(2),
                name = result.getString(6),
                titleName = null,
                isEpisode = result.getString(5) != null,
                season = result.getIntOrNull(7),
                episode = result.getIntOrNull(8),
            )
        }
        if (imported.isEmpty()) return imported
        val importedItems = imported.mapTo(HashSet()) { it.item }
        val known = videos.rows.filter { it.item in importedItems }.groupByTo(HashMap()) { it.user to it.item }
        return imported.filter { row ->
            val same = known.getOrPut(row.user to row.item, ::ArrayList)
            val isNew = same.none { isSamePlay(row.time, it.time) }
            // Another server can know it too.
            if (isNew) same += row
            isNew
        }
    }

    private val Row.time: LongRange get() = start..start + span

    // What it was

    private fun readVideoInfos(newest: Map<Int, Int>): Map<Int, ItemInfo> {
        val infos = HashMap<Int, ItemInfo>()
        query(
            """
            SELECT metadata_id, show_id, title, show_title, season, episode, last_episode
            FROM playback_history
            WHERE id IN (SELECT value FROM json_each(?))
            """,
            listOf(newest.values.joinToString(",", "[", "]")),
        ) { row ->
            val id = row.getString(1)
            val showId = row.getString(2)
            infos[items[id]] = ItemInfo(
                titleId = showId ?: id,
                name = row.getString(3),
                titleName = if (showId == null) row.getString(3) else row.getString(4),
                isEpisode = showId != null,
                season = row.getIntOrNull(5),
                episode = row.getIntOrNull(6),
                lastEpisode = row.getIntOrNull(7),
            )
        }
        return infos
    }

    private fun readAudioInfos(used: Set<Int>): Map<Int, ItemInfo> {
        val infos = HashMap<Int, ItemInfo>()
        if (used.isEmpty()) return infos
        query(
            "SELECT id, coalesce(root_id, parent_id, id), title FROM metadata WHERE id IN (SELECT value FROM json_each(?))",
            listOf(used.map(items.values::get).toJson()),
        ) { row -> infos[items[row.getString(1)]] = ItemInfo(row.getString(2), row.getString(3), titleName = null) }
        return infos
    }

    /** All titles, and their numbers by id. */
    private fun readTitles(
        infos: Collection<ItemInfo>,
        genres: Numbers<String>,
    ): Pair<List<PlayedTitle>, Map<String, Int>> {
        val byId = LinkedHashMap<String, ItemInfo>()
        // A copy of the name is only needed for those that are gone.
        infos.forEach { info -> if (byId[info.titleId]?.titleName == null) byId[info.titleId] = info }
        val ids = listOf(byId.keys.toList().toJson())
        val genresOf = HashMap<String, MutableList<Int>>()
        query(
            """
            SELECT DISTINCT metadata_genre.metadata_id, tag.name
            FROM metadata_genre
                     JOIN tag ON tag.id = metadata_genre.genre_id
            WHERE tag.type = 'GENRE'
              AND metadata_genre.metadata_id IN (SELECT value FROM json_each(?))
            """,
            ids,
        ) { row -> genresOf.getOrPut(row.getString(1), ::ArrayList) += genres[row.getString(2)] }

        val titles = HashMap<String, PlayedTitle>()
        query(
            """
            SELECT metadata.id, metadata.title, metadata.media_type, CAST(substr(metadata.first_available_at, 1, 4) AS INTEGER),
                   CASE metadata.media_type
                       WHEN 'MUSIC_ALBUM' THEN coalesce(metadata.original_title, artist.title)
                       WHEN 'AUDIOBOOK' THEN (SELECT authors FROM audiobook_title WHERE metadata_id = metadata.id)
                   END
            FROM metadata
                     LEFT JOIN metadata AS artist ON artist.id = metadata.parent_id
            WHERE metadata.id IN (SELECT value FROM json_each(?))
            """,
            ids,
        ) { row ->
            val id = row.getString(1)
            val kind = when (row.getString(3)) {
                "MUSIC_ALBUM", "MUSIC_ARTIST", "MUSIC_TRACK" -> StatsKind.MUSIC
                "AUDIOBOOK" -> StatsKind.AUDIOBOOKS
                "TV_SHOW", "TV_SEASON", "TV_EPISODE" -> StatsKind.SHOWS
                else -> StatsKind.MOVIES
            }
            val creator = row.getString(5)
            titles[id] = PlayedTitle(
                id = MetadataId(id),
                kind = kind,
                name = row.getString(2) ?: byId[id]?.titleName.orEmpty(),
                creator = if (kind == StatsKind.AUDIOBOOKS) creator?.toNames() else creator,
                year = row.getInt(4).takeIf { it > 0 },
                exists = true,
                genres = genresOf[id].orEmpty().toIntArray(),
            )
        }
        val all = byId.map { (id, info) ->
            titles[id] ?: PlayedTitle(
                id = MetadataId(id),
                kind = if (info.isEpisode) StatsKind.SHOWS else StatsKind.MOVIES,
                name = info.titleName.orEmpty(),
                creator = null,
                year = null,
                exists = false,
                genres = IntArray(0),
            )
        }
        return all to byId.keys.withIndex().associate { (index, id) -> id to index }
    }

    // SQL

    private fun <T> query(
        sql: String,
        parameters: List<String>,
        read: (ResultSet) -> T,
    ): List<T> =
        connection.prepareStatement(sql).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setString(index + 1, value) }
            statement.executeQuery().use { result ->
                buildList { while (result.next()) add(read(result)) }
            }
        }

    private companion object {
        val SELECT_VIDEOS =
            """
            SELECT id, user_id, metadata_id, ${millis("started_at")}, watched_ms, ${millis("ended_at")}, is_complete, device, library_id,
                   is_remote, method, reasons
            FROM playback_history
            """.trimIndent()
    }
}

private fun Long.toMillis(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

private fun ResultSet.getIntOrNull(column: Int): Int? = getInt(column).takeUnless { wasNull() }

private fun List<String>.toJson(): String = Json.encodeToString(this)

private fun String.toNames(): String? = Json.decodeFromString<List<String>>(this).joinToString().ifEmpty { null }
