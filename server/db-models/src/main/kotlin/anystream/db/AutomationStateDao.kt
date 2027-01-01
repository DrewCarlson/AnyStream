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

import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_ITEM
import anystream.db.tables.references.AUTOMATION_STATE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.ShowStatus
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.api.AutomationCounts
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** How much a movie takes of the hourly budget for old ones, and also the most that a release of a show does. */
const val OLD_START_POINTS_MAX = 4

/** Those that need attention or are only seeded don't take the place of another one. */
private val ACTIVE_STATES =
    setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)

/** The home release of a movie comes in less than that after the first day in the cinema. */
private val OLD_AFTER = 365.days
private val FAULTS_OF_RELEASE = AcquisitionReason.entries.filter { it.isFaultOfRelease }

/** Whether the server downloads something by itself, and what it has done. There is always exactly one row of the state. */
@SingleIn(ServerScope::class)
@Inject
class AutomationStateDao(
    private val db: DSLContext,
) {
    suspend fun find(): AutomationStateRow = db.selectFrom(AUTOMATION_STATE).awaitInto<AutomationStateRow>().single()

    /** See [turnOn] for [AutomationMode.ON]. */
    suspend fun setMode(mode: AutomationMode) {
        db.update(AUTOMATION_STATE).set(AUTOMATION_STATE.MODE, mode).awaitFirstOrNull()
    }

    /**
     * Turns it on together with what is decided about the movies and episodes that are missing already. Changes nothing when it's on.
     *
     * @param includesMissing whether they are downloaded too, otherwise their releases are only suggested from now on.
     */
    suspend fun turnOn(
        includesMissing: Boolean,
        now: Instant,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val updated = tx
                .update(AUTOMATION_STATE)
                .set(AUTOMATION_STATE.MODE, AutomationMode.ON)
                .where(AUTOMATION_STATE.MODE.ne(AutomationMode.ON))
                .awaitFirstOrNull()
            if (updated != 1) return@transactionCoroutine
            if (includesMissing) tx.includeMissing(now) else tx.excludeMissing(now)
        }
    }

    private suspend fun DSLContext.includeMissing(now: Instant) {
        update(WANTED_ITEM)
            .setNull(WANTED_ITEM.SUGGESTS_BECAUSE)
            .where(isSearchedItem(), WANTED_ITEM.SUGGESTS_BECAUSE.eq(SuggestReason.EXISTING))
            .awaitFirstOrNull()
        // What was suggested for them is judged again soon.
        val missing = select(WANTED_ITEM.STORED_SEARCH_ID)
            .from(WANTED_ITEM)
            .where(
                isSearchedItem(),
                WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE),
                WANTED_ITEM.SUGGESTS_BECAUSE.isNull,
                WANTED_ITEM.STORED_SEARCH_ID.isNotNull,
            )
        update(RELEASE_SEARCH)
            .set(RELEASE_SEARCH.PURPOSE, StoredSearchPurpose.WAITING)
            .set(RELEASE_SEARCH.DECIDE_AT, now)
            .where(RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.SUGGESTED), RELEASE_SEARCH.ID.`in`(missing))
            .awaitFirstOrNull()
    }

    private suspend fun DSLContext.excludeMissing(now: Instant) {
        // Their dates can be loaded later, and then they would look like new ones.
        val old = select(METADATA.ID).from(METADATA).where(METADATA.FIRST_AVAILABLE_AT.lt(now - OLD_AFTER))
        val isOldWithoutDate = WANTED_ITEM.AVAILABLE_AT.isNull.and(WANTED_ITEM.METADATA_ID.`in`(old))
        // Until they are loaded, the date of the item is only a guess that can be months too late. Episodes never have such dates.
        val movies = select(METADATA.ID).from(METADATA).where(METADATA.MEDIA_TYPE.eq(MediaType.MOVIE))
        val loaded = select(TITLE_SEARCH_INFO.METADATA_ID).from(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.DATES_LOADED_AT.isNotNull)
        val upcoming = select(METADATA.ID).from(METADATA).where(METADATA.FIRST_AVAILABLE_AT.gt(now))
        val hasUnknownDate = WANTED_ITEM.METADATA_ID
            .`in`(movies)
            .and(WANTED_ITEM.METADATA_ID.notIn(loaded))
            .and(WANTED_ITEM.METADATA_ID.notIn(upcoming))
        val isMissing = WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE).and(WANTED_ITEM.SUGGESTS_BECAUSE.isNull)
        val isOld = WANTED_ITEM.AVAILABLE_AT
            .le(now)
            .or(isOldWithoutDate)
            .or(hasUnknownDate)
            .or(WANTED_ITEM.AVAILABLE_AT.isNull.and(hasAiredWithoutDate(now)))
        // What was requested is still downloaded, and is held back once the request has ended.
        val requested = selectFrom(WANTED_ITEM)
            .where(isSearchedItem(), WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull, isMissing, isOld)
            .awaitInto<WantedItemRow>()
        requested.groupBy({ it.versionId }, { it.metadataId }).forEach { (versionId, ids) ->
            holdBackLater(versionId, ids.associateWith { SuggestReason.EXISTING })
        }
        update(WANTED_ITEM)
            .set(WANTED_ITEM.SUGGESTS_BECAUSE, SuggestReason.EXISTING)
            .where(isSearchedItem(), WANTED_ITEM.REQUEST_GRANTED_AT.isNull, isMissing, isOld)
            .awaitFirstOrNull()
    }

    /** Whether it's an episode that must have aired, because a later one has or the show is over. */
    private fun hasAiredWithoutDate(now: Instant): Condition {
        val episode = METADATA.`as`("episode")
        val show = METADATA.`as`("show")
        val later = METADATA.`as`("later")
        val isLater = later.PARENT_INDEX
            .eq(episode.PARENT_INDEX)
            .and(later.INDEX.gt(episode.INDEX))
            // Specials air at any time.
            .or(episode.PARENT_INDEX.gt(0).and(later.PARENT_INDEX.gt(episode.PARENT_INDEX)))
        val laterAired = selectOne()
            .from(later)
            .where(
                later.ROOT_ID.eq(episode.ROOT_ID),
                later.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                later.FIRST_AVAILABLE_AT.le(now),
                isLater,
            )
        return exists(
            selectOne()
                .from(episode)
                .join(show)
                .on(show.ID.eq(episode.ROOT_ID))
                .where(
                    episode.ID.eq(WANTED_ITEM.METADATA_ID),
                    episode.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                    show.SHOW_STATUS.eq(ShowStatus.ENDED).or(exists(laterAired)),
                ),
        )
    }

    /** @param resumeAt null until somebody resumes it. */
    suspend fun pause(
        at: Instant,
        resumeAt: Instant?,
        userId: UserId?,
    ) {
        db
            .update(AUTOMATION_STATE)
            .set(AUTOMATION_STATE.PAUSED_AT, at)
            .set(AUTOMATION_STATE.RESUME_AT, resumeAt)
            .set(AUTOMATION_STATE.PAUSED_BY, userId)
            .awaitFirstOrNull()
    }

    /** After too many failures. */
    suspend fun stop(at: Instant) {
        db.update(AUTOMATION_STATE).set(AUTOMATION_STATE.STOPPED_AT, at).awaitFirstOrNull()
    }

    /** @param continuedAt when a person also goes on after too many failures, null when only the pause ends. */
    suspend fun resume(continuedAt: Instant?) {
        val update = db
            .update(AUTOMATION_STATE)
            .setNull(AUTOMATION_STATE.PAUSED_AT)
            .setNull(AUTOMATION_STATE.RESUME_AT)
            .setNull(AUTOMATION_STATE.PAUSED_BY)
        val all = if (continuedAt == null) {
            update
        } else {
            update.setNull(AUTOMATION_STATE.STOPPED_AT).set(AUTOMATION_STATE.CONTINUED_AT, continuedAt)
        }
        all.awaitFirstOrNull()
    }

    /** The versions of which a request lets the server download something at the moment. */
    suspend fun findRequestedVersions(): Set<WantedVersionId> =
        db
            .fetchAsync(requestedVersions())
            .await()
            .map { it.value1()!! }
            .toSet()

    /** The specials of shows that somebody has chosen. */
    suspend fun findSpecials(): Set<MetadataId> =
        db
            .selectDistinct(WANTED_ITEM.METADATA_ID)
            .from(WANTED_ITEM)
            .join(METADATA)
            .on(METADATA.ID.eq(WANTED_ITEM.METADATA_ID))
            .where(WANTED_ITEM.IS_MONITORED.isTrue, METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE), METADATA.PARENT_INDEX.eq(0))
            .awaitInto<MetadataId>()
            .toSet()

    /** What is searched by itself, has no file, and came out between [from] and [until]. The oldest first. */
    suspend fun findNewMissing(
        from: Instant,
        until: Instant,
    ): List<WantedItemRow> =
        db
            .selectFrom(WANTED_ITEM)
            .where(
                isSearchedItem(),
                WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE),
                WANTED_ITEM.AVAILABLE_AT.ge(from),
                WANTED_ITEM.AVAILABLE_AT.le(until),
            ).orderBy(WANTED_ITEM.AVAILABLE_AT, WANTED_ITEM.VERSION_ID, WANTED_ITEM.METADATA_ID)
            .awaitInto()

    /** How many downloads that no person has picked are on their way into the library. */
    suspend fun countActive(): Int =
        db.fetchCountAsync(
            ACQUISITION,
            ACQUISITION.CHOSEN_BY.ne(ChosenBy.PERSON),
            ACQUISITION.STATE.`in`(ACTIVE_STATES),
            ACQUISITION.IS_SUPERSEDED.isFalse,
        )

    /**
     * What was started for better files, or for movies and episodes that were available before [oldBefore]. A movie counts
     * [OLD_START_POINTS_MAX], a release of a show as much as it has episodes, but not more than a movie. The next release of a failed
     * download doesn't count.
     */
    suspend fun countOldStartPoints(
        since: Instant,
        until: Instant,
        oldBefore: Instant,
    ): Int =
        findDownloads(
            ACQUISITION.STARTED_BY.`in`(AcquisitionStart.FEED, AcquisitionStart.PLANNED_SEARCH),
            ACQUISITION.CREATED_AT.gt(since),
            ACQUISITION.CREATED_AT.le(until),
        ).filter { it.isOld(oldBefore) }.sumOf { it.points }

    /** How many downloads for old episodes or better files of the show are on their way. */
    suspend fun countOldDownloads(
        titleId: MetadataId,
        oldBefore: Instant,
    ): Int =
        findDownloads(
            ACQUISITION.METADATA_ID.eq(titleId),
            ACQUISITION.STATE.`in`(ACTIVE_STATES),
            ACQUISITION.IS_SUPERSEDED.isFalse,
        ).count { it.isOld(oldBefore) }

    private suspend fun findDownloads(vararg conditions: Condition): List<AutomaticDownload> =
        db
            .select(
                ACQUISITION.ID,
                ACQUISITION.METADATA_ID,
                ACQUISITION.PRESENT_FILES,
                ACQUISITION_ITEM.METADATA_ID,
                WANTED_ITEM.AVAILABLE_AT,
            ).from(ACQUISITION)
            .leftJoin(ACQUISITION_ITEM)
            .on(ACQUISITION_ITEM.ACQUISITION_ID.eq(ACQUISITION.ID))
            .leftJoin(WANTED_ITEM)
            .on(WANTED_ITEM.VERSION_ID.eq(ACQUISITION.VERSION_ID), WANTED_ITEM.METADATA_ID.eq(ACQUISITION_ITEM.METADATA_ID))
            .where(isAutomatic(), *conditions)
            .fetchAsync()
            .await()
            .groupBy { it.value1() }
            .values
            .map { rows ->
                val first = rows.first()
                AutomaticDownload(
                    replacesFiles = !first.value3().isNullOrEmpty(),
                    isMovie = rows.all { it.value4() == null || it.value4() == first.value2() },
                    availableAt = rows.map { it.value5() },
                )
            }

    /** @property availableAt of each item, null when it isn't known. */
    private class AutomaticDownload(
        val replacesFiles: Boolean,
        val isMovie: Boolean,
        val availableAt: List<Instant?>,
    ) {
        val points: Int get() = if (isMovie) OLD_START_POINTS_MAX else availableAt.size.coerceAtMost(OLD_START_POINTS_MAX)

        fun isOld(oldBefore: Instant): Boolean = replacesFiles || availableAt.all { it == null || it < oldBefore }
    }

    /** What the failed automatic downloads with several episodes were for, when their release was to blame. */
    suspend fun findFailedPacks(since: Instant): List<Set<WantedKey>> =
        db
            .select(ACQUISITION.ID, ACQUISITION.VERSION_ID, ACQUISITION_ITEM.METADATA_ID)
            .from(ACQUISITION)
            .join(ACQUISITION_ITEM)
            .on(ACQUISITION_ITEM.ACQUISITION_ID.eq(ACQUISITION.ID))
            .where(
                isAutomatic(),
                ACQUISITION.STATE.eq(AcquisitionState.FAILED),
                ACQUISITION.REASON.`in`(FAULTS_OF_RELEASE),
                ACQUISITION.CREATED_AT.gt(since),
                ACQUISITION.VERSION_ID.isNotNull,
            ).orderBy(ACQUISITION.CREATED_AT)
            .fetchAsync()
            .await()
            .groupBy({ it.value1() }, { WantedKey(it.value2()!!, it.value3()!!) })
            .values
            .filter { it.size > 1 }
            .map { it.toSet() }

    /**
     * Whether the last [count] automatic downloads have all failed without a fault of their release.
     *
     * @param since when a person has last continued after such failures, null to look at all of them.
     */
    suspend fun haveAllFailed(
        count: Int,
        since: Instant?,
    ): Boolean {
        val ended = db
            .select(ACQUISITION.STATE, ACQUISITION.REASON)
            .from(ACQUISITION)
            .where(
                isAutomatic(),
                ACQUISITION.STATE.`in`(AcquisitionState.FAILED, AcquisitionState.SEEDING, AcquisitionState.FINISHED),
                since?.let(ACQUISITION.CREATED_AT::gt) ?: noCondition(),
            ).orderBy(ACQUISITION.CREATED_AT.desc())
            .limit(count)
            .fetchAsync()
            .await()
        return ended.size == count &&
            ended.all { (state, reason) -> state == AcquisitionState.FAILED && reason?.isFaultOfRelease != true }
    }

    /** @param since see [haveAllFailed]. */
    suspend fun countNeedingAttention(since: Instant?): Int =
        db.fetchCountAsync(
            ACQUISITION,
            isAutomatic(),
            ACQUISITION.STATE.eq(AcquisitionState.NEEDS_ATTENTION),
            since?.let(ACQUISITION.CREATED_AT::gt) ?: noCondition(),
        )

    /** How many automatic downloads of the title since then had a bad release, or one that wasn't better than the file. */
    suspend fun countBadAttempts(
        item: WantedItemRow,
        since: Instant,
    ): Int {
        val isSkipped = ACQUISITION.ID.`in`(
            select(ACQUISITION_ITEM.ACQUISITION_ID)
                .from(ACQUISITION_ITEM)
                .where(ACQUISITION_ITEM.METADATA_ID.eq(item.metadataId), ACQUISITION_ITEM.STATE.eq(AcquisitionItemState.SKIPPED)),
        )
        val isBad = ACQUISITION.STATE.eq(AcquisitionState.FAILED).and(ACQUISITION.REASON.`in`(FAULTS_OF_RELEASE))
        return db.fetchCountAsync(ACQUISITION, isAutomatic(), isFor(item), ACQUISITION.CREATED_AT.gt(since), isBad.or(isSkipped))
    }

    /**
     * Whether a person has removed a download of the title before it was finished, and there was no other one at that time.
     * One that turned out not to have the episode doesn't count.
     */
    suspend fun hasCancelled(
        item: WantedItemRow,
        since: Instant?,
    ): Boolean {
        val downloads = db.selectFrom(ACQUISITION).where(isFor(item)).awaitInto<AcquisitionRow>()
        val cancelled = downloads.filter { download ->
            val at = download.finishedAt
            download.state == AcquisitionState.CANCELLED &&
                download.importedAt == null &&
                at != null &&
                (since == null || at > since) &&
                downloads.none { it.id != download.id && it.isOnItsWay(at) }
        }
        if (cancelled.isEmpty()) return false
        val included = db.fetchCountAsync(
            ACQUISITION_ITEM,
            ACQUISITION_ITEM.ACQUISITION_ID.`in`(cancelled.map { it.id }),
            ACQUISITION_ITEM.METADATA_ID.eq(item.metadataId),
            ACQUISITION_ITEM.STATE.ne(AcquisitionItemState.NOT_INCLUDED),
        )
        return included > 0
    }

    private fun AcquisitionRow.isOnItsWay(at: Instant): Boolean {
        val endedAt = listOfNotNull(importedAt, finishedAt).minOrNull()
        return !isSuperseded && createdAt <= at && (endedAt == null || endedAt > at)
    }

    /**
     * The movies and episodes that something is loaded for, also by a person. Without episodes that their download turned out not to have.
     */
    suspend fun findLoadingItems(): Set<WantedKey> {
        val isIncluded = ACQUISITION_ITEM.METADATA_ID.isNull
            .or(ACQUISITION_ITEM.METADATA_ID.eq(ACQUISITION.METADATA_ID))
            .or(ACQUISITION_ITEM.STATE.ne(AcquisitionItemState.NOT_INCLUDED))
        return db
            .selectDistinct(ACQUISITION.VERSION_ID, coalesce(ACQUISITION_ITEM.METADATA_ID, ACQUISITION.METADATA_ID))
            .from(ACQUISITION)
            .leftJoin(ACQUISITION_ITEM)
            .on(ACQUISITION_ITEM.ACQUISITION_ID.eq(ACQUISITION.ID))
            .where(
                ACQUISITION.STATE.`in`(ACTIVE_STATES + AcquisitionState.NEEDS_ATTENTION),
                ACQUISITION.IS_SUPERSEDED.isFalse,
                ACQUISITION.VERSION_ID.isNotNull,
                ACQUISITION.METADATA_ID.isNotNull,
                isIncluded,
            ).fetchAsync()
            .await()
            .mapTo(HashSet()) { (versionId, metadataId) -> WantedKey(versionId!!, metadataId!!) }
    }

    /** Only of titles that the user can see. */
    suspend fun count(
        access: ContentAccess,
        since: Instant,
    ): AutomationCounts {
        suspend fun countDownloads(vararg conditions: Condition): Int =
            db.fetchCountAsync(
                ACQUISITION,
                isAutomatic(),
                access.allowsDownload(ACQUISITION.LIBRARY_ID, ACQUISITION.METADATA_ID),
                *conditions,
            )
        // One search can be for several episodes, which have the same time then.
        val searches = db
            .selectDistinct(WANTED_ITEM.VERSION_ID, WANTED_ITEM.LAST_SEARCH_AT)
            .from(WANTED_ITEM)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
            .where(
                WANTED_ITEM.LAST_SEARCH_AT.gt(since),
                access.allowsDownload(WANTED_VERSION.LIBRARY_ID, WANTED_VERSION.METADATA_ID),
            ).fetchAsync()
            .await()
            .size
        val suggestions = db.fetchCountAsync(
            RELEASE_SEARCH,
            RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.SUGGESTED),
            RELEASE_SEARCH.FOUND_AT.gt(since),
            access.allowsDownload(RELEASE_SEARCH.LIBRARY_ID, RELEASE_SEARCH.METADATA_ID),
        )
        return AutomationCounts(
            searches = searches,
            suggestions = suggestions,
            downloads = countDownloads(ACQUISITION.CREATED_AT.gt(since)),
            imports = countDownloads(ACQUISITION.IMPORTED_AT.gt(since)),
            failures = countDownloads(ACQUISITION.STATE.eq(AcquisitionState.FAILED), ACQUISITION.FINISHED_AT.gt(since)),
        )
    }

    private fun isAutomatic(): Condition = ACQUISITION.CHOSEN_BY.eq(ChosenBy.SERVER)

    private fun isFor(item: WantedItemRow): Condition =
        ACQUISITION.VERSION_ID
            .eq(item.versionId)
            .and(
                ACQUISITION.ID.`in`(
                    select(ACQUISITION_ITEM.ACQUISITION_ID)
                        .from(ACQUISITION_ITEM)
                        .where(ACQUISITION_ITEM.METADATA_ID.eq(item.metadataId)),
                ),
            )
}
