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
package anystream.db

import anystream.data.isWatched
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.BOOK_TITLE
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.db.tables.references.USER_RATING
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.*
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Genre
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.isSameLanguage
import anystream.models.languageName
import anystream.models.normalizeLanguage
import anystream.util.ObjectId
import anystream.util.isRemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.and
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.falseCondition
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.impl.DSL.`val`
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import org.jooq.impl.DSL.count as countRows

/** The provider of seasons and episodes that are only known from the names of files. */
const val FILE_PROVIDER = "file"

val Metadata.isFromFile: Boolean get() = providerId == FILE_PROVIDER

internal val PLAYABLE_DESCRIPTORS = Descriptor.entries.filter { it.isMediaFileLink() }

/** Movies, episodes, tracks and books with a file to play that the user can see, in [libraryId] or in any library. */
internal fun playableIds(
    access: ContentAccess,
    libraryId: LibraryId? = null,
): Select<Record1<MetadataId?>> =
    select(MEDIA_LINK.METADATA_ID)
        .from(MEDIA_LINK)
        .where(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS), isPresent(), access.allowsFile(), isFileIn(libraryId))
        .unionAll(
            select(MEDIA_LINK_EPISODE.METADATA_ID)
                .from(MEDIA_LINK_EPISODE)
                .join(MEDIA_LINK)
                .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
                .where(isPresent(), access.allowsFile(), isFileIn(libraryId)),
        )

/** Movies, shows, albums and books with a file to play that the user can see, in [libraryId] or in any library. */
internal fun playableTitleIds(
    access: ContentAccess,
    libraryId: LibraryId? = null,
): Select<Record1<MetadataId?>> =
    select(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
        .from(MEDIA_LINK)
        .where(isPlayable(access, libraryId))

/**
 * Restricts a query to the titles [titleId] that are in [playableTitleIds]. It is faster when only a few titles are
 * needed, because SQLite then doesn't read all files.
 */
internal fun hasTitleFile(
    access: ContentAccess,
    libraryId: LibraryId? = null,
    titleId: Field<MetadataId?> = METADATA.ID,
): Condition =
    exists(
        selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.eq(titleId).or(MEDIA_LINK.ROOT_METADATA_ID.eq(titleId)),
                isPlayable(access, libraryId),
            ),
    )

/** Restricts a query of [MEDIA_LINK] to the files to play that the user can see, in [libraryId] or in any library. */
internal fun isPlayable(
    access: ContentAccess,
    libraryId: LibraryId?,
): Condition =
    MEDIA_LINK.DESCRIPTOR
        .`in`(PLAYABLE_DESCRIPTORS)
        .and(MEDIA_LINK.EXTRA_TYPE.isNull)
        .and(isPresent())
        .and(access.allowsFile())
        .and(isFileIn(libraryId))

/** Restricts a query of [MEDIA_LINK] to the files in [libraryId], or not at all if it is null. */
private fun isFileIn(libraryId: LibraryId?): Condition {
    if (libraryId == null) return noCondition()
    return MEDIA_LINK.DIRECTORY_ID.`in`(select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(libraryId)))
}

/** Restricts a query of [METADATA] to movies and episodes that the user can play. Files with several episodes count for each of them. */
internal fun hasOwnFile(access: ContentAccess): Condition {
    val filesWithMore = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
        .from(MEDIA_LINK_EPISODE)
        .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(METADATA.ID))
    return exists(
        selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.eq(METADATA.ID).or(MEDIA_LINK.ID.`in`(filesWithMore)),
                isPlayable(access, libraryId = null),
            ),
    )
}

/** What users can choose for [LibraryQuery.minRating] and [LibraryQuery.addedWithin]. */
private val MIN_RATINGS = listOf(90, 80, 70, 60, 50)
private val ADDED_WITHIN = listOf(7, 30, 90, 365)

