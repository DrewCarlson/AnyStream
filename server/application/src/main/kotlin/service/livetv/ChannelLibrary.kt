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

import anystream.data.CollectionQueries
import anystream.db.allowsFile
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.METADATA_REFILL
import anystream.db.tables.references.STREAM_ENCODING
import anystream.db.tables.references.TAG
import anystream.db.tables.references.TV_AIRING
import anystream.db.tables.references.TV_CHANNEL
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitRows
import anystream.di.ServerScope
import anystream.models.CollectionId
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelPick
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.selectOne
import kotlin.time.Duration

private const val COLLECTION = "collection:"
private const val PLAYLIST = "playlist:"
private const val CHUNK = 500

internal data class ChannelUser(
    val id: UserId,
    val name: String,
    val isDisabled: Boolean,
)

/** Everything that was chosen: titles, seasons, files, collections and playlists. */
internal val ChannelDefinition.keys: Set<String>
    get() = buildSet {
        addAll(include)
        addAll(exclude)
        addAll(filler)
        addAll(bumpers)
        blocks.forEach { addAll(it.titles) }
    }

@SingleIn(ServerScope::class)
@Inject
class ChannelLibrary(
    private val db: DSLContext,
    private val collections: CollectionQueries,
) {
    private val root = METADATA.`as`("series")

    private fun isReady(): Condition =
        MEDIA_LINK.MISSING_SINCE.isNull
            .and(MEDIA_LINK.EXTRA_TYPE.isNull)
            .and(MEDIA_LINK.LIFECYCLE_STATE.eq("READY"))
            .and(MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO))

    /** The ready files of [items] that the viewer can open. Never infer permission from a schedule. */
    internal suspend fun programs(
        access: ContentAccess,
        items: Set<String>,
    ): List<Program> = items.chunked(CHUNK).flatMap { ids -> findPrograms(access, ids.map(::MetadataId), isComplete = false) }

    /** All of them. */
    internal suspend fun programs(): List<Program> = findPrograms(ContentAccess.All, items = null, isComplete = true)

    /** @param isComplete whether the genres and everything else that templates look for is needed. */
    private suspend fun findPrograms(
        access: ContentAccess,
        items: List<MetadataId>?,
        isComplete: Boolean,
    ): List<Program> {
        val genres = if (isComplete) {
            db
                .select(METADATA_GENRE.METADATA_ID, TAG.NAME)
                .from(METADATA_GENRE)
                .join(TAG)
                .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
                .awaitRows { rows -> rows.groupBy({ it.value1() }, { it.value2()!! }).mapValues { it.value.toSet() } }
        } else {
            emptyMap()
        }
        val attributes = if (isComplete) db.channelFacets() else emptyMap()
        val isIncluded = items?.let { MEDIA_LINK.METADATA_ID.`in`(it) } ?: noCondition()
        val others = db
            .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, METADATA.ID, METADATA.INDEX, METADATA.TITLE, METADATA.RUNTIME)
            .from(MEDIA_LINK_EPISODE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK_EPISODE.METADATA_ID))
            .where(isIncluded)
            .orderBy(MEDIA_LINK_EPISODE.POSITION)
            .awaitRows { rows ->
                rows.groupBy({ it.value1() }, { OtherEpisode(it.value2()!!.value, it.value3(), it.value4().orEmpty(), it.value5()) })
            }
        val byTitle = mutableMapOf<MetadataId, Map<String, String>>()
        val duration = db
            .select(STREAM_ENCODING.DURATION)
            .from(STREAM_ENCODING)
            .where(
                STREAM_ENCODING.MEDIA_LINK_ID.eq(MEDIA_LINK.ID),
                STREAM_ENCODING.TYPE.eq(StreamEncodingType.VIDEO),
                STREAM_ENCODING.DURATION.isNotNull,
            ).orderBy(STREAM_ENCODING.DURATION.desc())
            .limit(1)
            .asField<Duration?>()
        return db
            .select(
                MEDIA_LINK.ID,
                METADATA.ID,
                root.ID,
                root.TITLE,
                METADATA.MEDIA_TYPE,
                METADATA.TITLE,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                root.TMDB_ID,
                DIRECTORY.LIBRARY_ID,
                root.FIRST_AVAILABLE_AT,
                root.MIN_AGE,
                root.CONTENT_RATING,
                duration,
                METADATA.RUNTIME,
                METADATA.PARENT_ID,
            ).from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .join(root)
            .on(root.ID.eq(coalesce(METADATA.ROOT_ID, METADATA.ID)))
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(
                isReady(),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_EPISODE),
                access.allowsFile(),
                isIncluded,
            ).orderBy(root.ID, METADATA.PARENT_INDEX, METADATA.INDEX, MEDIA_LINK.CHOSEN_AT.desc(), MEDIA_LINK.ID)
            .awaitRows { rows ->
                rows.mapNotNull { row ->
                    val id = row[root.ID] ?: return@mapNotNull null
                    val movie = row[METADATA.MEDIA_TYPE] == MediaType.MOVIE
                    val season = row[METADATA.PARENT_INDEX]
                    val episode = row[METADATA.INDEX]
                    val also = others[row[MEDIA_LINK.ID]].orEmpty()
                    val runtime = row[METADATA.RUNTIME]?.let { also.fold(it) { sum, other -> sum + (other.runtime ?: Duration.ZERO) } }
                    val length = (row[duration] ?: runtime)?.inWholeMilliseconds ?: return@mapNotNull null
                    if (length !in 1000..DAY) return@mapNotNull null
                    val year = row[root.FIRST_AVAILABLE_AT]?.toLocalDateTime(TimeZone.UTC)?.year
                    val facets = byTitle.getOrPut(id) {
                        titleFacets(attributes[id].orEmpty(), genres[id].orEmpty(), year, movie, row[root.MIN_AGE])
                    }
                    Program(
                        file = row[MEDIA_LINK.ID]!!.value,
                        titleId = id.value,
                        itemId = row[METADATA.ID]!!.value,
                        title = row[root.TITLE] ?: return@mapNotNull null,
                        duration = length,
                        movie = movie,
                        episode = if (movie) null else episodeLabel(season, episode, row[METADATA.TITLE].orEmpty(), also),
                        season = season,
                        number = episode,
                        tmdb = row[root.TMDB_ID],
                        networks = facets.keys.mapNotNull { it.removePrefix("network:").toIntOrNull() }.toSet(),
                        facets = facets,
                        genres = genres[id].orEmpty(),
                        library = row[DIRECTORY.LIBRARY_ID].toString(),
                        year = year,
                        age = row[root.MIN_AGE],
                        rating = row[root.CONTENT_RATING],
                        sources = setOfNotNull(row[METADATA.PARENT_ID]?.value),
                        also = also.map { it.id },
                    )
                }
            }
    }

    /** How many titles of older versions still wait for the keywords and countries that some templates need. */
    internal suspend fun countPendingTitles(): Int =
        db
            .selectCount()
            .from(METADATA_REFILL)
            .join(METADATA)
            .on(METADATA.ID.eq(METADATA_REFILL.METADATA_ID))
            .where(METADATA.NEXT_REFRESH_AT.le(METADATA_REFILL.DUE_MS))
            .awaitRows { rows -> rows.single().value1() }

    internal suspend fun libraries() =
        db
            .select(LIBRARY.ID, LIBRARY.NAME)
            .from(LIBRARY)
            .awaitRows { rows -> rows.associate { it.value1().toString() to it.value2()!! } }

    /** Managed profiles have an id instead of a username. */
    internal suspend fun users(): List<ChannelUser> {
        val users = db
            .select(USER.ID, USER.DISPLAY_NAME, USER.USERNAME, USER.DISABLED, USER.HOUSEHOLD_ID)
            .from(USER)
            .awaitRows { rows -> rows.toList() }
        val sameNames = users.groupingBy { it.value2() }.eachCount()
        val usernames = users.associate { (id, _, username) -> id to username }
        return users.map { (id, name, username, isDisabled, household) ->
            val detail = when {
                sameNames.getValue(name) == 1 -> null
                username != id?.value -> username
                else -> usernames[household]?.let { "$it's household" }
            }
            ChannelUser(id!!, name.orEmpty() + detail?.let { " ($it)" }.orEmpty(), isDisabled == true)
        }
    }

    /** The channels that will show something that the viewer can watch. */
    internal suspend fun findWatchable(
        access: ContentAccess,
        now: Long,
    ): Set<String> =
        db
            .select(TV_CHANNEL.ID)
            .from(TV_CHANNEL)
            .where(
                exists(
                    selectOne()
                        .from(TV_AIRING)
                        .join(MEDIA_LINK)
                        .on(MEDIA_LINK.METADATA_ID.eq(TV_AIRING.ITEM_KEY.coerce(MEDIA_LINK.METADATA_ID)))
                        .where(
                            TV_AIRING.CHANNEL.eq(TV_CHANNEL.ID),
                            TV_AIRING.END_MS.gt(now),
                            TV_AIRING.POOL.isNotNull,
                            isReady(),
                            access.allowsFile(),
                        ),
                ),
            ).awaitRows { rows -> rows.mapNotNull { it.value1() }.toSet() }

    private fun Set<String>.idsOf(prefix: String): List<String> = filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }

    /** The titles of the collections and playlists in [keys], which are those that the owner sees. */
    internal suspend fun findGroups(
        keys: Set<String>,
        owner: UserId,
    ): Map<String, List<String>> {
        val playlists = keys.idsOf(PLAYLIST).chunked(CHUNK).flatMap { ids ->
            db
                .select(USER_LIST_ITEM.LIST_ID, USER_LIST_ITEM.METADATA_ID)
                .from(USER_LIST_ITEM)
                .join(USER_LIST)
                .on(USER_LIST.ID.eq(USER_LIST_ITEM.LIST_ID))
                .where(USER_LIST.USER_ID.eq(owner), USER_LIST.ID.`in`(ids.map(::UserListId)))
                .orderBy(USER_LIST_ITEM.LIST_ID, USER_LIST_ITEM.POSITION)
                .awaitRows { rows -> rows.map { it.value1()!!.value to it.value2()!!.value } }
        }
        val titles = playlists.groupBy({ PLAYLIST + it.first }, { it.second })
        return buildMap {
            keys.idsOf(PLAYLIST).forEach { put(PLAYLIST + it, titles[PLAYLIST + it].orEmpty()) }
            for (id in keys.idsOf(COLLECTION)) {
                val items = collections.find(CollectionId(id), owner, ContentAccess.All, false)?.items.orEmpty()
                put(COLLECTION + id, items.mapNotNull { (it.movie?.id ?: it.tvShow?.id)?.value })
            }
        }
    }

    /** The name of a playlist in [keys] that the owner of the channel doesn't have. */
    internal suspend fun findForeignPlaylist(
        keys: Set<String>,
        owner: UserId,
    ): String? =
        keys.idsOf(PLAYLIST).chunked(CHUNK).firstNotNullOfOrNull { ids ->
            db
                .select(USER_LIST.NAME)
                .from(USER_LIST)
                .where(USER_LIST.ID.`in`(ids.map(::UserListId)), USER_LIST.USER_ID.ne(owner))
                .awaitRows { rows -> rows.firstOrNull()?.let { it.value1().orEmpty() } }
        }

    /** Names for all [keys], also of titles without files. */
    internal suspend fun findLabels(
        keys: Set<String>,
        programs: List<Program>,
        user: UserId,
    ): Map<String, String> {
        val labels = keys.associateWithTo(mutableMapOf()) { "No longer available" }

        fun add(
            key: String,
            label: String,
        ) {
            if (key in labels) labels[key] = label
        }
        keys.filterNot { ':' in it }.chunked(CHUNK).forEach { ids ->
            db
                .select(METADATA.ID, METADATA.TITLE, METADATA.MEDIA_TYPE, METADATA.PARENT_INDEX, METADATA.INDEX, root.TITLE)
                .from(METADATA)
                .leftJoin(root)
                .on(root.ID.eq(METADATA.ROOT_ID))
                .where(METADATA.ID.`in`(ids.map(::MetadataId)))
                .awaitRows { rows ->
                    for (row in rows) {
                        val title = row.value2().orEmpty()
                        val show = row.value6() ?: title
                        val label = when (row.value3()) {
                            MediaType.TV_SEASON -> "$show · Season ${row.value5()}"
                            MediaType.TV_EPISODE -> "$show · ${episodeLabel(row.value4(), row.value5(), title)}"
                            else -> title
                        }
                        add(row.value1()!!.value, label)
                    }
                }
        }
        programs.forEach { add("file:${it.file}", listOfNotNull(it.title, it.episode).joinToString(" · ")) }
        keys.idsOf(PLAYLIST).chunked(CHUNK).forEach { ids ->
            db
                .select(USER_LIST.ID, USER_LIST.NAME)
                .from(USER_LIST)
                .where(USER_LIST.ID.`in`(ids.map(::UserListId)))
                .awaitRows { rows -> rows.forEach { add(PLAYLIST + it.value1(), it.value2().orEmpty()) } }
        }
        if (keys.any { it.startsWith(COLLECTION) }) {
            collections.findAll(user, ContentAccess.All, canEdit = true).forEach { add(COLLECTION + it.id, it.name) }
        }
        return labels
    }

    internal suspend fun search(
        owner: UserId,
        query: String,
    ): List<ChannelPick> {
        val text = query.trim().take(100)

        fun String.matchesSearch() = contains(text, ignoreCase = true)
        val groups = collections
            .findAll(owner, ContentAccess.All, false)
            .filter { it.name.matchesSearch() }
            .map { ChannelPick("$COLLECTION${it.id}", it.name, "Collection") }
        val lists = db
            .select(USER_LIST.ID, USER_LIST.NAME)
            .from(USER_LIST)
            .where(USER_LIST.USER_ID.eq(owner), USER_LIST.KIND.eq("VIDEO"), USER_LIST.NAME.isNotNull)
            .and(USER_LIST.NAME.containsIgnoreCase(text))
            .awaitRows { rows -> rows.map { ChannelPick("$PLAYLIST${it.value1()}", it.value2()!!, "Playlist") } }
        val matches = findPrograms(ContentAccess.All, items = null, isComplete = false).filter {
            it.title.matchesSearch() || it.episode?.matchesSearch() == true
        }
        val titles = matches.distinctBy { it.titleId }.map {
            ChannelPick(it.titleId, it.title, if (it.movie) "Movie" else "Show")
        }
        val seasons = matches.filter { it.sources.isNotEmpty() }.distinctBy { it.sources.first() }.map {
            ChannelPick(it.sources.first(), it.title, "Season ${it.season}")
        }
        val files = matches.map { ChannelPick("file:${it.file}", it.title, it.episode ?: "Movie version", it.duration / MINUTE) }
        return (lists.take(10) + groups.take(15) + titles.take(40) + seasons.take(20) + files.take(50))
    }
}

private class OtherEpisode(
    val id: String,
    val number: Int?,
    val title: String,
    val runtime: Duration?,
)

/** Like "S1 E1-E2 · First / Second". */
private fun episodeLabel(
    season: Int?,
    number: Int?,
    title: String,
    also: List<OtherEpisode> = emptyList(),
): String {
    val last = also
        .lastOrNull()
        ?.number
        ?.let { "-E$it" }
        .orEmpty()
    val titles = (listOf(title) + also.map { it.title }).filter(String::isNotBlank).distinct().joinToString(" / ")
    return listOf("S${season ?: 0} E${number ?: 0}$last", titles).filter(String::isNotBlank).joinToString(" · ")
}
