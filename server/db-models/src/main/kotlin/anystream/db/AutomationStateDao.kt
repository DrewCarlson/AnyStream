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
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.api.AutomationCounts
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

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
     * Turns it on together with what is decided about the movies that are missing already. Changes nothing when it's on.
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
            .where(isSearched(), WANTED_ITEM.SUGGESTS_BECAUSE.eq(SuggestReason.EXISTING))
            .awaitFirstOrNull()
        // What was suggested for them is judged again soon.
        val missing = select(WANTED_ITEM.STORED_SEARCH_ID)
            .from(WANTED_ITEM)
            .where(
                isSearched(),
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
        // Until they are loaded, the date of the item is only a guess that can be months too late.
        val loaded = select(TITLE_SEARCH_INFO.METADATA_ID).from(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.DATES_LOADED_AT.isNotNull)
        val upcoming = select(METADATA.ID).from(METADATA).where(METADATA.FIRST_AVAILABLE_AT.gt(now))
        val hasUnknownDate = WANTED_ITEM.METADATA_ID.notIn(loaded).and(WANTED_ITEM.METADATA_ID.notIn(upcoming))
        update(WANTED_ITEM)
            .set(WANTED_ITEM.SUGGESTS_BECAUSE, SuggestReason.EXISTING)
            .where(
                isSearched(),
                WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE),
                WANTED_ITEM.SUGGESTS_BECAUSE.isNull,
                WANTED_ITEM.AVAILABLE_AT
                    .le(now)
                    .or(isOldWithoutDate)
                    .or(hasUnknownDate),
            ).awaitFirstOrNull()
    }

    private fun isSearched(): Condition =
        WANTED_ITEM.VERSION_ID.`in`(
            select(WANTED_VERSION.ID)
                .from(WANTED_VERSION)
                .where(WANTED_VERSION.IS_MONITORED.isTrue, WANTED_VERSION.MANAGED_BY.isNull),
        )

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

    /** @param isStopEnded whether it also goes on after too many failures, which only a person decides. */
    suspend fun resume(isStopEnded: Boolean) {
        val update = db
            .update(AUTOMATION_STATE)
            .setNull(AUTOMATION_STATE.PAUSED_AT)
            .setNull(AUTOMATION_STATE.RESUME_AT)
            .setNull(AUTOMATION_STATE.PAUSED_BY)
        (if (isStopEnded) update.setNull(AUTOMATION_STATE.STOPPED_AT) else update).awaitFirstOrNull()
    }

    /** How many downloads that no person has picked are on their way into the library. */
    suspend fun countActive(): Int =
        db.fetchCountAsync(
            ACQUISITION,
            ACQUISITION.CHOSEN_BY.ne(ChosenBy.PERSON),
            ACQUISITION.STATE.`in`(ACTIVE_STATES),
            ACQUISITION.IS_SUPERSEDED.isFalse,
        )

    /**
     * How many were started for a better file, or for a movie that was available before [oldBefore]. The next release of a
     * failed download doesn't count.
     */
    suspend fun countOldStarts(
        since: Instant,
        until: Instant,
        oldBefore: Instant,
    ): Int {
        val isOld = WANTED_ITEM.AVAILABLE_AT.isNull
            .or(WANTED_ITEM.AVAILABLE_AT.lt(oldBefore))
            .or(ACQUISITION.PRESENT_FILES.ne(emptyList()))
        return db
            .selectCount()
            .from(ACQUISITION)
            .leftJoin(WANTED_ITEM)
            .on(WANTED_ITEM.VERSION_ID.eq(ACQUISITION.VERSION_ID), WANTED_ITEM.METADATA_ID.eq(ACQUISITION.METADATA_ID))
            .where(
                isAutomatic(),
                ACQUISITION.STARTED_BY.`in`(AcquisitionStart.FEED, AcquisitionStart.PLANNED_SEARCH),
                ACQUISITION.CREATED_AT.gt(since),
                ACQUISITION.CREATED_AT.le(until),
                isOld,
            ).awaitSingle()
            .value1()
    }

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

    /** Whether a person has removed a download of the title before it was finished, and there was no other one at that time. */
    suspend fun hasCancelled(
        item: WantedItemRow,
        since: Instant?,
    ): Boolean {
        val downloads = db.selectFrom(ACQUISITION).where(isFor(item)).awaitInto<AcquisitionRow>()
        return downloads.any { cancelled ->
            val at = cancelled.finishedAt
            cancelled.state == AcquisitionState.CANCELLED &&
                cancelled.importedAt == null &&
                at != null &&
                (since == null || at > since) &&
                downloads.none { it.id != cancelled.id && it.isOnItsWay(at) }
        }
    }

    private fun AcquisitionRow.isOnItsWay(at: Instant): Boolean {
        val endedAt = listOfNotNull(importedAt, finishedAt).minOrNull()
        return !isSuperseded && createdAt <= at && (endedAt == null || endedAt > at)
    }

    /** The versions that something is loaded for, also by a person. */
    suspend fun findLoadingVersions(): Set<WantedVersionId> =
        db
            .selectDistinct(ACQUISITION.VERSION_ID)
            .from(ACQUISITION)
            .where(
                ACQUISITION.STATE.`in`(ACTIVE_STATES + AcquisitionState.NEEDS_ATTENTION),
                ACQUISITION.IS_SUPERSEDED.isFalse,
                ACQUISITION.VERSION_ID.isNotNull,
            ).awaitInto<WantedVersionId>()
            .toSet()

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
        val searches = db
            .selectCount()
            .from(WANTED_ITEM)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
            .where(
                WANTED_ITEM.LAST_SEARCH_AT.gt(since),
                access.allowsDownload(WANTED_VERSION.LIBRARY_ID, WANTED_VERSION.METADATA_ID),
            ).awaitSingle()
            .value1()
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
