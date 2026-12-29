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

import anystream.db.tables.records.AcquisitionEventRecord
import anystream.db.tables.records.AcquisitionFileRecord
import anystream.db.tables.records.AcquisitionItemRecord
import anystream.db.tables.records.AcquisitionRecord
import anystream.db.tables.records.AcquisitionReplacedFileRecord
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_EVENT
import anystream.db.tables.references.ACQUISITION_FILE
import anystream.db.tables.references.ACQUISITION_ITEM
import anystream.db.tables.references.ACQUISITION_REPLACED_FILE
import anystream.db.tables.references.ACQUISITION_SOURCE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RECYCLED_FILE
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionEventRow
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemRow
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.ImportStep
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.ReleaseSearchRow
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.ClientDownloadState
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

private val FINAL_STATES = AcquisitionState.entries.filterTo(mutableSetOf()) { it.isFinal }
private val OPEN_STATES = AcquisitionState.entries.toSet() - FINAL_STATES

/** The states from which a download can still be sent. */
private val UNSENT_STATES = setOf(AcquisitionState.SENDING, AcquisitionState.NEEDS_ATTENTION)

/** The steps in which nothing was written yet, so that a file can still be planned in another way. */
private val UNSTARTED_STEPS = setOf(ImportStep.PLANNED, ImportStep.SKIPPED)

/** After these, nothing is left to do for the files themselves. */
private val ENDED_STEPS = UNSTARTED_STEPS + setOf(ImportStep.REPLACING, ImportStep.DONE)

/** Whoever starts one of these doesn't want what was chosen before anymore. */
private val STARTS_BY_PERSON = setOf(AcquisitionStart.USER, AcquisitionStart.SEARCH_RESULT, AcquisitionStart.ASSIGNED)

/** A download with the movie or the episodes that it's for. */
data class AcquisitionEntry(
    val acquisition: AcquisitionRow,
    val items: List<AcquisitionItemRow>,
)

/** @property expiresAt null for good. */
class ReleaseBlocking(
    val expiresAt: Instant?,
    /** Whether nobody should get it, like one with a program instead of a video. */
    val isForAllTitles: Boolean = false,
)

/**
 * A change of the state together with everything that must not get lost when the server stops in between.
 *
 * @property reason of the new state, the one before is always removed.
 * @property removal what to do in the client. It's ignored for borrowed downloads, which are never changed there.
 * @property event what is written into the history.
 * @property items what it's for from now on, null when that stays.
 * @property quality for the [event], when it's known better than from the name.
 * @property change more fields to change. It can't change the state.
 */
class AcquisitionTransition(
    val to: AcquisitionState,
    val at: Instant,
    val reason: AcquisitionReason? = null,
    val reasonDetail: String? = null,
    val removal: AcquisitionRemoval? = null,
    val event: AcquisitionEventKind? = null,
    val blocking: ReleaseBlocking? = null,
    val userId: UserId? = null,
    val items: Collection<MetadataId>? = null,
    val quality: String? = null,
    val change: (AcquisitionRow) -> AcquisitionRow = { it },
)

/** What the client last said about a download. */
class AcquisitionProgress(
    val id: AcquisitionId,
    val clientState: ClientDownloadState,
    val sizeBytes: Long?,
    val leftBytes: Long?,
    val progressAt: Instant?,
    val idleSeconds: Long,
)

/** @property nextCursor for the next page, null on the last one. */
class AcquisitionEventPage(
    val events: List<AcquisitionEventRow>,
    val nextCursor: Int?,
)

