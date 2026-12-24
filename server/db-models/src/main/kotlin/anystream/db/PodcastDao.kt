/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.references.PODCAST
import anystream.db.tables.references.PODCAST_EPISODE
import anystream.db.tables.references.PODCAST_EPISODE_STATE
import anystream.db.tables.references.PODCAST_SUBSCRIPTION
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.Podcast
import anystream.models.api.PodcastEpisode
import anystream.models.api.PodcastResponse
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.falseCondition
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.substring
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Older ones are forgotten. */
const val MAX_PODCAST_EPISODES = 1000

private const val USUAL_SPEED = 100
private const val SUMMARY_LENGTH = 200
private const val ADULT_AGE = 18

/** Of 128 kbit/s, which most podcasts have. */
private const val BYTES_PER_MS = 16

/** Players can't seek without any duration. */
private val ASSUMED_DURATION = 1.hours

/** Less than this isn't worth to be remembered. */
private val MIN_POSITION = 5.seconds

/** Less than this is left of an episode that counts as played, like for audiobooks. */
private val MAX_REMAINING = 1.minutes
private const val MAX_REMAINING_SHARE = 0.05

private val EPISODE_COLUMNS: List<Field<*>> = listOf(
    PODCAST.TITLE,
    PODCAST.AUTHOR,
    PODCAST.IMAGE_URL,
    PODCAST_EPISODE.ID,
    PODCAST_EPISODE.PODCAST_ID,
    PODCAST_EPISODE.TITLE,
    PODCAST_EPISODE.AUDIO_URL,
    PODCAST_EPISODE.MIME_TYPE,
    PODCAST_EPISODE.SIZE_BYTES,
    PODCAST_EPISODE.DURATION_MS,
    PODCAST_EPISODE.PUBLISHED_AT,
    PODCAST_SUBSCRIPTION.SPEED,
    PODCAST_SUBSCRIPTION.SUBSCRIBED_AT,
    PODCAST_EPISODE_STATE.POSITION_MS,
    PODCAST_EPISODE_STATE.IS_PLAYED,
    PODCAST_EPISODE_STATE.UPDATED_AT,
)

/** Podcasts have no age rating, only a mark for content that isn't for children. */
val ContentAccess.allowsPodcasts: Boolean get() = maxAge == null || allowsUnrated

fun ContentAccess.allowsPodcast(isExplicit: Boolean): Boolean =
    allowsPodcasts && (!isExplicit || maxAge.let { it == null || it >= ADULT_AGE })