@SingleIn(ServerScope::class)
@Inject
class MetadataDao(
    private val db: DSLContext,
) {
    suspend fun findAllByParentIdAndType(
        parentId: MetadataId,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.PARENT_ID.eq(parentId),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByRootIdAndType(
        rootId: MetadataId,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ROOT_ID.eq(rootId),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByRootIdAndParentIndexAndType(
        rootId: MetadataId,
        parentIndex: Int,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ROOT_ID.eq(rootId),
                METADATA.PARENT_INDEX.eq(parentIndex),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findByIdAndType(
        id: MetadataId,
        type: MediaType,
    ): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.eq(id),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitFirstOrNullInto()
    }

    suspend fun findAllByIdsAndType(
        ids: List<MetadataId>,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.`in`(ids),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByIds(ids: Collection<MetadataId>): List<Metadata> {
        if (ids.isEmpty()) return emptyList()
        return db
            .selectFrom(METADATA)
            .where(METADATA.ID.`in`(ids))
            .awaitInto()
    }

    /** The movies and shows of [ids] with something to play, newest first. */
    suspend fun findPlayableTitles(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.`in`(ids),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW),
                hasTitleFile(access),
            ).orderBy(METADATA.FIRST_AVAILABLE_AT.desc().nullsLast(), lower(METADATA.TITLE), METADATA.ID)
            .awaitInto()
    }

    suspend fun find(metadataId: MetadataId): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNullInto()
    }

    /** Those that were only added to be downloaded, and have no file in any library yet. */
    suspend fun findOnlyWanted(ids: Collection<MetadataId>): Set<MetadataId> =
        if (ids.isEmpty()) {
            emptySet()
        } else {
            db
                .select(METADATA.ID)
                .from(METADATA)
                .where(METADATA.ID.`in`(ids), isOnlyWanted())
                .awaitInto<MetadataId>()
                .toSet()
        }

    /** Null when the user can't see it, with the row of the id or remote id [id]. */
    suspend fun find(
        id: MetadataId,
        access: ContentAccess,
    ): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(if (id.isRemoteId) METADATA.REMOTE_ID.eq(id.value) else METADATA.ID.eq(id), access.allowsTitle())
            .awaitFirstOrNullInto()
    }

    suspend fun findRootIdOrSelf(metadataId: MetadataId): MetadataId? {
        return db
            .select(coalesce(METADATA.ROOT_ID, METADATA.ID))
            .from(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNullInto()
    }

    /** The [title] with the name and release date of its provider, which files are called after, however a user edited them. */
    suspend fun findAsProvided(title: Metadata): Metadata = findAsProvided(listOf(title)).single()

    /** The same for many titles, in their order. */
    suspend fun findAsProvided(titles: Collection<Metadata>): List<Metadata> {
        val valuesByTitle = db
            .select(METADATA_FIELD_SOURCE.METADATA_ID, METADATA_FIELD_SOURCE.FIELD_NAME, METADATA_FIELD_SOURCE.PROVIDER_VALUE)
            .from(METADATA_FIELD_SOURCE)
            .where(METADATA_FIELD_SOURCE.METADATA_ID.`in`(titles.map { it.id }), METADATA_FIELD_SOURCE.LOCKED.isTrue)
            .fetchAsync()
            .await()
            .groupBy({ it.value1() }, { it.value2() to it.value3() })
        return titles.map { title ->
            val values = valuesByTitle[title.id]?.toMap() ?: return@map title
            title.copy(
                title = values["title"] ?: title.title,
                firstAvailableAt = values["release_date"]?.let(Instant::parse) ?: title.firstAvailableAt,
            )
        }
    }

    /** Null for titles that the user can't see. */
    suspend fun findType(
        metadataId: MetadataId,
        access: ContentAccess,
    ): MediaType? {
        return db
            .select(METADATA.MEDIA_TYPE)
            .from(METADATA)
            .where(METADATA.ID.eq(metadataId), access.allowsTitle())
            .awaitFirstOrNullInto()
    }

    /** The newest titles of [type] with something to play. */
    suspend fun findRecentlyAdded(
        type: MediaType,
        limit: Int,
        access: ContentAccess,
    ): List<Metadata> {
        return db
            .select(METADATA)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(type), hasTitleFile(access))
            .orderBy(METADATA.CREATED_AT.desc())
            .limit(limit)
            .awaitInto()
    }

    /**
     * The titles of [type] that match [query], in its order.
     *
     * @param libraryId Only titles with a playable file in this library, null for all but those that are only wanted.
     * @param userId Whose history [LibraryQuery.watched], [LibraryQuery.isStarted] and [LibrarySort.LAST_WATCHED] refer to.
     */
    suspend fun findLibraryTitles(
        type: MediaType,
        libraryId: LibraryId?,
        access: ContentAccess,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): List<LibraryTitle> {
        val isVisible = libraryId?.let { METADATA.ID.`in`(playableTitleIds(access, it)) } ?: access.allowsTitle().andNot(isOnlyWanted())
        val watchedAt = when {
            query.sort != LibrarySort.LAST_WATCHED || userId == null -> emptyMap()
            type == MediaType.BOOK -> db.findLastRead(userId)
            else -> db.findLastWatched(userId)
        }
        val episodesAddedAt = if (query.sort == LibrarySort.EPISODE_ADDED) db.findNewestEpisodes(libraryId, access) else emptyMap()
        return db
            .select(
                METADATA.ID,
                coalesce(METADATA.SORT_TITLE, METADATA.TITLE),
                METADATA.FIRST_AVAILABLE_AT,
                METADATA.CREATED_AT,
                METADATA.RUNTIME,
                METADATA.TMDB_RATING,
                METADATA.CONTENT_RATING,
                USER_RATING.RATING,
                METADATA.ORIGINAL_TITLE,
            ).from(METADATA)
            .leftJoin(USER_RATING)
            .on(USER_RATING.METADATA_ID.eq(METADATA.ID), USER_RATING.USER_ID.eq(userId))
            .where(METADATA.MEDIA_TYPE.eq(type), isVisible, matches(type, libraryId, access, query, userId))
            .fetchAsync()
            .await()
            .map { (id, title, releasedAt, addedAt, runtime, rating, contentRating, userRating, originalTitle) ->
                val artist = originalTitle.takeIf { type == MediaType.MUSIC_ALBUM || type == MediaType.BOOK }
                LibraryTitle(
                    id = id!!,
                    title = title.orEmpty(),
                    releasedAt = releasedAt,
                    addedAt = addedAt!!,
                    runtime = runtime,
                    rating = rating,
                    contentRating = contentRating,
                    userRating = userRating,
                    artist = artist,
                    watchedAt = watchedAt[id],
                    episodeAddedAt = episodesAddedAt[id],
                )
            }.sortedWith(query.comparator())
    }

    /** Where each letter starts in [findLibraryTitles], in the same order. Empty when it isn't sorted by title. */
    suspend fun findLetters(
        type: MediaType,
        libraryId: LibraryId,
        access: ContentAccess,
        query: LibraryQuery,
        userId: UserId?,
    ): Map<String, Int> {
        if (query.sort != LibrarySort.TITLE) return emptyMap()
        val titles = findLibraryTitles(type, libraryId, access, query, userId)
        return titles.withIndex().distinctBy { (_, title) -> title.letter }.associate { (index, title) -> title.letter to index }
    }

    /** Like [findLibraryTitles], but only the newest [limit] titles. */
    suspend fun findNewestTitles(
        type: MediaType,
        libraryId: LibraryId,
        access: ContentAccess,
        query: LibraryQuery,
        userId: UserId?,
        limit: Int,
    ): List<MetadataId> =
        db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(type), hasTitleFile(access, libraryId), matches(type, libraryId, access, query, userId))
            .orderBy(METADATA.CREATED_AT.desc())
            .limit(limit)
            .awaitInto()

    /** The filters of [query], for a query of [METADATA] that is restricted to visible titles of the [type]. */
    private suspend fun matches(
        type: MediaType,
        libraryId: LibraryId?,
        access: ContentAccess,
        query: LibraryQuery,
        userId: UserId?,
    ): Condition =
        and(
            listOfNotNull(
                query.contentRating?.let(METADATA.CONTENT_RATING::eq),
                query.genre?.let { genre ->
                    METADATA.ID.`in`(
                        select(METADATA_GENRE.METADATA_ID).from(METADATA_GENRE).where(METADATA_GENRE.GENRE_ID.eq(genre)),
                    )
                },
                query.decade?.let(::isReleasedIn),
                query.minRating?.let(METADATA.TMDB_RATING::ge),
                if (query.resolution == null && query.isHdr == null) {
                    null
                } else {
                    METADATA.ID.`in`(titleIdsIn(query.resolution, query.isHdr, access, libraryId))
                },
                query.audioLanguage?.let { language ->
                    if (type == MediaType.BOOK) return@let isInLanguage(language)
                    val codes = db.findAudioLanguages(libraryId, access).filter { isSameLanguage(it, language) }
                    METADATA.ID.`in`(titleIdsWithAudio(codes, access, libraryId))
                },
                query.addedWithin?.let { METADATA.CREATED_AT.ge(Clock.System.now() - it.days) },
                query.watched?.let { watched -> userId?.let { isWatched(it, type, watched, access) } },
                query.isStarted?.let { isStarted ->
                    userId?.let { db.isStarted(it, type, access) }?.let { if (isStarted) it else it.not() }
                },
            ),
        )

    private fun isInLanguage(language: String): Condition =
        METADATA.ID.`in`(select(BOOK_TITLE.METADATA_ID).from(BOOK_TITLE).where(BOOK_TITLE.LANGUAGE.eq(normalizeLanguage(language))))

    private fun isReleasedIn(decade: Int): Condition {
        // Dates are compared as text, which needs four digits.
        if (decade !in 1000..9989) return falseCondition()

        fun startOfYear(year: Int): Instant = LocalDate(year, 1, 1).atStartOfDayIn(TimeZone.UTC)
        return METADATA.FIRST_AVAILABLE_AT.ge(startOfYear(decade)).and(METADATA.FIRST_AVAILABLE_AT.lt(startOfYear(decade + 10)))
    }

    suspend fun findLibraryFilters(
        type: MediaType,
        libraryId: LibraryId,
        access: ContentAccess,
    ): LibraryFilters {
        val titles = findLibraryTitles(type, libraryId, access)
        val now = Clock.System.now()
        val isVideo = type == MediaType.MOVIE || type == MediaType.TV_SHOW
        val isBook = type == MediaType.BOOK
        val genres = db
            .selectDistinct(TAG.ID, TAG.NAME, TAG.TMDB_ID)
            .from(METADATA)
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.METADATA_ID.eq(METADATA.ID))
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            .where(METADATA.MEDIA_TYPE.eq(type), METADATA.ID.`in`(playableTitleIds(access, libraryId)))
            .fetchAsync()
            .await()
            .map { (id, name, tmdbId) -> Genre(id!!, name!!, tmdbId) }
        return LibraryFilters(
            genres = genres.sortedBy { it.name.lowercase() },
            decades = titles.mapNotNull(LibraryTitle::decade).distinct().sortedDescending(),
            contentRatings = titles.mapNotNull { it.contentRating?.ifBlank { null } }.distinct().sorted(),
            minRatings = MIN_RATINGS.filter { rating -> titles.any { it.rating != null && it.rating >= rating } },
            resolutions = db.findResolutions(libraryId, access),
            addedWithin = ADDED_WITHIN.filter { days -> titles.any { it.addedAt >= now - days.days } },
            hasCollections = isVideo || isBook,
            hasHdr = isVideo && db.hasHdr(libraryId, access),
            audioLanguages = when {
                isVideo -> db.findAudioLanguages(libraryId, access)
                isBook -> findBookLanguages(access, libraryId)
                else -> emptyList()
            }.mapNotNull(::normalizeLanguage).distinct().sortedBy(::languageName),
            hasMoreFilters = isVideo || isBook,
        )
    }

    private suspend fun findBookLanguages(
        access: ContentAccess,
        libraryId: LibraryId,
    ): List<String> =
        db
            .selectDistinct(BOOK_TITLE.LANGUAGE)
            .from(BOOK_TITLE)
            .where(BOOK_TITLE.LANGUAGE.isNotNull, BOOK_TITLE.METADATA_ID.`in`(playableTitleIds(access, libraryId)))
            .awaitInto()

    suspend fun findByTmdbIdAndType(
        tmdbId: Int,
        type: MediaType,
    ): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.TMDB_ID.eq(tmdbId))
            .and(METADATA.MEDIA_TYPE.eq(type))
            .awaitFirstOrNullInto()
    }

    suspend fun findAllByTmdbIdsAndType(
        tmdbId: List<Int>,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(METADATA.TMDB_ID.`in`(tmdbId))
            .and(METADATA.MEDIA_TYPE.eq(type))
            .awaitInto()
    }

    suspend fun count(): Long {
        return db.fetchCountAsync(METADATA).toLong()
    }

    suspend fun countByType(type: MediaType): Long {
        return db.fetchCountAsync(METADATA, METADATA.MEDIA_TYPE.eq(type)).toLong()
    }

    suspend fun countSeasonsForTvShow(showId: MetadataId): Int {
        return db.fetchCountAsync(
            METADATA,
            METADATA.PARENT_ID.eq(showId),
            METADATA.INDEX.gt(0),
        )
    }

    /** Those without any episode aren't in it. */
    suspend fun countEpisodesOfSeasons(showId: MetadataId): Map<MetadataId, Int> =
        db
            .select(METADATA.PARENT_ID, countRows())
            .from(METADATA)
            .where(METADATA.ROOT_ID.eq(showId), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE), METADATA.PARENT_ID.isNotNull)
            .groupBy(METADATA.PARENT_ID)
            .fetchAsync()
            .await()
            .associate { (seasonId, count) -> seasonId!! to count!! }

    /** Finds the ages for ratings that an older version stored or didn't know. */
    suspend fun updateMinimumAges() {
        val ratings = db
            .selectDistinct(METADATA.CONTENT_RATING, METADATA.CONTENT_RATING_COUNTRY, METADATA.MIN_AGE)
            .from(METADATA)
            .where(METADATA.CONTENT_RATING.isNotNull)
            .fetchAsync()
            .await()
        ratings.forEach { (rating, country, storedAge) ->
            val age = findMinimumAge(rating, country)
            if (age == storedAge) return@forEach
            db
                .update(METADATA)
                .set(METADATA.MIN_AGE, age)
                .where(METADATA.CONTENT_RATING.eq(rating), METADATA.CONTENT_RATING_COUNTRY.isNotDistinctFrom(country))
                .awaitFirstOrNull()
        }
    }

    suspend fun insertMetadata(metadata: Metadata): MetadataId {
        val newMetadata: Metadata = db.newRecordAsync(METADATA, MetadataRecord(metadata))
        return newMetadata.id
    }

    suspend fun insertMetadata(metadata: List<Metadata>) {
        val records = metadata.map { MetadataRecord(it) }
        db.transactionCoroutine { it.dsl().batchInsert(records).execute() }
    }

    /** Find the canonical row by its provider-scoped remote id (e.g. `wire:movie:77`). */
    suspend fun findByRemoteId(remoteId: String): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.REMOTE_ID.eq(remoteId))
            .awaitFirstOrNullInto()
    }

    suspend fun deleteById(metadataId: MetadataId) {
        db
            .delete(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNull()
    }

    suspend fun deleteByRootId(rootId: MetadataId) {
        db
            .delete(METADATA)
            .where(METADATA.ROOT_ID.eq(rootId))
            .awaitFirstOrNull()
    }

    /** An episode that the provider of [show] doesn't have, with what the name of its file tells. */
    suspend fun findOrAddEpisodeOfFile(
        show: Metadata,
        season: Int,
        number: Int,
        title: String,
    ): Metadata {
        val known = findAllByRootIdAndParentIndexAndType(show.id, season, MediaType.TV_EPISODE)
        known.firstOrNull { it.isFromFile && it.index == number && it.title == title }?.let { return it }
        val now = Clock.System.now()
        val episode = Metadata(
            id = MetadataId(ObjectId.next()),
            rootId = show.id,
            title = title,
            createdAt = now,
            updatedAt = now,
            mediaKind = MediaKind.TV,
            mediaType = MediaType.TV_EPISODE,
            providerId = FILE_PROVIDER,
        )
        val seasonId = findAllByParentIdAndType(show.id, MediaType.TV_SEASON).firstOrNull { it.index == season }?.id
            ?: insertMetadata(
                episode.copy(
                    id = MetadataId(ObjectId.next()),
                    parentId = show.id,
                    index = season,
                    title = if (season == 0) "Specials" else "Season $season",
                    mediaType = MediaType.TV_SEASON,
                ),
            )
        return episode.copy(parentId = seasonId, parentIndex = season, index = number).also { insertMetadata(it) }
    }

    /** Marks [newId] as watched for all users who watched [oldId], whose file belongs to it now. */
    suspend fun moveWatchedState(
        oldId: MetadataId,
        newId: MetadataId,
    ) {
        db
            .insertInto(WATCHED_MEDIA, WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID, WATCHED_MEDIA.WATCHED_AT)
            .select(
                select(WATCHED_MEDIA.USER_ID, `val`(newId, WATCHED_MEDIA.METADATA_ID), WATCHED_MEDIA.WATCHED_AT)
                    .from(WATCHED_MEDIA)
                    .where(WATCHED_MEDIA.METADATA_ID.eq(oldId)),
            ).onConflictDoNothing()
            .awaitFirstOrNull()
    }

    /** Removes the episodes of [showId] that were only known from the names of files, and have none anymore. */
    suspend fun deleteUnusedEpisodesOfFiles(showId: MetadataId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val unused = tx
                .select(METADATA.ID)
                .from(METADATA)
                .where(METADATA.ROOT_ID.eq(showId), METADATA.PROVIDER_ID.eq(FILE_PROVIDER), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
                .and(METADATA.ID.notIn(select(MEDIA_LINK.METADATA_ID).from(MEDIA_LINK).where(MEDIA_LINK.METADATA_ID.isNotNull)))
                .and(METADATA.ID.notIn(select(MEDIA_LINK_EPISODE.METADATA_ID).from(MEDIA_LINK_EPISODE)))
                .awaitInto<MetadataId>()
            tx.leaveAllStoredSearches(unused)
            unused.chunked(WANTED_QUERY_IDS).forEach { ids ->
                tx.deleteFrom(METADATA).where(METADATA.ID.`in`(ids)).awaitFirstOrNull()
            }
        }
        val episode = METADATA.`as`("episode")
        db
            .deleteFrom(METADATA)
            .where(METADATA.ROOT_ID.eq(showId), METADATA.PROVIDER_ID.eq(FILE_PROVIDER), METADATA.MEDIA_TYPE.eq(MediaType.TV_SEASON))
            .and(METADATA.ID.notIn(select(episode.PARENT_ID).from(episode).where(episode.ROOT_ID.eq(showId), episode.PARENT_ID.isNotNull)))
            .awaitFirstOrNull()
    }
}