/** The downloads of the server from sending to seeding, the files of their imports, and the history. */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionDao(
    private val db: DSLContext,
) {
    /**
     * Stores a download before it's sent. One that a person asked for ends the search for other releases of the same movie or episodes.
     *
     * @param source what to send, encrypted. Null for one that is in a client already.
     * @return false when it's being downloaded already, or when the one before doesn't need another release anymore.
     */
    suspend fun insert(
        acquisition: AcquisitionRow,
        items: Collection<MetadataId>,
        source: String? = null,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val hash = acquisition.infoHash
            val isSame = if (hash == null) acquisition.isSameRelease() else ACQUISITION.INFO_HASH.eq(hash)
            val isKnown = isSame != null && tx.fetchCountAsync(ACQUISITION, isSame, ACQUISITION.STATE.`in`(OPEN_STATES)) > 0
            if (isKnown) return@transactionCoroutine false
            // A person can have cancelled or resumed it since somebody looked.
            val previous = acquisition.previousId
            val isNeeded = previous == null || tx.fetchCountAsync(ACQUISITION, ACQUISITION.ID.eq(previous), isWithoutNext()) > 0
            if (!isNeeded) return@transactionCoroutine false
            tx.endOlderSearches(acquisition, items)
            tx.insertInto(ACQUISITION).set(AcquisitionRecord(acquisition)).awaitFirstOrNull()
            if (source != null) {
                tx
                    .insertInto(ACQUISITION_SOURCE)
                    .set(ACQUISITION_SOURCE.ACQUISITION_ID, acquisition.id)
                    .set(ACQUISITION_SOURCE.SOURCE, source)
                    .awaitFirstOrNull()
            }
            tx.insertItems(acquisition.id, items)
            tx.addEvent(acquisition.toEvent(AcquisitionEventKind.STARTED, acquisition.createdAt, items, acquisition.userId))
            true
        }

    /** Null when it can't be told. Files of Usenet have no hash. */
    private fun AcquisitionRow.isSameRelease(): Condition? {
        val key = releaseKey ?: return null
        return ACQUISITION.RELEASE_KEY
            .eq(key)
            .and(ACQUISITION.PROVIDER_ID.isNotDistinctFrom(providerId))
            .and(ACQUISITION.VERSION_ID.isNotDistinctFrom(versionId))
    }

    private suspend fun DSLContext.endOlderSearches(
        acquisition: AcquisitionRow,
        items: Collection<MetadataId>,
    ) {
        val versionId = acquisition.versionId ?: return
        // Another release of the same search is no new decision.
        val isFromSearchNow = acquisition.chosenBy == ChosenBy.SEARCH_NOW && acquisition.startedBy != AcquisitionStart.NEXT_RELEASE
        if ((acquisition.startedBy !in STARTS_BY_PERSON && !isFromSearchNow) || acquisition.keepsOthers) return
        val chosen = items.toSet()
        // Suggestions and releases that wait. The others that have them too keep them.
        leaveStoredSearches(findItems(chosen.map { WantedKey(versionId, it) }).filter { it.storedSearchId != acquisition.searchId })
        val searches = selectFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.VERSION_ID.eq(versionId)).awaitInto<ReleaseSearchRow>()
        for (search in searches.filter { it.id != acquisition.searchId }) {
            val left = search.itemIds - chosen
            if (left.isEmpty()) {
                deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(search.id)).awaitFirstOrNull()
            } else if (left.size < search.itemIds.size) {
                update(RELEASE_SEARCH).set(RELEASE_SEARCH.ITEM_IDS, left).where(RELEASE_SEARCH.ID.eq(search.id)).awaitFirstOrNull()
            }
        }
        update(ACQUISITION)
            .setNull(ACQUISITION.GAVE_UP_AT)
            .where(
                ACQUISITION.VERSION_ID.eq(versionId),
                ACQUISITION.GAVE_UP_AT.isNotNull,
                ACQUISITION.ID.`in`(
                    select(ACQUISITION_ITEM.ACQUISITION_ID).from(ACQUISITION_ITEM).where(ACQUISITION_ITEM.METADATA_ID.`in`(items)),
                ),
            ).awaitFirstOrNull()
    }

    suspend fun find(id: AcquisitionId): AcquisitionRow? = db.selectFrom(ACQUISITION).where(ACQUISITION.ID.eq(id)).awaitFirstOrNullInto()

    /** What to send to the client, encrypted. Null once the client has it. */
    suspend fun findSource(id: AcquisitionId): String? =
        db
            .select(ACQUISITION_SOURCE.SOURCE)
            .from(ACQUISITION_SOURCE)
            .where(ACQUISITION_SOURCE.ACQUISITION_ID.eq(id))
            .awaitFirstOrNull()
            ?.value1()

    /** Null when the user can't see it. */
    suspend fun findEntry(
        id: AcquisitionId,
        access: ContentAccess,
    ): AcquisitionEntry? = findEntries(ACQUISITION.ID.eq(id).and(access.allowsAcquisition())).firstOrNull()

    /**
     * The newest first.
     *
     * @param states null for all that aren't finished.
     */
    suspend fun findEntries(
        access: ContentAccess,
        states: Set<AcquisitionState>? = null,
    ): List<AcquisitionEntry> = findEntries(ACQUISITION.STATE.`in`(states ?: OPEN_STATES).and(access.allowsAcquisition()))

    /**
     * Those that aren't finished, and the failed ones that somebody should know of: whose files are still in the client, or whose
     * title waits for another release or gets none. The newest first.
     */
    suspend fun findRelevant(access: ContentAccess): List<AcquisitionEntry> = findEntries(isRelevant().and(access.allowsAcquisition()))

    /** The same for any of these movies or episodes, or for a whole show of them. */
    suspend fun findRelevantByTitles(
        titleIds: Collection<MetadataId>,
        access: ContentAccess,
    ): List<AcquisitionEntry> = findEntries(isRelevant().and(isAbout(titleIds)).and(access.allowsAcquisition()))

    private fun isRelevant(): Condition {
        val isKept = ACQUISITION.KEPT_REASON.isNotNull.and(ACQUISITION.CLIENT_REMOVAL.isNull)
        val isFailed = ACQUISITION.STATE.eq(AcquisitionState.FAILED)
        return ACQUISITION.STATE.`in`(OPEN_STATES).or(isFailed.and(isKept.or(ACQUISITION.GAVE_UP_AT.isNotNull).or(isWithoutNext())))
    }

    /** Those of [ids] that another release is looked for. */
    suspend fun findWithoutNext(ids: Collection<AcquisitionId>): Set<AcquisitionId> =
        db
            .select(ACQUISITION.ID)
            .from(ACQUISITION)
            .where(ACQUISITION.ID.`in`(ids), isWithoutNext())
            .awaitInto<AcquisitionId>()
            .toSet()

    /** Those of [ids] that another release was downloaded instead of. */
    suspend fun findWithNext(ids: Collection<AcquisitionId>): Set<AcquisitionId> =
        db
            .select(ACQUISITION.PREVIOUS_ID)
            .from(ACQUISITION)
            .where(ACQUISITION.PREVIOUS_ID.`in`(ids))
            .awaitInto<AcquisitionId>()
            .toSet()

    private suspend fun findEntries(condition: Condition): List<AcquisitionEntry> {
        val acquisitions = db.selectFrom(ACQUISITION).where(condition).awaitInto<AcquisitionRow>()
        val items = db
            .selectFrom(ACQUISITION_ITEM)
            .where(ACQUISITION_ITEM.ACQUISITION_ID.`in`(select(ACQUISITION.ID).from(ACQUISITION).where(condition)))
            .awaitInto<AcquisitionItemRow>()
            .groupBy { it.acquisitionId }
        return acquisitions
            .sortedByDescending { it.createdAt }
            .map { AcquisitionEntry(it, items[it.id].orEmpty()) }
    }

    /** Everything that still has to be looked after, also what has to be removed from a client. The oldest first. */
    suspend fun findTracked(): List<AcquisitionRow> =
        db
            .selectFrom(ACQUISITION)
            .where(ACQUISITION.STATE.`in`(OPEN_STATES).or(ACQUISITION.CLIENT_REMOVAL.isNotNull))
            .awaitInto<AcquisitionRow>()
            .sortedBy { it.createdAt }

    /** All that aren't finished, without what is only left to be removed from a client. */
    suspend fun findOpen(): List<AcquisitionRow> = db.selectFrom(ACQUISITION).where(ACQUISITION.STATE.`in`(OPEN_STATES)).awaitInto()

    /** Everything that was ever downloaded for the version. The newest first. */
    suspend fun findByVersion(versionId: WantedVersionId): List<AcquisitionEntry> = findEntries(ACQUISITION.VERSION_ID.eq(versionId))

    /** The newest with this torrent, also a finished one. */
    suspend fun findByInfoHash(infoHash: String): AcquisitionRow? =
        db
            .selectFrom(ACQUISITION)
            .where(ACQUISITION.INFO_HASH.eq(infoHash))
            .awaitInto<AcquisitionRow>()
            .maxByOrNull { it.createdAt }

    /** Whether another release was downloaded in its place. */
    suspend fun hasNext(id: AcquisitionId): Boolean = db.fetchCountAsync(ACQUISITION, ACQUISITION.PREVIOUS_ID.eq(id)) > 0

    /** What the server does with downloads of a client, by their id in it. */
    suspend fun findByClient(clientId: DownloadClientId): Map<String, AcquisitionRow> =
        db
            .selectFrom(ACQUISITION)
            .where(ACQUISITION.CLIENT_ID.eq(clientId), ACQUISITION.CLIENT_KEY.isNotNull)
            .awaitInto<AcquisitionRow>()
            .sortedBy { it.createdAt }
            .associateBy { it.clientKey!! }

    /** Unfinished downloads for any of these movies or episodes, or for a whole show of them. */
    suspend fun findOpenByTitles(
        titleIds: Collection<MetadataId>,
        access: ContentAccess = ContentAccess.All,
    ): List<AcquisitionEntry> =
        findEntries(
            ACQUISITION.STATE
                .`in`(OPEN_STATES)
                .and(isAbout(titleIds))
                .and(access.allowsAcquisition()),
        )

    private fun isAbout(titleIds: Collection<MetadataId>): Condition {
        val items = select(ACQUISITION_ITEM.ACQUISITION_ID).from(ACQUISITION_ITEM).where(ACQUISITION_ITEM.METADATA_ID.`in`(titleIds))
        return ACQUISITION.METADATA_ID.`in`(titleIds).or(ACQUISITION.ID.`in`(items))
    }

    /**
     * Changes the state only when it's still one of [from].
     *
     * @return the download as it is now, null when something else has changed its state or it's gone.
     */
    suspend fun move(
        id: AcquisitionId,
        from: Set<AcquisitionState>,
        transition: AcquisitionTransition,
    ): AcquisitionRow? =
        change(id, from) { tx, present ->
            val changed = transition.change(present).copy(
                id = id,
                state = transition.to,
                reason = transition.reason,
                reasonDetail = transition.reasonDetail,
                waitingReason = null,
                waitingAt = null,
                idleSeconds = 0,
                finishedAt = transition.at.takeIf { transition.to.isFinal },
            )
            val row = if (transition.removal == null || changed.isBorrowed) changed else changed.copy(clientRemoval = transition.removal)
            if (transition.items != null) {
                tx.deleteFrom(ACQUISITION_ITEM).where(ACQUISITION_ITEM.ACQUISITION_ID.eq(id)).awaitFirstOrNull()
                tx.insertItems(id, transition.items)
                tx.endOlderSearches(row, transition.items)
            }
            // Whoever removes it doesn't want another one either, unless that is there already.
            val endedSearch = row.searchId.takeIf { transition.event == AcquisitionEventKind.REMOVED }
            if (endedSearch != null && tx.fetchCountAsync(ACQUISITION, ACQUISITION.PREVIOUS_ID.eq(id)) == 0) {
                tx.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(endedSearch)).awaitFirstOrNull()
            }
            if (transition.to !in UNSENT_STATES) {
                tx.deleteFrom(ACQUISITION_SOURCE).where(ACQUISITION_SOURCE.ACQUISITION_ID.eq(id)).awaitFirstOrNull()
            }
            transition.event?.let { kind ->
                val event = row.toEvent(kind, transition.at, tx.findItemIds(id, kind), transition.userId)
                tx.addEvent(
                    event.copy(reason = transition.reason, reasonDetail = transition.reasonDetail, quality = transition.quality),
                )
            }
            // Without a title, it would be blocked for all of them.
            transition.blocking
                ?.takeIf { it.isForAllTitles || row.metadataId != null }
                ?.let { tx.addBlocked(row.toBlocked(transition, it)) }
            row
        }

    /**
     * Changes anything but the state.
     *
     * @return null when the state isn't one of [from] anymore.
     */
    suspend fun update(
        id: AcquisitionId,
        from: Set<AcquisitionState> = AcquisitionState.entries.toSet(),
        change: (AcquisitionRow) -> AcquisitionRow,
    ): AcquisitionRow? = change(id, from) { _, present -> change(present).copy(id = id, state = present.state) }

    private suspend fun change(
        id: AcquisitionId,
        from: Set<AcquisitionState>,
        change: suspend (DSLContext, AcquisitionRow) -> AcquisitionRow,
    ): AcquisitionRow? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx
                .selectFrom(ACQUISITION)
                .where(ACQUISITION.ID.eq(id), ACQUISITION.STATE.`in`(from))
                .awaitFirstOrNullInto<AcquisitionRow>() ?: return@transactionCoroutine null
            val changed = change(tx, present)
            if (changed != present) {
                tx
                    .update(ACQUISITION)
                    .set(AcquisitionRecord(changed))
                    .where(ACQUISITION.ID.eq(id))
                    .awaitFirstOrNull()
            }
            changed
        }

    /** @param reason null when it goes on. Waiting for the same again keeps the time since when. */
    suspend fun setWaiting(
        id: AcquisitionId,
        reason: AcquisitionWaitingReason?,
        at: Instant,
    ) {
        update(id, OPEN_STATES) {
            if (it.waitingReason == reason) it else it.copy(waitingReason = reason, waitingAt = at.takeIf { reason != null })
        }
    }

    /** What all clients said, in one go as it's asked every few seconds. */
    suspend fun saveProgress(progress: List<AcquisitionProgress>) {
        if (progress.isEmpty()) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            progress.forEach {
                tx
                    .update(ACQUISITION)
                    .set(ACQUISITION.CLIENT_STATE, it.clientState)
                    .set(ACQUISITION.SIZE_BYTES, it.sizeBytes)
                    .set(ACQUISITION.LEFT_BYTES, it.leftBytes)
                    .set(ACQUISITION.PROGRESS_AT, it.progressAt)
                    .set(ACQUISITION.IDLE_SECONDS, it.idleSeconds)
                    .where(ACQUISITION.ID.eq(it.id), ACQUISITION.STATE.`in`(OPEN_STATES))
                    .awaitFirstOrNull()
            }
        }
    }

    suspend fun findItems(id: AcquisitionId): List<AcquisitionItemRow> =
        db.selectFrom(ACQUISITION_ITEM).where(ACQUISITION_ITEM.ACQUISITION_ID.eq(id)).awaitInto()

    /** Those that are already known keep their state. */
    suspend fun addItems(
        id: AcquisitionId,
        items: Collection<MetadataId>,
    ) = db.transactionCoroutine { it.dsl().insertItems(id, items) }

    suspend fun setItemState(
        id: AcquisitionId,
        items: Collection<MetadataId>,
        state: AcquisitionItemState,
    ) {
        db
            .update(ACQUISITION_ITEM)
            .set(ACQUISITION_ITEM.STATE, state)
            .where(ACQUISITION_ITEM.ACQUISITION_ID.eq(id), ACQUISITION_ITEM.METADATA_ID.`in`(items))
            .awaitFirstOrNull()
    }

    suspend fun findFiles(id: AcquisitionId): List<AcquisitionFileRow> =
        db
            .selectFrom(ACQUISITION_FILE)
            .where(ACQUISITION_FILE.ACQUISITION_ID.eq(id))
            .awaitInto<AcquisitionFileRow>()
            .sortedBy { it.fileIndex }

    /** Downloads that nobody goes on with, but with files at a step in between. */
    suspend fun findEndedWithStartedFiles(): List<AcquisitionId> =
        db
            .select(ACQUISITION.ID)
            .from(ACQUISITION)
            .where(
                ACQUISITION.STATE.`in`(FINAL_STATES),
                ACQUISITION.ID.`in`(
                    select(ACQUISITION_FILE.ACQUISITION_ID).from(ACQUISITION_FILE).where(ACQUISITION_FILE.STEP.notIn(ENDED_STEPS)),
                ),
            ).awaitInto()

    /**
     * Replaces the plan of all files that aren't being imported yet.
     *
     * @return all files as they are now.
     */
    suspend fun saveFiles(
        id: AcquisitionId,
        files: List<AcquisitionFileRow>,
    ): List<AcquisitionFileRow> {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .deleteFrom(ACQUISITION_FILE)
                .where(ACQUISITION_FILE.ACQUISITION_ID.eq(id), ACQUISITION_FILE.STEP.`in`(UNSTARTED_STEPS))
                .awaitFirstOrNull()
            files.forEach {
                tx
                    .insertInto(ACQUISITION_FILE)
                    .set(AcquisitionFileRecord(it.copy(acquisitionId = id)))
                    .onConflictDoNothing()
                    .awaitFirstOrNull()
            }
        }
        return findFiles(id)
    }

    /**
     * Changes a file only when it's still at the step [from]. Each step is stored before its work starts.
     *
     * @return the file as it is now, null when it was at another step.
     */
    suspend fun changeFile(
        id: AcquisitionId,
        fileIndex: Int,
        from: ImportStep,
        change: (AcquisitionFileRow) -> AcquisitionFileRow,
    ): AcquisitionFileRow? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isFile = ACQUISITION_FILE.ACQUISITION_ID.eq(id).and(ACQUISITION_FILE.FILE_INDEX.eq(fileIndex))
            val present = tx
                .selectFrom(ACQUISITION_FILE)
                .where(isFile, ACQUISITION_FILE.STEP.eq(from))
                .awaitFirstOrNullInto<AcquisitionFileRow>() ?: return@transactionCoroutine null
            val changed = change(present).copy(acquisitionId = id, fileIndex = fileIndex)
            tx
                .update(ACQUISITION_FILE)
                .set(AcquisitionFileRecord(changed))
                .where(isFile)
                .awaitFirstOrNull()
            changed
        }

    /** The newest import that puts, or has put, a file with known titles at this path. */
    suspend fun findFileByTarget(path: String): AcquisitionFileRow? =
        db
            .select(ACQUISITION_FILE)
            .from(ACQUISITION_FILE)
            .join(ACQUISITION)
            .on(ACQUISITION.ID.eq(ACQUISITION_FILE.ACQUISITION_ID))
            .where(
                ACQUISITION_FILE.TARGET_PATH.eq(path),
                ACQUISITION_FILE.STEP.notIn(UNSTARTED_STEPS),
                ACQUISITION_FILE.METADATA_IDS.ne(emptyList()),
            ).orderBy(ACQUISITION.CREATED_AT.desc())
            .limit(1)
            .awaitInto<AcquisitionFileRow>()
            .firstOrNull()

    /** Those that are already known stay as they are. */
    suspend fun addReplaced(files: List<AcquisitionReplacedFileRow>) {
        db.transactionCoroutine { configuration ->
            files.forEach {
                configuration
                    .dsl()
                    .insertInto(ACQUISITION_REPLACED_FILE)
                    .set(AcquisitionReplacedFileRecord(it))
                    .onConflictDoNothing()
                    .awaitFirstOrNull()
            }
        }
    }

    /** Once a file is planned again. What an earlier plan wanted to replace can have changed since. */
    suspend fun forgetReplaced(
        id: AcquisitionId,
        fileIndex: Int,
    ) {
        db
            .deleteFrom(ACQUISITION_REPLACED_FILE)
            .where(
                ACQUISITION_REPLACED_FILE.ACQUISITION_ID.eq(id),
                ACQUISITION_REPLACED_FILE.FILE_INDEX.eq(fileIndex),
                ACQUISITION_REPLACED_FILE.IS_DONE.eq(false),
            ).awaitFirstOrNull()
    }

    suspend fun findReplaced(id: AcquisitionId): List<AcquisitionReplacedFileRow> =
        db.selectFrom(ACQUISITION_REPLACED_FILE).where(ACQUISITION_REPLACED_FILE.ACQUISITION_ID.eq(id)).awaitInto()

    /** The files of other downloads that have taken the place of a file. */
    suspend fun findReplacements(
        mediaLinkId: MediaLinkId,
        except: AcquisitionId,
    ): List<AcquisitionFileRow> =
        db
            .select(ACQUISITION_FILE)
            .from(ACQUISITION_FILE)
            .join(ACQUISITION_REPLACED_FILE)
            .on(
                ACQUISITION_REPLACED_FILE.ACQUISITION_ID.eq(ACQUISITION_FILE.ACQUISITION_ID),
                ACQUISITION_REPLACED_FILE.FILE_INDEX.eq(ACQUISITION_FILE.FILE_INDEX),
            ).where(
                ACQUISITION_REPLACED_FILE.MEDIA_LINK_ID.eq(mediaLinkId),
                ACQUISITION_REPLACED_FILE.IS_DONE.eq(true),
                ACQUISITION_FILE.ACQUISITION_ID.ne(except),
            ).awaitInto()

    /** @param recycledId null when it was already gone. */
    suspend fun finishReplaced(
        id: AcquisitionId,
        mediaLinkId: MediaLinkId,
        recycledId: RecycledFileId?,
    ) {
        db
            .update(ACQUISITION_REPLACED_FILE)
            .set(ACQUISITION_REPLACED_FILE.RECYCLED_ID, recycledId)
            .set(ACQUISITION_REPLACED_FILE.IS_DONE, true)
            .where(ACQUISITION_REPLACED_FILE.ACQUISITION_ID.eq(id), ACQUISITION_REPLACED_FILE.MEDIA_LINK_ID.eq(mediaLinkId))
            .awaitFirstOrNull()
    }

    /** Files that were moved into the recycle bin and aren't there anymore. They were deleted or restored since. */
    suspend fun findReplacedOutsideBin(): List<AcquisitionReplacedFileRow> =
        db
            .selectFrom(ACQUISITION_REPLACED_FILE)
            .where(
                ACQUISITION_REPLACED_FILE.IS_DONE.eq(true),
                ACQUISITION_REPLACED_FILE.RECYCLED_ID.isNotNull,
                notExists(selectOne().from(RECYCLED_FILE).where(RECYCLED_FILE.ID.eq(ACQUISITION_REPLACED_FILE.RECYCLED_ID))),
                exists(selectOne().from(MEDIA_LINK).where(MEDIA_LINK.ID.eq(ACQUISITION_REPLACED_FILE.MEDIA_LINK_ID))),
            ).awaitInto()

    suspend fun addEvent(event: AcquisitionEventRow) = db.addEvent(event)

    /**
     * The newest first.
     *
     * @param titleId of a movie, show, season or episode, null for all.
     * @param acquisitionId of one download, null for all.
     * @param before the cursor of the page before.
     */
    suspend fun findEvents(
        access: ContentAccess,
        limit: Int,
        titleId: MetadataId? = null,
        acquisitionId: AcquisitionId? = null,
        before: Int? = null,
    ): AcquisitionEventPage {
        val isAbout = titleId?.let { id ->
            val ofSeason = select(METADATA.ID).from(METADATA).where(METADATA.PARENT_ID.eq(id))
            val downloads = select(ACQUISITION_ITEM.ACQUISITION_ID)
                .from(ACQUISITION_ITEM)
                .where(ACQUISITION_ITEM.METADATA_ID.eq(id).or(ACQUISITION_ITEM.METADATA_ID.`in`(ofSeason)))
            ACQUISITION_EVENT.ROOT_METADATA_ID
                .eq(id)
                .or(ACQUISITION_EVENT.METADATA_ID.eq(id))
                .or(ACQUISITION_EVENT.METADATA_ID.`in`(ofSeason))
                .or(ACQUISITION_EVENT.METADATA_ID.isNull.and(ACQUISITION_EVENT.ACQUISITION_ID.`in`(downloads)))
        }
        val events = db
            .selectFrom(ACQUISITION_EVENT)
            .where(
                access.allowsDownload(ACQUISITION_EVENT.LIBRARY_ID, ACQUISITION_EVENT.ROOT_METADATA_ID),
                isAbout ?: noCondition(),
                acquisitionId?.let(ACQUISITION_EVENT.ACQUISITION_ID::eq) ?: noCondition(),
                before?.let(ACQUISITION_EVENT.ID::lt) ?: noCondition(),
            ).orderBy(ACQUISITION_EVENT.ID.desc())
            .limit(limit + 1)
            .awaitInto<AcquisitionEventRow>()
        val page = events.take(limit)
        return AcquisitionEventPage(page, page.lastOrNull()?.id?.takeIf { events.size > limit })
    }

    private fun ContentAccess.allowsAcquisition(): Condition = allowsDownload(ACQUISITION.LIBRARY_ID, ACQUISITION.METADATA_ID)

    private suspend fun DSLContext.insertItems(
        id: AcquisitionId,
        items: Collection<MetadataId>,
    ) {
        items.forEach {
            insertInto(ACQUISITION_ITEM)
                .set(AcquisitionItemRecord(AcquisitionItemRow(id, it, AcquisitionItemState.WANTED)))
                .onConflictDoNothing()
                .awaitFirstOrNull()
        }
    }

    /** Those that the event is about: what was imported, or else what the download has. */
    private suspend fun DSLContext.findItemIds(
        id: AcquisitionId,
        kind: AcquisitionEventKind,
    ): List<MetadataId> {
        val items = selectFrom(ACQUISITION_ITEM).where(ACQUISITION_ITEM.ACQUISITION_ID.eq(id)).awaitInto<AcquisitionItemRow>()
        val present = items.filter {
            if (kind == AcquisitionEventKind.IMPORTED) {
                it.state == AcquisitionItemState.IMPORTED
            } else {
                it.state != AcquisitionItemState.NOT_INCLUDED
            }
        }
        return present.ifEmpty { items }.map { it.metadataId }
    }

    private suspend fun DSLContext.addEvent(event: AcquisitionEventRow) {
        val record = AcquisitionEventRecord(event)
        record.reset(ACQUISITION_EVENT.ID)
        insertInto(ACQUISITION_EVENT).set(record).awaitFirstOrNull()
    }
}