/** The podcasts that users have subscribed to, their episodes and where each user is in them. */
@SingleIn(ServerScope::class)
@Inject
class PodcastDao(
    private val db: DSLContext,
) {
    private val summary = substring(PODCAST_EPISODE.DESCRIPTION, 1, SUMMARY_LENGTH).`as`("summary")

    suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
    ): List<Podcast> {
        val newCounts = findNewCounts(userId, access)
        return findPodcasts(userId, access, noCondition()).map { it.toPodcast(newCounts) }
    }

    /** What the user can continue with: started episodes, the last played first, and then the newest of the new ones. */
    suspend fun findNextEpisodes(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<PodcastEpisode> {
        val started = selectEpisodes(userId, access, PODCAST_EPISODE_STATE.IS_PLAYED.isFalse)
            .orderBy(PODCAST_EPISODE_STATE.UPDATED_AT.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toEpisode() }
        val new = selectEpisodes(userId, access, isNew())
            .orderBy(PODCAST_EPISODE.PUBLISHED_AT.desc())
            .limit(limit - started.size)
            .fetchAsync()
            .await()
            .map { it.toEpisode() }
        return started + new
    }

    /** Null when the user hasn't subscribed to it or can't see it. */
    suspend fun find(
        userId: UserId,
        podcastId: MetadataId,
        access: ContentAccess,
    ): PodcastResponse? {
        val podcast = findPodcasts(userId, access, PODCAST.ID.eq(podcastId)).firstOrNull() ?: return null
        val episodes = selectEpisodes(userId, access, PODCAST_EPISODE.PODCAST_ID.eq(podcastId))
            .orderBy(PODCAST_EPISODE.PUBLISHED_AT.desc(), PODCAST_EPISODE.ID)
            .fetchAsync()
            .await()
            .map { it.toEpisode() }
        return PodcastResponse(
            podcast = podcast.toPodcast(mapOf(podcastId to episodes.count(PodcastEpisode::isNew))),
            description = podcast[PODCAST.DESCRIPTION],
            siteUrl = podcast[PODCAST.SITE_URL],
            episodes = episodes,
            hasFailed = podcast[PODCAST.FAILURES] != 0,
        )
    }

    /** An episode in the form that players know from audiobooks. Null when the user can't see it. */
    suspend fun findAsBook(
        userId: UserId,
        episodeId: MetadataId,
        access: ContentAccess,
    ): AudiobookResponse? {
        val record = findEpisode(userId, episodeId, access) ?: return null
        val episode = record.toEpisode()
        val length = record.playingTime()
        val starts = record[PODCAST_EPISODE.CHAPTERS]
            ?.let { Json.decodeFromString<List<PodcastChapter>>(it) }
            .orEmpty()
            .filter { it.startMs.milliseconds < length }
        return AudiobookResponse(
            book = Audiobook(
                id = episode.id,
                title = episode.title,
                authors = listOf(episode.podcast.title),
                year = episode.publishedAt.toLocalDateTime(TimeZone.UTC).year,
                duration = length,
                coverId = episode.podcast.coverId,
                addedAt = episode.publishedAt,
                progress = episode.progress,
            ),
            parts = listOf(AudiobookPart(MediaLinkId(episode.id.value), ZERO, length)),
            chapters = starts.mapIndexed { index, chapter ->
                val start = chapter.startMs.milliseconds
                val end = starts.getOrNull(index + 1)?.startMs?.milliseconds ?: length
                AudiobookChapter(chapter.title, start, end - start)
            },
            overview = record[PODCAST_EPISODE.DESCRIPTION],
            speed = (record[PODCAST_SUBSCRIPTION.SPEED] ?: USUAL_SPEED) / 100f,
        )
    }

    suspend fun findAudio(
        userId: UserId,
        episodeId: MetadataId,
        access: ContentAccess,
    ): PodcastAudio? {
        val episode = findEpisode(userId, episodeId, access) ?: return null
        return PodcastAudio(
            url = episode[PODCAST_EPISODE.AUDIO_URL]!!,
            mimeType = episode[PODCAST_EPISODE.MIME_TYPE]!!,
            duration = episode.playingTime(),
            position = (episode[PODCAST_EPISODE_STATE.POSITION_MS] ?: 0).milliseconds,
        )
    }

    /** Where the chapters of an episode still have to be loaded from. */
    suspend fun findChaptersUrl(episodeId: MetadataId): String? =
        db
            .select(PODCAST_EPISODE.CHAPTERS_URL)
            .from(PODCAST_EPISODE)
            .where(PODCAST_EPISODE.ID.eq(episodeId), PODCAST_EPISODE.CHAPTERS.isNull)
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    suspend fun saveChapters(
        episodeId: MetadataId,
        chapters: List<PodcastChapter>,
    ) {
        db
            .update(PODCAST_EPISODE)
            .set(PODCAST_EPISODE.CHAPTERS, Json.encodeToString(chapters))
            .where(PODCAST_EPISODE.ID.eq(episodeId))
            .awaitFirstOrNull()
    }

    suspend fun savePosition(
        userId: UserId,
        episodeId: MetadataId,
        position: Duration,
        duration: Duration,
    ) {
        if (position < MIN_POSITION && !hasState(userId, episodeId)) return
        val isPlayed = duration - position <= minOf(MAX_REMAINING, duration * MAX_REMAINING_SHARE)
        saveState(userId, episodeId, position, isPlayed)
    }

    /** Otherwise the episode is as if it was never started. */
    suspend fun setPlayed(
        userId: UserId,
        episodeId: MetadataId,
        isPlayed: Boolean,
    ) {
        if (isPlayed) {
            saveState(userId, episodeId, ZERO, isPlayed = true)
        } else {
            db
                .deleteFrom(PODCAST_EPISODE_STATE)
                .where(PODCAST_EPISODE_STATE.USER_ID.eq(userId), PODCAST_EPISODE_STATE.EPISODE_ID.eq(episodeId))
                .awaitFirstOrNull()
        }
    }

    /** For all episodes of the podcast to which [episodeId] belongs. */
    suspend fun saveSpeed(
        userId: UserId,
        episodeId: MetadataId,
        speed: Float,
    ) {
        db
            .update(PODCAST_SUBSCRIPTION)
            .set(PODCAST_SUBSCRIPTION.SPEED, (speed * 100).roundToInt())
            .where(
                PODCAST_SUBSCRIPTION.USER_ID.eq(userId),
                PODCAST_SUBSCRIPTION.PODCAST_ID.`in`(
                    select(PODCAST_EPISODE.PODCAST_ID).from(PODCAST_EPISODE).where(PODCAST_EPISODE.ID.eq(episodeId)),
                ),
            ).awaitFirstOrNull()
    }

    suspend fun countSubscriptions(userId: UserId): Int =
        db
            .select(PODCAST_SUBSCRIPTION.PODCAST_ID)
            .from(PODCAST_SUBSCRIPTION)
            .where(PODCAST_SUBSCRIPTION.USER_ID.eq(userId))
            .fetchAsync()
            .await()
            .size

    /** The addresses and titles of what the user has subscribed to, from A to Z. */
    suspend fun findFeeds(
        userId: UserId,
        access: ContentAccess,
    ): List<Pair<String, String>> = findPodcasts(userId, access, noCondition()).map { it[PODCAST.URL]!! to it[PODCAST.TITLE]!! }

    suspend fun findSource(url: String): PodcastSource? = findSources(PODCAST.URL.eq(url)).firstOrNull()

    suspend fun findSources(ids: Collection<MetadataId>): List<PodcastSource> = findSources(PODCAST.ID.`in`(ids))

    suspend fun findSources(): List<PodcastSource> = findSources(noCondition())

    private suspend fun findSources(condition: Condition): List<PodcastSource> =
        db
            .selectFrom(PODCAST)
            .where(condition)
            .fetchAsync()
            .await()
            .map {
                PodcastSource(
                    id = it[PODCAST.ID]!!,
                    url = it[PODCAST.URL]!!,
                    etag = it[PODCAST.ETAG],
                    lastModified = it[PODCAST.LAST_MODIFIED],
                    checkedAt = it[PODCAST.CHECKED_AT],
                    failures = it[PODCAST.FAILURES]!!,
                )
            }

    /**
     * Adds the podcast when nobody has it yet, its feed can be read later.
     *
     * @return null when the user already had it.
     */
    suspend fun subscribe(
        userId: UserId,
        url: String,
        title: String,
    ): MetadataId? =
        db.transactionCoroutine { configuration ->
            val transaction = configuration.dsl()
            transaction
                .insertInto(PODCAST)
                .set(PODCAST.ID, MetadataId(ObjectId.next()))
                .set(PODCAST.URL, url)
                .set(PODCAST.TITLE, title)
                .set(PODCAST.IS_EXPLICIT, false)
                .set(PODCAST.FAILURES, 0)
                .onConflictDoNothing()
                .awaitFirstOrNull()
            val id = transaction
                .select(PODCAST.ID)
                .from(PODCAST)
                .where(PODCAST.URL.eq(url))
                .awaitFirst()
                .value1()!!
            val isAdded = transaction
                .insertInto(PODCAST_SUBSCRIPTION)
                .set(PODCAST_SUBSCRIPTION.USER_ID, userId)
                .set(PODCAST_SUBSCRIPTION.PODCAST_ID, id)
                .set(PODCAST_SUBSCRIPTION.SPEED, USUAL_SPEED)
                .set(PODCAST_SUBSCRIPTION.SUBSCRIBED_AT, Clock.System.now())
                .onConflictDoNothing()
                .awaitFirstOrNull() == 1
            id.takeIf { isAdded }
        }

    /**
     * Also forgets what the user has played.
     *
     * @return false when the user hasn't subscribed to it.
     */
    suspend fun unsubscribe(
        userId: UserId,
        podcastId: MetadataId,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val transaction = configuration.dsl()
            val isRemoved = transaction
                .deleteFrom(PODCAST_SUBSCRIPTION)
                .where(PODCAST_SUBSCRIPTION.USER_ID.eq(userId), PODCAST_SUBSCRIPTION.PODCAST_ID.eq(podcastId))
                .awaitFirstOrNull() == 1
            if (isRemoved) {
                transaction
                    .deleteFrom(PODCAST_EPISODE_STATE)
                    .where(
                        PODCAST_EPISODE_STATE.USER_ID.eq(userId),
                        PODCAST_EPISODE_STATE.EPISODE_ID.`in`(
                            select(PODCAST_EPISODE.ID).from(PODCAST_EPISODE).where(PODCAST_EPISODE.PODCAST_ID.eq(podcastId)),
                        ),
                    ).awaitFirstOrNull()
            }
            isRemoved
        }

    /** Podcasts that nobody has anymore, also because the user was deleted. */
    suspend fun deleteAbandoned() {
        db
            .deleteFrom(PODCAST)
            .where(PODCAST.ID.notIn(select(PODCAST_SUBSCRIPTION.PODCAST_ID).from(PODCAST_SUBSCRIPTION)))
            .awaitFirstOrNull()
    }

    /** Keeps the ids of episodes that are known already, and episodes that are no longer in the feed. */
    suspend fun saveFeed(
        podcastId: MetadataId,
        feed: PodcastFeed,
        etag: String?,
        lastModified: String?,
    ) = db.transactionCoroutine { configuration ->
        val transaction = configuration.dsl()
        transaction
            .update(PODCAST)
            .set(PODCAST.TITLE, feed.title)
            .set(PODCAST.AUTHOR, feed.author)
            .set(PODCAST.DESCRIPTION, feed.description)
            .set(PODCAST.SITE_URL, feed.siteUrl)
            .set(PODCAST.IMAGE_URL, feed.imageUrl)
            .set(PODCAST.IS_EXPLICIT, feed.isExplicit)
            .set(PODCAST.ETAG, etag)
            .set(PODCAST.LAST_MODIFIED, lastModified)
            .set(PODCAST.CHECKED_AT, Clock.System.now())
            .set(PODCAST.FAILURES, 0)
            .where(PODCAST.ID.eq(podcastId))
            .awaitFirstOrNull()
        feed.episodes.forEach { transaction.save(podcastId, it) }
        transaction
            .deleteFrom(PODCAST_EPISODE)
            .where(
                PODCAST_EPISODE.PODCAST_ID.eq(podcastId),
                PODCAST_EPISODE.ID.notIn(
                    select(PODCAST_EPISODE.ID)
                        .from(PODCAST_EPISODE)
                        .where(PODCAST_EPISODE.PODCAST_ID.eq(podcastId))
                        .orderBy(PODCAST_EPISODE.PUBLISHED_AT.desc())
                        .limit(MAX_PODCAST_EPISODES),
                ),
            ).awaitFirstOrNull()
    }

    private suspend fun DSLContext.save(
        podcastId: MetadataId,
        episode: PodcastFeedEpisode,
    ) {
        val chapters = episode.chapters.ifEmpty { null }?.let { Json.encodeToString(it) }
        val values = buildMap<Field<*>, Any?> {
            put(PODCAST_EPISODE.TITLE, episode.title)
            put(PODCAST_EPISODE.DESCRIPTION, episode.description)
            put(PODCAST_EPISODE.AUDIO_URL, episode.audioUrl)
            put(PODCAST_EPISODE.MIME_TYPE, episode.mimeType)
            put(PODCAST_EPISODE.SIZE_BYTES, episode.sizeBytes)
            put(PODCAST_EPISODE.DURATION_MS, episode.duration?.inWholeMilliseconds)
            put(PODCAST_EPISODE.IS_EXPLICIT, episode.isExplicit)
            put(PODCAST_EPISODE.CHAPTERS_URL, episode.chaptersUrl)
            episode.publishedAt?.let { put(PODCAST_EPISODE.PUBLISHED_AT, it) }
            // Those that were loaded from their own address stay.
            if (chapters != null) put(PODCAST_EPISODE.CHAPTERS, chapters)
        }
        insertInto(PODCAST_EPISODE)
            .set(PODCAST_EPISODE.ID, MetadataId(ObjectId.next()))
            .set(PODCAST_EPISODE.PODCAST_ID, podcastId)
            .set(PODCAST_EPISODE.GUID, episode.guid)
            .set(PODCAST_EPISODE.PUBLISHED_AT, Clock.System.now())
            .set(values)
            .onConflict(PODCAST_EPISODE.PODCAST_ID, PODCAST_EPISODE.GUID)
            .doUpdate()
            .set(values)
            .awaitFirstOrNull()
    }

    /** The feed is the same as last time. */
    suspend fun saveUnchanged(podcastId: MetadataId) {
        db
            .update(PODCAST)
            .set(PODCAST.CHECKED_AT, Clock.System.now())
            .set(PODCAST.FAILURES, 0)
            .where(PODCAST.ID.eq(podcastId))
            .awaitFirstOrNull()
    }

    suspend fun saveFailure(podcastId: MetadataId) {
        db
            .update(PODCAST)
            .set(PODCAST.CHECKED_AT, Clock.System.now())
            .set(PODCAST.FAILURES, PODCAST.FAILURES.plus(1))
            .where(PODCAST.ID.eq(podcastId))
            .awaitFirstOrNull()
    }

    /** The address of the cover, null when there is none or nobody of [accesses] may see it. */
    suspend fun findImageUrl(
        podcastId: MetadataId,
        accesses: List<ContentAccess>,
    ): String? {
        val (url, isExplicit) = db
            .select(PODCAST.IMAGE_URL, PODCAST.IS_EXPLICIT)
            .from(PODCAST)
            .where(PODCAST.ID.eq(podcastId))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        return url?.takeIf { accesses.any { it.allowsPodcast(isExplicit == true) } }
    }

    private suspend fun findPodcasts(
        userId: UserId,
        access: ContentAccess,
        condition: Condition,
    ): List<Record> =
        db
            .select(PODCAST.asterisk())
            .from(PODCAST)
            .join(PODCAST_SUBSCRIPTION)
            .on(PODCAST_SUBSCRIPTION.PODCAST_ID.eq(PODCAST.ID))
            .where(PODCAST_SUBSCRIPTION.USER_ID.eq(userId), access.allowsPodcastRow(), condition)
            .fetchAsync()
            .await()
            .sortedBy { it[PODCAST.TITLE]!!.lowercase() }

    private suspend fun findNewCounts(
        userId: UserId,
        access: ContentAccess,
    ): Map<MetadataId, Int> =
        db
            .select(PODCAST_EPISODE.PODCAST_ID, count())
            .from(PODCAST_EPISODE)
            .join(PODCAST_SUBSCRIPTION)
            .on(PODCAST_SUBSCRIPTION.PODCAST_ID.eq(PODCAST_EPISODE.PODCAST_ID), PODCAST_SUBSCRIPTION.USER_ID.eq(userId))
            .leftJoin(PODCAST_EPISODE_STATE)
            .on(PODCAST_EPISODE_STATE.EPISODE_ID.eq(PODCAST_EPISODE.ID), PODCAST_EPISODE_STATE.USER_ID.eq(userId))
            .where(isNew(), access.allowsEpisodeRow())
            .groupBy(PODCAST_EPISODE.PODCAST_ID)
            .fetchAsync()
            .await()
            .associate { (id, count) -> id!! to count }

    private suspend fun findEpisode(
        userId: UserId,
        episodeId: MetadataId,
        access: ContentAccess,
    ): Record? =
        selectEpisodes(
            userId = userId,
            access = access,
            condition = PODCAST_EPISODE.ID.eq(episodeId),
            // They can be too large for a whole list.
            details = listOf(PODCAST_EPISODE.DESCRIPTION, PODCAST_EPISODE.CHAPTERS),
        ).fetchAsync()
            .await()
            .firstOrNull()

    private fun selectEpisodes(
        userId: UserId,
        access: ContentAccess,
        condition: Condition,
        details: List<Field<*>> = emptyList(),
    ) = db
        .select(EPISODE_COLUMNS + summary + details)
        .from(PODCAST_EPISODE)
        .join(PODCAST)
        .on(PODCAST.ID.eq(PODCAST_EPISODE.PODCAST_ID))
        .join(PODCAST_SUBSCRIPTION)
        .on(PODCAST_SUBSCRIPTION.PODCAST_ID.eq(PODCAST.ID), PODCAST_SUBSCRIPTION.USER_ID.eq(userId))
        .leftJoin(PODCAST_EPISODE_STATE)
        .on(PODCAST_EPISODE_STATE.EPISODE_ID.eq(PODCAST_EPISODE.ID), PODCAST_EPISODE_STATE.USER_ID.eq(userId))
        .where(access.allowsPodcastRow(), access.allowsEpisodeRow(), condition)

    /** Needs the subscription and state of the user. */
    private fun isNew(): Condition =
        PODCAST_EPISODE_STATE.EPISODE_ID.isNull.and(PODCAST_EPISODE.PUBLISHED_AT.gt(PODCAST_SUBSCRIPTION.SUBSCRIBED_AT))

    private fun ContentAccess.allowsPodcastRow(): Condition =
        when {
            allowsPodcast(isExplicit = true) -> noCondition()
            allowsPodcasts -> PODCAST.IS_EXPLICIT.isFalse
            else -> falseCondition()
        }

    private fun ContentAccess.allowsEpisodeRow(): Condition =
        if (allowsPodcast(isExplicit = true)) noCondition() else PODCAST_EPISODE.IS_EXPLICIT.isFalse

    private fun Record.toPodcast(newCounts: Map<MetadataId, Int>): Podcast {
        val id = this[PODCAST.ID]!!
        return Podcast(
            id = id,
            title = this[PODCAST.TITLE]!!,
            author = this[PODCAST.AUTHOR],
            coverId = id.takeIf { this[PODCAST.IMAGE_URL] != null },
            newCount = newCounts[id] ?: 0,
        )
    }

    private fun Record.toEpisode(): PodcastEpisode {
        val podcastId = this[PODCAST_EPISODE.PODCAST_ID]!!
        val publishedAt = this[PODCAST_EPISODE.PUBLISHED_AT]!!
        val progress = this[PODCAST_EPISODE_STATE.UPDATED_AT]?.let { updatedAt ->
            AudiobookProgress(this[PODCAST_EPISODE_STATE.POSITION_MS]!!.milliseconds, updatedAt, this[PODCAST_EPISODE_STATE.IS_PLAYED]!!)
        }
        return PodcastEpisode(
            id = this[PODCAST_EPISODE.ID]!!,
            title = this[PODCAST_EPISODE.TITLE]!!,
            podcast = Podcast(
                id = podcastId,
                title = this[PODCAST.TITLE]!!,
                author = this[PODCAST.AUTHOR],
                coverId = podcastId.takeIf { this[PODCAST.IMAGE_URL] != null },
            ),
            summary = this[summary]?.replace('\n', ' '),
            publishedAt = publishedAt,
            duration = this[PODCAST_EPISODE.DURATION_MS]?.milliseconds ?: ZERO,
            progress = progress,
            isNew = progress == null && publishedAt > this[PODCAST_SUBSCRIPTION.SUBSCRIBED_AT]!!,
        )
    }

    private fun Record.playingTime(): Duration =
        this[PODCAST_EPISODE.DURATION_MS]?.milliseconds
            ?: this[PODCAST_EPISODE.SIZE_BYTES]?.let { (it / BYTES_PER_MS).milliseconds }
            ?: ASSUMED_DURATION

    private suspend fun hasState(
        userId: UserId,
        episodeId: MetadataId,
    ): Boolean =
        db
            .select(PODCAST_EPISODE_STATE.EPISODE_ID)
            .from(PODCAST_EPISODE_STATE)
            .where(PODCAST_EPISODE_STATE.USER_ID.eq(userId), PODCAST_EPISODE_STATE.EPISODE_ID.eq(episodeId))
            .fetchAsync()
            .await()
            .isNotEmpty

    private suspend fun saveState(
        userId: UserId,
        episodeId: MetadataId,
        position: Duration,
        isPlayed: Boolean,
    ) {
        val now = Clock.System.now()
        db
            .insertInto(PODCAST_EPISODE_STATE)
            .set(PODCAST_EPISODE_STATE.USER_ID, userId)
            .set(PODCAST_EPISODE_STATE.EPISODE_ID, episodeId)
            .set(PODCAST_EPISODE_STATE.POSITION_MS, position.inWholeMilliseconds)
            .set(PODCAST_EPISODE_STATE.IS_PLAYED, isPlayed)
            .set(PODCAST_EPISODE_STATE.UPDATED_AT, now)
            .onConflict(PODCAST_EPISODE_STATE.USER_ID, PODCAST_EPISODE_STATE.EPISODE_ID)
            .doUpdate()
            .set(PODCAST_EPISODE_STATE.POSITION_MS, position.inWholeMilliseconds)
            .set(PODCAST_EPISODE_STATE.IS_PLAYED, isPlayed)
            .set(PODCAST_EPISODE_STATE.UPDATED_AT, now)
            .awaitFirstOrNull()
    }
}
