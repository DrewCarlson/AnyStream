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
package anystream.db

import anystream.models.LibraryId
import anystream.models.MediaKind
import org.jooq.DSLContext
import java.sql.PreparedStatement
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private const val MOVIES = 3_000
private const val SHOWS = 300
private const val EPISODES_PER_SHOW = 40
private const val ALBUMS = 400
private const val TRACKS_PER_ALBUM = 12
private val GENRES = listOf("Drama", "Comedy", "Thriller", "Crime", "Action", "Horror", "Family", "Science Fiction", "Romance", "War")
private val DEVICES = listOf("Living room TV", "Phone", "Tablet", "Browser", "Bedroom TV", "Laptop")

/** Fills a database with years of history, always the same for the same numbers. */
class HistoryGenerator(
    private val db: DSLContext,
    private val now: Instant,
    private val users: Int = 20,
    private val years: Int = 8,
) {
    private val random = Random(42)

    /** The first one has played the most. */
    fun userId(index: Int) = "user-$index"

    /**
     * @param plays of videos by all users.
     * @param listens to tracks, by all users too.
     */
    suspend fun fill(
        plays: Int,
        listens: Int = 0,
    ) {
        val libraryDao = LibraryDao(db)
        val libraries = listOf(MediaKind.MOVIE, MediaKind.TV, MediaKind.MUSIC).associateWith { libraryDao.insertLibrary(it).id }
        val directories = libraries.mapValues { (kind, id) -> libraryDao.insertDirectory(null, id, "/$kind").id }
        db.connection { connection ->
            connection.autoCommit = false

            fun insert(
                sql: String,
                count: Int,
                vararg values: (Int) -> Any?,
            ) = connection.prepareStatement(sql).use { statement ->
                repeat(count) { index ->
                    values.forEachIndexed { column, value -> statement.setObject(column + 1, value(index)) }
                    statement.addBatch()
                    if (index % 1000 == 999) statement.executeBatch()
                }
                statement.executeBatch()
            }

            insert(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES (?, ?, ?, '$now', '$now', 'INTERNAL')",
                users,
                ::userId,
                ::userId,
                ::userId,
            )
            insert("INSERT INTO tag (id, name, type) VALUES (?, ?, 'GENRE')", GENRES.size, { "genre-$it" }, GENRES::get)

            val metadata =
                """
                INSERT INTO metadata (id, media_kind, media_type, title, root_id, parent_id, parent_index, `index`, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, '${now - (years * 366).days}', '$now')
                """
            insert(metadata, MOVIES, { "movie-$it" }, { "MOVIE" }, { "MOVIE" }, { "Movie $it" }, { null }, { null }, { null }, { null })
            insert(metadata, SHOWS, { "show-$it" }, { "TV" }, { "TV_SHOW" }, { "Show $it" }, { null }, { null }, { null }, { null })
            insert(
                metadata,
                SHOWS * EPISODES_PER_SHOW,
                ::episodeId,
                { "TV" },
                { "TV_EPISODE" },
                { "Episode $it" },
                { "show-${it / EPISODES_PER_SHOW}" },
                { null },
                { it % EPISODES_PER_SHOW / 10 + 1 },
                { it % 10 + 1 },
            )
            insert(
                metadata,
                ALBUMS,
                { "album-$it" },
                { "MUSIC" },
                { "MUSIC_ALBUM" },
                { "Album $it" },
                { null },
                { null },
                { null },
                { null },
            )
            insert(
                metadata,
                ALBUMS * TRACKS_PER_ALBUM,
                { "track-$it" },
                { "MUSIC" },
                { "MUSIC_TRACK" },
                { "Track $it" },
                { "album-${it / TRACKS_PER_ALBUM}" },
                { "album-${it / TRACKS_PER_ALBUM}" },
                { null },
                { it % TRACKS_PER_ALBUM + 1 },
            )
            val genre = "INSERT INTO metadata_genre (metadata_id, genre_id) VALUES (?, ?)"
            insert(genre, MOVIES * 2, { "movie-${it / 2}" }, { "genre-${(it / 2 + it % 2 * 3) % GENRES.size}" })
            insert(genre, SHOWS * 2, { "show-${it / 2}" }, { "genre-${(it / 2 + it % 2 * 4) % GENRES.size}" })

            val file =
                """
                INSERT INTO media_link (id, metadata_id, root_metadata_id, directory_id, file_path, descriptor, media_kind, type, size_bytes,
                                        created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'LOCAL', 4000000000, '${now - (years * 366).days}', '$now')
                """
            insert(
                file,
                MOVIES,
                { "file-movie-$it" },
                { "movie-$it" },
                { null },
                { directories.getValue(MediaKind.MOVIE).value },
                { "/movie-$it" },
                { "VIDEO" },
                { "MOVIE" },
            )
            insert(
                file,
                SHOWS * EPISODES_PER_SHOW,
                { "file-${episodeId(it)}" },
                ::episodeId,
                { "show-${it / EPISODES_PER_SHOW}" },
                { directories.getValue(MediaKind.TV).value },
                { "/${episodeId(it)}" },
                { "VIDEO" },
                { "TV" },
            )

            connection.prepareStatement(INSERT_PLAY).use { statement ->
                repeat(plays) { index ->
                    // Those of the last years know how they were played.
                    val start = now - (years * 365).days * ((plays - index).toDouble() / plays) - 3.hours * random.nextDouble()
                    statement.setPlay(start, isDetailed = index > plays / 2, libraries)
                    statement.addBatch()
                    if (index % 1000 == 999) statement.executeBatch()
                }
                statement.executeBatch()
            }
            insert(
                "INSERT INTO music_listen (user_id, metadata_id, started_at, listened_ms, device) VALUES (?, ?, ?, ?, 'Phone')",
                listens,
                { userId(randomUser()) },
                { "track-${it * 7 / TRACKS_PER_ALBUM % ALBUMS * TRACKS_PER_ALBUM + it % TRACKS_PER_ALBUM}" },
                { (now - (years * 365).days * ((listens - it).toDouble() / listens)).toString() },
                { random.nextInt(60_000, 300_000) },
            )
            connection.commit()
            connection.autoCommit = true
        }
        db.execute("ANALYZE")
    }

    private fun episodeId(index: Int) = "show-${index / EPISODES_PER_SHOW}-e${index % EPISODES_PER_SHOW}"

    /** Some watch much more than others. */
    private fun randomUser(): Int = (random.nextDouble() * random.nextDouble() * users).toInt()

    private fun PreparedStatement.setPlay(
        start: Instant,
        isDetailed: Boolean,
        libraries: Map<MediaKind, LibraryId>,
    ) {
        val isEpisode = random.nextInt(10) < 7
        val number = (random.nextDouble() * random.nextDouble() * if (isEpisode) SHOWS * EPISODES_PER_SHOW else MOVIES).toInt()
        val watched = random.nextLong(60_000, if (isEpisode) 3_600_000 else 9_000_000)
        val id = if (isEpisode) episodeId(number) else "movie-$number"
        val method = if (isDetailed) listOf("DIRECT", "DIRECT", "HLS_COPY", "HLS_FULL", "HLS_PARTIAL").random(random) else null
        val values = listOf(
            userId(randomUser()),
            "file-$id",
            id,
            if (isEpisode) "show-${number / EPISODES_PER_SHOW}" else null,
            if (isEpisode) "Episode $number" else "Movie $number",
            if (isEpisode) "Show ${number / EPISODES_PER_SHOW}" else null,
            if (isEpisode) number % EPISODES_PER_SHOW / 10 + 1 else null,
            if (isEpisode) number % 10 + 1 else null,
            start.toString(),
            watched,
            random.nextInt(4) != 0,
            if (isDetailed) {
                Instant
                    .fromEpochMilliseconds(
                        start.toEpochMilliseconds() + watched + random.nextLong(600_000),
                    ).toString()
            } else {
                null
            },
            if (isDetailed) DEVICES.random(random) else null,
            if (isDetailed) random.nextInt(4) == 0 else null,
            method,
            if (method == "HLS_FULL" ||
                method == "HLS_PARTIAL"
            ) {
                listOf("VIDEO_CODEC", "AUDIO_CODEC,SUBTITLES", "QUALITY").random(random)
            } else {
                null
            },
            libraries.getValue(if (isEpisode) MediaKind.TV else MediaKind.MOVIE).value,
        )
        values.forEachIndexed { index, value -> setObject(index + 1, value) }
    }

    private companion object {
        const val INSERT_PLAY =
            """
            INSERT INTO playback_history (user_id, media_link_id, metadata_id, show_id, title, show_title, season, episode, started_at,
                                          watched_ms, is_complete, ended_at, device, is_remote, method, reasons, library_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """
    }
}