/** An event about the whole download. @param items what it's for, or the part of it that the event is about. */
fun AcquisitionRow.toEvent(
    kind: AcquisitionEventKind,
    at: Instant,
    items: Collection<MetadataId>,
    userId: UserId? = null,
): AcquisitionEventRow =
    AcquisitionEventRow(
        happenedAt = at,
        kind = kind,
        acquisitionId = id,
        protocol = protocol,
        libraryId = libraryId,
        metadataId = items.singleOrNull(),
        rootMetadataId = metadataId,
        title = title,
        itemCount = items.size,
        releaseTitle = releaseTitle,
        infoHash = infoHash,
        providerName = providerName,
        points = points,
        startedBy = startedBy.takeIf { kind == AcquisitionEventKind.STARTED },
        userId = userId,
    )

private fun AcquisitionRow.toBlocked(
    transition: AcquisitionTransition,
    blocking: ReleaseBlocking,
): BlockedReleaseRow =
    BlockedReleaseRow(
        metadataId = metadataId.takeUnless { blocking.isForAllTitles },
        libraryId = libraryId.takeUnless { blocking.isForAllTitles },
        protocol = protocol,
        infoHash = infoHash,
        releaseTitle = releaseTitle,
        providerId = providerId,
        releaseKey = releaseKey,
        sizeBytes = sizeBytes,
        publishedAt = publishedAt,
        reason = transition.reason ?: AcquisitionReason.BY_USER,
        reasonDetail = transition.reasonDetail,
        blockedAt = transition.at,
        expiresAt = blocking.expiresAt,
        userId = transition.userId,
    )
