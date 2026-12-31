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

import anystream.db.tables.records.MediaRequestRecord
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_FILE
import anystream.db.tables.references.ACQUISITION_ITEM
import anystream.db.tables.references.ACQUISITION_REPLACED_FILE
import anystream.db.tables.references.DELETED_PROFILE_REQUEST
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.MEDIA_REQUEST
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.USER
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.GrantedItemChange
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RefusedEpisodes
import anystream.models.ReleaseSearchRow
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Those that somebody still waits for. A user has only one of them for the same. */
private val WAITING_STATES = setOf(RequestState.OPEN, RequestState.STARTING, RequestState.APPROVED)

/** Which states can follow. Everything else is a mistake, like asking again about something that was approved. */
private val NEXT_STATES = mapOf(
    RequestState.OPEN to setOf(RequestState.STARTING, RequestState.APPROVED, RequestState.AVAILABLE),
    RequestState.STARTING to setOf(RequestState.OPEN, RequestState.APPROVED, RequestState.AVAILABLE, RequestState.ENDED),
    RequestState.APPROVED to setOf(RequestState.AVAILABLE, RequestState.ENDED),
)

/** Something is sent to a client, loads or waits for a person. */
private val LOADING_STATES = setOf(
    AcquisitionState.SENDING,
    AcquisitionState.CHECKING,
    AcquisitionState.DOWNLOADING,
    AcquisitionState.IMPORTING,
    AcquisitionState.NEEDS_ATTENTION,
)

private val ISSUES_FOR_PERSONS = RequestIssue.entries.filter { it.needsPerson }

sealed interface CreateRequestResult {
    class Created(
        val request: MediaRequestRow,
    ) : CreateRequestResult

    /** The user has asked for it before. */
    class Present(
        val request: MediaRequestRow,
    ) : CreateRequestResult

    data object TooMany : CreateRequestResult
}

/** What a grant means for the movie or episodes of a request. */
class GrantedItems(
    /** As it is now. It's [RequestState.OPEN] when somebody has to be asked about the [gone] ones first. */
    val request: MediaRequestRow,
    /** Those that the server may download now. */
    val granted: Set<MetadataId>,
    /** Those that were deleted and stay away. */
    val gone: Set<MetadataId>,
)

/** What came of [MediaRequestDao.end]. */
class EndedRequests(
    val ended: List<MediaRequestRow>,
    /** Those that stay as they are. */
    val failures: Map<Int, RequestProblem>,
    /** Those that belong to another title by now, so that they have to be ended together with that one. */
    val left: Set<Int>,
)

/** What users would like to have. */
@SingleIn(ServerScope::class)
@Inject
class MediaRequestDao(
    private val db: DSLContext,
) {
    /**
     * Adds a request without an id, unless the user has asked for the same before. All episodes of a show include each of its
     * seasons.
     *
     * @param dailyLimit how many a user can add in 24 hours, together with the profiles of their household. Null for any number.
     */
    suspend fun create(
        request: MediaRequestRow,
        dailyLimit: Int?,
    ): CreateRequestResult =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isOfUser = MEDIA_REQUEST.USER_ID.eq(request.userId)
            val isAll = MEDIA_REQUEST.SEASON.isNull
            val isSame = request.season?.let { isAll.or(MEDIA_REQUEST.SEASON.eq(it)) } ?: isAll
            val goesOn = MEDIA_REQUEST.STATE
                .`in`(WAITING_STATES)
                .or(MEDIA_REQUEST.STATE.eq(RequestState.AVAILABLE).and(MEDIA_REQUEST.GRANTED_AT.isNotNull))
            tx
                .selectFrom(MEDIA_REQUEST)
                .where(isOfUser, MEDIA_REQUEST.REMOTE_ID.eq(request.remoteId), isSame, goesOn)
                .orderBy(MEDIA_REQUEST.SEASON.isNull, MEDIA_REQUEST.ID.desc())
                .limit(1)
                .awaitFirstOrNullInto<MediaRequestRow>()
                ?.let { return@transactionCoroutine CreateRequestResult.Present(it) }
            if (dailyLimit != null && tx.countOfHousehold(request.userId, since = request.createdAt - 1.days) >= dailyLimit) {
                return@transactionCoroutine CreateRequestResult.TooMany
            }
            tx.insertInto(MEDIA_REQUEST).set(MediaRequestRecord(request.copy(id = null))).awaitFirstOrNull()
            CreateRequestResult.Created(
                tx
                    .selectFrom(MEDIA_REQUEST)
                    .where(isOfUser)
                    .orderBy(MEDIA_REQUEST.ID.desc())
                    .limit(1)
                    .awaitInto<MediaRequestRow>()
                    .single(),
            )
        }

    /** Of the user, and of everybody who shares their account. Somebody who manages downloads needs no limit for their own ones. */
    private suspend fun DSLContext.countOfHousehold(
        userId: UserId,
        since: Instant,
    ): Int {
        val ownerId = select(USER.HOUSEHOLD_ID).from(USER).where(USER.ID.eq(userId)).awaitFirstOrNullInto<UserId>() ?: userId
        val isApprovedByThemselves = MEDIA_REQUEST.DECIDED_BY
            .eq(MEDIA_REQUEST.USER_ID)
            .and(MEDIA_REQUEST.STATE.ne(RequestState.WITHDRAWN))
        val isCounted = MEDIA_REQUEST.USER_ID
            .eq(userId)
            .or(MEDIA_REQUEST.DECIDED_BY.isNull)
            .or(isApprovedByThemselves.not())
        return fetchCountAsync(
            MEDIA_REQUEST,
            MEDIA_REQUEST.USER_ID.`in`(selectHousehold(ownerId)),
            MEDIA_REQUEST.CREATED_AT.gt(since),
            isCounted,
        ) + fetchCountAsync(
            DELETED_PROFILE_REQUEST,
            DELETED_PROFILE_REQUEST.USER_ID.eq(ownerId),
            DELETED_PROFILE_REQUEST.CREATED_AT.gt(since),
        )
    }

    suspend fun find(id: Int): MediaRequestRow? = findAll(listOf(id)).firstOrNull()

    suspend fun findAll(ids: Collection<Int>): List<MediaRequestRow> = db.findRequests(ids)

    /**
     * What a user has asked for, the newest first. Without those that they have withdrawn, and titles that they can't see anymore
     * because of their age.
     *
     * @param before the id of the last one of the previous page.
     * @param isUnseen whether only those are found that have news for the user.
     */
    suspend fun findOwn(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
        before: Int? = null,
        isUnseen: Boolean = false,
    ): List<MediaRequestRow> =
        db
            .selectFrom(MEDIA_REQUEST)
            .where(
                MEDIA_REQUEST.USER_ID.eq(userId),
                MEDIA_REQUEST.STATE.ne(RequestState.WITHDRAWN),
                access.allowsRequest(),
                before?.let(MEDIA_REQUEST.ID::lt) ?: noCondition(),
                if (isUnseen) hasNews else noCondition(),
            ).orderBy(MEDIA_REQUEST.ID.desc())
            .limit(limit)
            .awaitInto()

    /**
     * Those of all users, in the order of the [filter].
     *
     * @param access of whoever looks at them.
     * @param before the id of the last one of the previous page, only for [RequestFilter.DONE].
     */
    suspend fun findAll(
        filter: RequestFilter,
        access: ContentAccess,
        limit: Int,
        before: Int? = null,
    ): List<MediaRequestRow> =
        db
            .selectFrom(MEDIA_REQUEST)
            .where(isIn(filter), access.allowsRequest(), before?.let(MEDIA_REQUEST.ID::lt) ?: noCondition())
            .orderBy(if (filter == RequestFilter.OPEN) MEDIA_REQUEST.ID.asc() else MEDIA_REQUEST.ID.desc())
            .limit(limit)
            .awaitInto()

    /** How many need a person. Those of several users for the same are one, as they're decided about together. */
    suspend fun countToReview(access: ContentAccess): Int {
        val needsPerson = isIn(RequestFilter.ACTIVE).and(MEDIA_REQUEST.ISSUE.`in`(ISSUES_FOR_PERSONS))
        val rows = db
            .selectDistinct(MEDIA_REQUEST.REMOTE_ID, MEDIA_REQUEST.SEASON, MEDIA_REQUEST.STATE, MEDIA_REQUEST.VERSION_ID)
            .from(MEDIA_REQUEST)
            .where(isIn(RequestFilter.OPEN).or(needsPerson), access.allowsRequest())
        return rows.fetchAsync().await().size
    }

    private fun isIn(filter: RequestFilter): Condition {
        val isOpen = MEDIA_REQUEST.STATE.eq(RequestState.OPEN)
        // What airs later comes by itself, unless something else is in the way.
        val hasIssue = MEDIA_REQUEST.GRANTED_AT.isNotNull
            .and(MEDIA_REQUEST.ISSUE.isNotNull)
            .and(MEDIA_REQUEST.ISSUE.ne(RequestIssue.NOT_RELEASED))
        val isActive = MEDIA_REQUEST.STATE
            .`in`(RequestState.STARTING, RequestState.APPROVED)
            .or(MEDIA_REQUEST.STATE.eq(RequestState.AVAILABLE).and(hasIssue))
        return when (filter) {
            RequestFilter.OPEN -> isOpen
            RequestFilter.ACTIVE -> isActive
            RequestFilter.DONE -> isOpen.or(isActive).not()
        }
    }

    /**
     * Those that something can still happen to, the oldest first.
     *
     * @param titleIds of movies and shows, null for all requests.
     */
    suspend fun findActive(titleIds: Collection<MetadataId>? = null): List<MediaRequestRow> {
        val goesOn = MEDIA_REQUEST.GRANTED_AT.isNotNull.or(MEDIA_REQUEST.READY_AT.isNull)
        val isActive = MEDIA_REQUEST.STATE
            .`in`(WAITING_STATES)
            .or(MEDIA_REQUEST.STATE.eq(RequestState.AVAILABLE).and(goesOn))
        // Requests only get the id of their title once they are granted.
        val conditions = titleIds?.distinct()?.chunked(WANTED_QUERY_IDS)?.map { ids ->
            val remoteIds = select(METADATA.REMOTE_ID).from(METADATA).where(METADATA.ID.`in`(ids), METADATA.REMOTE_ID.isNotNull)
            MEDIA_REQUEST.METADATA_ID.`in`(ids).or(MEDIA_REQUEST.METADATA_ID.isNull.and(MEDIA_REQUEST.REMOTE_ID.`in`(remoteIds)))
        } ?: listOf(noCondition())
        return conditions
            .flatMap { isOfTitle -> db.selectFrom(MEDIA_REQUEST).where(isActive, isOfTitle).awaitInto<MediaRequestRow>() }
            .sortedBy { it.id }
    }

    /**
     * All requests for a movie or show, the newest first.
     *
     * @param metadataId null when the server doesn't have it.
     */
    suspend fun findByTitle(
        remoteId: String,
        metadataId: MetadataId? = null,
    ): List<MediaRequestRow> {
        val hasTitle = metadataId?.let(MEDIA_REQUEST.METADATA_ID::eq)
        return db
            .selectFrom(MEDIA_REQUEST)
            .where(MEDIA_REQUEST.REMOTE_ID.eq(remoteId).let { if (hasTitle == null) it else it.or(hasTitle) })
            .orderBy(MEDIA_REQUEST.ID.desc())
            .awaitInto()
    }

    /**
     * The requests that let the server download something for these versions, for [RequestGrants]. Versions without any are missing. A
     * second version has those of the first one, as if they were its own.
     */
    suspend fun findGrants(versionIds: Collection<WantedVersionId>): Map<WantedVersionId, List<MediaRequestRow>> =
        db
            .findAllGrants(versionIds)
            .mapValues { (_, requests) ->
                requests.filter { it.appliedAt != null }
            }.filterValues { it.isNotEmpty() }

    /**
     * The only way to change a state, except for [end]. Everything else stays that the [change] doesn't make different, and it can't
     * change what was asked for, the version and its items. What the user is told comes from the change. A grant that is gone afterwards
     * is ended together with that, and one of a movie ends when it's here.
     *
     * @param from those in another state by now stay as they are.
     * @return those that were in one of these states, as they are now.
     */
    suspend fun move(
        ids: Collection<Int>,
        from: Set<RequestState>,
        now: Instant,
        change: (MediaRequestRow) -> MediaRequestRow,
    ): List<MediaRequestRow> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .findRequests(ids)
                .filter { it.state in from && !it.state.isFinal }
                .map { present ->
                    val changed = present.changedBy(change)
                    check(changed.state == present.state || changed.state in NEXT_STATES[present.state].orEmpty()) {
                        "A request can't become ${changed.state} after ${present.state}"
                    }
                    check(changed.state != RequestState.OPEN || changed.grantedAt == null) { "A request with a grant can't be open" }
                    tx.saveRequest(present, changed, now)
                }
        }

    private fun MediaRequestRow.changedBy(change: (MediaRequestRow) -> MediaRequestRow): MediaRequestRow {
        val changed = change(this)
        val isOver = changed.state.isFinal || (changed.state == RequestState.AVAILABLE && mediaKind == MediaKind.MOVIE)
        return copy(
            state = changed.state,
            title = changed.title,
            year = changed.year,
            posterUrl = changed.posterUrl,
            minAge = changed.minAge,
            grantedAt = changed.grantedAt.takeUnless { isOver },
            chosenAt = changed.chosenAt,
            issue = changed.issue,
            libraryId = changed.libraryId,
            profileId = changed.profileId,
            // Someone has removed the version, and it can be prepared again.
            preparedAt = if (versionId == null) changed.preparedAt else preparedAt,
            decidedBy = changed.decidedBy,
            decidedAt = changed.decidedAt,
            answer = changed.answer,
            // That something was here doesn't change anymore.
            readyAt = readyAt ?: changed.readyAt,
        )
    }

    /**
     * Stores the version that these requests are downloaded for. What another version got because of them ends.
     *
     * @return those that aren't decided for good, empty when somebody has removed the version.
     */
    suspend fun prepare(
        ids: Collection<Int>,
        versionId: WantedVersionId,
        now: Instant,
    ): List<MediaRequestRow> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val version = tx.findVersion(versionId) ?: return@transactionCoroutine emptyList()
            tx.findRequests(ids).filter { !it.state.isFinal }.map { present ->
                val hasOther = present.versionId != null && present.versionId != versionId
                if (hasOther) {
                    tx.endGrants(listOf(present.id!!))
                    tx.leaveSearches(setOf(present.id!!), now)
                }
                tx
                    .update(MEDIA_REQUEST)
                    .set(MEDIA_REQUEST.METADATA_ID, version.metadataId)
                    .set(MEDIA_REQUEST.VERSION_ID, versionId)
                    .set(MEDIA_REQUEST.PREPARED_AT, now)
                    .set(MEDIA_REQUEST.GRANTED_AT, present.grantedAt)
                    .where(MEDIA_REQUEST.ID.eq(present.id))
                    .awaitFirstOrNull()
                tx.findRequests(listOf(present.id!!)).single()
            }
        }

    /** Which of these titles the user has ever requested. */
    suspend fun findTitlesOf(
        userId: UserId,
        ids: Collection<MetadataId>,
    ): Set<MetadataId> =
        db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.ID.`in`(ids))
            .andExists(
                selectOne()
                    .from(MEDIA_REQUEST)
                    .where(
                        MEDIA_REQUEST.USER_ID.eq(userId),
                        MEDIA_REQUEST.METADATA_ID.eq(METADATA.ID).or(MEDIA_REQUEST.REMOTE_ID.eq(METADATA.REMOTE_ID)),
                    ),
            ).awaitInto<MetadataId>()
            .toSet()

    /** Where a person wants to have it, so that it's still known after a restart. */
    suspend fun choosePlace(
        ids: Collection<Int>,
        libraryId: LibraryId,
        profileId: QualityProfileId?,
    ) {
        db
            .update(MEDIA_REQUEST)
            .set(MEDIA_REQUEST.LIBRARY_ID, libraryId)
            .set(MEDIA_REQUEST.PROFILE_ID, profileId)
            .where(MEDIA_REQUEST.ID.`in`(ids))
            .awaitFirstOrNull()
    }

    /**
     * Lets the server download what the request asks for and has no file. Failed and cancelled attempts don't count anymore, and what
     * was only suggested until now is downloaded. All of that ends with the grant. Doing it again for the same grant changes nothing.
     *
     * When a person has given the grant, movies and episodes that were deleted come back as well. When the server has, nothing of the
     * request starts before somebody was asked about them, see [askAboutDeleted]. One that has a download already goes on without them.
     * Only a person can bring back what was cancelled. After [suspend], what was deleted, cancelled or is only suggested by then stays as it is, and the rest is searched soon.
     *
     * @param deleted which movies and episodes of the title were deleted. Those that the database knows about are always found.
     * @return null when the request doesn't have the grant of [grantedAt] anymore, or no version.
     */
    suspend fun grant(
        id: Int,
        grantedAt: Instant,
        deleted: Set<MetadataId>,
        now: Instant,
    ): GrantedItems? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val request = tx.findRequests(listOf(id)).singleOrNull() ?: return@transactionCoroutine null
            val version = request.versionId?.let { tx.findVersion(it) }
            if (version == null || request.grantedAt != grantedAt) return@transactionCoroutine null
            val scope = tx.loadScope(version, deleted)
            // As if a person had given it, to know what it is about.
            val grants = RequestGrants(listOf(request.copy(appliedAt = grantedAt, suspendedAt = null)), scope.choices, scope.order)
            val missing = scope.items.filter { item ->
                val couldLoad = item.fileState == WantedFileState.NONE || item.fileState == WantedFileState.GONE
                couldLoad && grants.find(item.copy(fileState = WantedFileState.NONE), scope.seasons[item.metadataId]) != null
            }
            val (gone, others) = missing.partition {
                it.fileState == WantedFileState.GONE || it.suggestsBecause == SuggestReason.DELETED || it.metadataId in scope.deleted
            }
            val goneIds = gone.map { it.metadataId }.toSet()
            if (request.isGrantedByServer && request.state == RequestState.STARTING && gone.isNotEmpty()) {
                return@transactionCoroutine GrantedItems(tx.askFirst(request, now), granted = emptySet(), gone = goneIds)
            }
            val isNew = request.appliedAt != grantedAt
            if (isNew) {
                val changes = when {
                    // Why something was only suggested can be newer than the grant.
                    request.suspendedAt != null -> others.filter { it.suggestsBecause == null }

                    request.isGrantedByServer -> others.filter { it.suggestsBecause != SuggestReason.CANCELLED }

                    else -> missing
                }
                tx.saveChanges(changes) { item ->
                    val again = item.lookedForAgain(now)
                    // The time of the grant is that from before, so by the plan it could take weeks.
                    val isDue = request.suspendedAt != null && item.availableAt?.let { it <= now } == true
                    if (isDue && item.nextSearchAt == null) again.copy(nextSearchAt = now) else again
                }
                tx
                    .update(MEDIA_REQUEST)
                    .set(MEDIA_REQUEST.APPLIED_AT, grantedAt)
                    .setNull(MEDIA_REQUEST.SUSPENDED_AT)
                    .set(MEDIA_REQUEST.CHANGED_ITEMS, request.changedItems.orEmpty().mergedWith(changes.mapNotNull { it.toChange() }))
                    .where(MEDIA_REQUEST.ID.eq(id))
                    .awaitFirstOrNull()
                tx.updateGrants(version, deleted)
                tx.updateSecondVersions(version.id, deleted)
            }
            val granted = tx.findItems(version.id).filter { it.requestGrantedAt != null }.map { it.metadataId }
            GrantedItems(
                request = tx.findRequests(listOf(id)).single(),
                granted = granted.intersect(missing.map { it.metadataId }.toSet()),
                gone = goneIds - granted.toSet(),
            )
        }

    /**
     * Nothing is downloaded for these requests until they're granted again with [grant], as their users can't have the title anymore. The
     * time of the grant stays. What loads goes on.
     *
     * A movie that is here has no grant anymore, so its second version stays away for good.
     *
     * @return those that were changed.
     */
    suspend fun suspend(
        ids: Collection<Int>,
        now: Instant,
    ): List<MediaRequestRow> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.findRequests(ids).filter { it.activeGrant != null || it.hasGrantForSecond }.map { request ->
                tx.endGrants(listOf(request.id!!))
                tx
                    .update(MEDIA_REQUEST)
                    .set(MEDIA_REQUEST.GRANTED_AT, request.grantedAt)
                    .set(MEDIA_REQUEST.SUSPENDED_AT, now)
                    .where(MEDIA_REQUEST.ID.eq(request.id))
                    .awaitFirstOrNull()
                if (request.hasGrantForSecond) request.versionId?.let { tx.updateSecondVersions(it) }
                tx.findRequests(listOf(request.id!!)).single()
            }
        }

    /**
     * Requests that the server has granted by itself wait for a person from now on, as something of them was deleted. Those that have
     * a download already, or that a person has granted, stay as they are.
     *
     * @return those that wait now.
     */
    suspend fun askAboutDeleted(
        ids: Collection<Int>,
        now: Instant,
    ): List<MediaRequestRow> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .findRequests(ids)
                .filter { it.state == RequestState.STARTING && it.isGrantedByServer && it.grantedAt != null }
                .map { tx.askFirst(it, now) }
        }

    private suspend fun DSLContext.askFirst(
        request: MediaRequestRow,
        now: Instant,
    ): MediaRequestRow {
        update(MEDIA_REQUEST).set(MEDIA_REQUEST.NEEDS_APPROVAL, true).where(MEDIA_REQUEST.ID.eq(request.id)).awaitFirstOrNull()
        return saveRequest(request, request.copy(state = RequestState.OPEN, grantedAt = null, issue = RequestIssue.WAS_DELETED), now)
    }

    private fun WantedItemRow.lookedForAgain(now: Instant): WantedItemRow {
        val isGone = fileState == WantedFileState.GONE
        return copy(
            fileState = WantedFileState.NONE,
            keepsFile = keepsFile && !isGone,
            releasesResetAt = if (isGone) now else releasesResetAt,
            suggestsBecause = null,
            attemptsResetAt = now,
        )
    }

    private fun WantedItemRow.toChange(): GrantedItemChange? {
        val isGone = fileState == WantedFileState.GONE
        if (!isGone && suggestsBecause == null) return null
        return GrantedItemChange(metadataId, isGone, isGone && keepsFile, suggestsBecause)
    }

    /**
     * Ends these requests with everything that their grants have changed. What loads goes on.
     *
     * It has to be called while nothing is chosen for the title, so that no download is added meanwhile.
     *
     * @param to [RequestState.DENIED] and [RequestState.WITHDRAWN] are only possible as long as nothing of it loads or is here,
     * [RequestState.AVAILABLE] once something is here.
     * @param titleId the movie or show of the requests, null for those that have none yet. All others are left.
     * @param answer what the user is told, only when it's denied.
     */
    suspend fun end(
        ids: Collection<Int>,
        to: RequestState,
        titleId: MetadataId?,
        decidedBy: UserId?,
        now: Instant,
        answer: String? = null,
    ): EndedRequests {
        require(to == RequestState.DENIED || to == RequestState.WITHDRAWN || to == RequestState.AVAILABLE)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.findRequests(ids)
            val failures = (ids - present.map { it.id!! }.toSet()).associateWith { RequestProblem.REQUEST_NOT_FOUND }.toMutableMap()
            val (ofTitle, others) = present.partition { it.metadataId == titleId }
            val ended = ofTitle.mapNotNull { request ->
                val problem = tx.findProblem(request, to)
                if (problem != null) {
                    failures[request.id!!] = problem
                    return@mapNotNull null
                }
                val changed = request.copy(
                    state = to,
                    grantedAt = null,
                    issue = null,
                    decidedBy = decidedBy,
                    decidedAt = now,
                    answer = answer.takeIf { to == RequestState.DENIED },
                    // The second version of a movie isn't looked for anymore either.
                    suspendedAt = if (to == RequestState.AVAILABLE && request.mediaKind == MediaKind.MOVIE) now else request.suspendedAt,
                )
                tx.saveRequest(request, changed, now)
            }
            // Nobody asks about what a person has chosen otherwise, also when it only fails later.
            tx.leaveSearches(ended.map { it.id!! }.toSet(), now)
            EndedRequests(ended, failures, others.map { it.id!! }.toSet())
        }
    }

    private suspend fun DSLContext.findProblem(
        request: MediaRequestRow,
        to: RequestState,
    ): RequestProblem? =
        when {
            request.state.isFinal -> {
                RequestProblem.ALREADY_DECIDED
            }

            to == RequestState.AVAILABLE -> {
                val canStop = when (request.state) {
                    RequestState.AVAILABLE -> request.grantedAt != null || isSecondSought(request)
                    RequestState.STARTING, RequestState.APPROVED -> request.readyAt != null
                    else -> false
                }
                if (canStop) null else RequestProblem.ALREADY_DECIDED
            }

            request.state == RequestState.AVAILABLE || request.readyAt != null -> {
                RequestProblem.DOWNLOAD_STARTED
            }

            else -> {
                RequestProblem.DOWNLOAD_STARTED.takeIf { hasDownload(request, LOADING_STATES) }
            }
        }

    /** Whether the server still looks for the second version of a movie that is here. */
    private suspend fun DSLContext.isSecondSought(request: MediaRequestRow): Boolean {
        if (!request.hasGrantForSecond) return false
        return select(WANTED_ITEM.METADATA_ID)
            .from(WANTED_ITEM)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
            .where(
                WANTED_VERSION.FOLLOWS_ID.eq(request.versionId),
                WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull,
                WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE),
            ).awaitInto<MetadataId>()
            .isNotEmpty()
    }

    /**
     * Whether its version, or the second one that was added with it, has a download in one of these [states] with something that it asks
     * for.
     */
    private suspend fun DSLContext.hasDownload(
        request: MediaRequestRow,
        states: Set<AcquisitionState>,
    ): Boolean {
        if (request.versionId == null) return false
        val order = findOrder(request)
        val second = select(WANTED_VERSION.ID).from(WANTED_VERSION).where(WANTED_VERSION.FOLLOWS_ID.eq(request.versionId))
        val seasons = selectDistinct(METADATA.PARENT_INDEX)
            .from(ACQUISITION)
            .join(ACQUISITION_ITEM)
            .on(ACQUISITION_ITEM.ACQUISITION_ID.eq(ACQUISITION.ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(ACQUISITION_ITEM.METADATA_ID))
            .where(
                ACQUISITION.VERSION_ID.eq(request.versionId).or(ACQUISITION.VERSION_ID.`in`(second)),
                ACQUISITION.STATE.`in`(states),
                ACQUISITION_ITEM.STATE.`in`(AcquisitionItemState.WANTED, AcquisitionItemState.IMPORTED),
            ).fetchAsync()
            .await()
        return seasons.any { request.covers(it.value1(), order) }
    }

    private suspend fun DSLContext.findOrder(request: MediaRequestRow): String? =
        request.metadataId?.let { WantedTitleDao(this).findAppliedOrders(listOf(it))[it] }

    /**
     * The user knows the news of these requests.
     *
     * @param until the time of the last ones that were shown, later ones stay unseen.
     */
    suspend fun setSeen(
        userId: UserId,
        ids: Collection<Int>,
        until: Instant,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .findRequests(ids)
                .filter { request -> request.userId == userId && request.isUnseen && request.newsAt!! <= until }
                .forEach {
                    tx
                        .update(MEDIA_REQUEST)
                        .set(MEDIA_REQUEST.SEEN_AT, it.newsAt)
                        .where(MEDIA_REQUEST.ID.eq(it.id))
                        .awaitFirstOrNull()
                }
        }
    }

    /**
     * What the user can play of these movies and shows, by the movie or episode, and since when there was a file for it without a break.
     * A better file that has replaced another one isn't new, while a deleted title is when it comes back.
     */
    suspend fun findPlayable(
        titleIds: Collection<MetadataId>,
        access: ContentAccess,
    ): Map<MetadataId, Instant> {
        val files = titleIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db
                .select(
                    MEDIA_LINK.ID,
                    MEDIA_LINK.METADATA_ID,
                    MEDIA_LINK.CREATED_AT,
                    MEDIA_LINK_RELEASE.ACQUISITION_ID,
                    MEDIA_LINK_RELEASE.IMPORTED_AT,
                ).from(MEDIA_LINK)
                .leftJoin(MEDIA_LINK_RELEASE)
                .on(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
                .where(
                    MEDIA_LINK.METADATA_ID.isNotNull,
                    coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID).`in`(ids),
                    isPlayable(access, libraryId = null),
                ).fetchAsync()
                .await()
                .map { PlayableFile(it.value1()!!, it.value2()!!, it.value3()!!, it.value4(), it.value5()) }
        }
        val fileIds = files.map { it.id }
        val others = fileIds.chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db
                .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, MEDIA_LINK_EPISODE.METADATA_ID)
                .from(MEDIA_LINK_EPISODE)
                .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(ids))
                .fetchAsync()
                .await()
                .map { it.value1()!! to it.value2()!! }
        }
        val replaced = findReplaced(fileIds)
        val times = files.associate { it.id to it.findStart(replaced) }
        return (files.map { it.id to it.titleId } + others)
            .groupBy({ (_, titleId) -> titleId }, { (id, _) -> times.getValue(id) })
            .mapValues { (_, starts) -> starts.min() }
    }

    private class PlayableFile(
        val id: MediaLinkId,
        val titleId: MetadataId,
        val createdAt: Instant,
        val acquisitionId: AcquisitionId?,
        val importedAt: Instant?,
    ) {
        /** @param replaced see [findReplaced]. */
        fun findStart(replaced: Map<Pair<MediaLinkId, AcquisitionId>, Instant?>): Instant {
            if (acquisitionId == null || importedAt == null) return createdAt
            val key = id to acquisitionId
            // The record can be of a file at the same place that was deleted before.
            return if (key in replaced) replaced[key] ?: Instant.DISTANT_PAST else importedAt
        }
    }

    /** Files that took the place of others when they were imported, and since when there was one. Null when nobody knows. */
    private suspend fun findReplaced(ids: List<MediaLinkId>): Map<Pair<MediaLinkId, AcquisitionId>, Instant?> {
        val old = MEDIA_LINK.`as`("replaced_link")
        return ids
            .chunked(WANTED_QUERY_IDS)
            .flatMap { chunk ->
                db
                    .select(ACQUISITION_FILE.MEDIA_LINK_ID, ACQUISITION_FILE.ACQUISITION_ID, old.CREATED_AT)
                    .from(ACQUISITION_FILE)
                    .join(ACQUISITION_REPLACED_FILE)
                    .on(
                        ACQUISITION_REPLACED_FILE.ACQUISITION_ID.eq(ACQUISITION_FILE.ACQUISITION_ID),
                        ACQUISITION_REPLACED_FILE.FILE_INDEX.eq(ACQUISITION_FILE.FILE_INDEX),
                    ).leftJoin(old)
                    .on(old.ID.eq(ACQUISITION_REPLACED_FILE.MEDIA_LINK_ID))
                    .where(ACQUISITION_FILE.MEDIA_LINK_ID.`in`(chunk))
                    .fetchAsync()
                    .await()
                    .map { (it.value1()!! to it.value2()!!) to it.value3() }
            }.groupBy({ it.first }, { it.second })
            .mapValues { (_, starts) -> if (null in starts) null else starts.filterNotNull().min() }
    }

    /** Forgets the requests that were withdrawn before that, and those of deleted profiles. */
    suspend fun deleteWithdrawn(before: Instant) {
        db
            .deleteFrom(MEDIA_REQUEST)
            .where(MEDIA_REQUEST.STATE.eq(RequestState.WITHDRAWN), MEDIA_REQUEST.DECIDED_AT.lt(before))
            .awaitFirstOrNull()
        db.deleteFrom(DELETED_PROFILE_REQUEST).where(DELETED_PROFILE_REQUEST.CREATED_AT.lt(before)).awaitFirstOrNull()
    }
}

/** Whether there is something that the user doesn't know yet. */
val MediaRequestRow.isUnseen: Boolean get() = newsAt != null && seenAt.let { it == null || it < newsAt!! }

/** Whether a movie that is here still lets the server look for its second version, see [MediaRequestDao.findGrants]. */
val MediaRequestRow.hasGrantForSecond: Boolean
    get() = mediaKind == MediaKind.MOVIE && state == RequestState.AVAILABLE && readyAt != null && grantedAt == null && suspendedAt == null

/** The same as [isUnseen]. */
private val hasNews: Condition =
    MEDIA_REQUEST.NEWS_AT.isNotNull.and(MEDIA_REQUEST.SEEN_AT.isNull.or(MEDIA_REQUEST.SEEN_AT.lt(MEDIA_REQUEST.NEWS_AT)))

/** With the present rating of the title, as the stored one can be old. */
private fun ContentAccess.allowsRequest(): Condition {
    val maxAge = maxAge ?: return noCondition()
    val present = field(select(METADATA.MIN_AGE).from(METADATA).where(METADATA.ID.eq(MEDIA_REQUEST.METADATA_ID)))
    val minAge = coalesce(present, MEDIA_REQUEST.MIN_AGE)
    return if (allowsUnrated) minAge.le(maxAge).or(minAge.isNull) else minAge.le(maxAge)
}

private suspend fun DSLContext.findRequests(ids: Collection<Int>): List<MediaRequestRow> =
    ids
        .distinct()
        .chunked(WANTED_QUERY_IDS)
        .flatMap { selectFrom(MEDIA_REQUEST).where(MEDIA_REQUEST.ID.`in`(it)).awaitInto<MediaRequestRow>() }
        .sortedBy { it.id }

private suspend fun DSLContext.findVersion(id: WantedVersionId): WantedVersionRow? =
    selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.eq(id)).awaitFirstOrNullInto()

private suspend fun DSLContext.findItems(versionId: WantedVersionId): List<WantedItemRow> =
    selectFrom(WANTED_ITEM).where(WANTED_ITEM.VERSION_ID.eq(versionId)).awaitInto()

private suspend fun DSLContext.findOwnGrantsOf(versionId: WantedVersionId): List<MediaRequestRow> =
    selectFrom(MEDIA_REQUEST).where(MEDIA_REQUEST.VERSION_ID.eq(versionId), MEDIA_REQUEST.GRANTED_AT.isNotNull).awaitInto()

private suspend fun DSLContext.findGrantsOf(versionId: WantedVersionId): List<MediaRequestRow> =
    findAllGrants(listOf(versionId))[versionId].orEmpty()

private suspend fun DSLContext.findAllGrants(ids: Collection<WantedVersionId>): Map<WantedVersionId, List<MediaRequestRow>> =
    ids.distinct().chunked(WANTED_QUERY_IDS).fold(emptyMap()) { all, some -> all + findGrantsOfSome(some) }

private suspend fun DSLContext.findGrantsOfSome(ids: List<WantedVersionId>): Map<WantedVersionId, List<MediaRequestRow>> {
    val first = WANTED_VERSION.`as`("first_version")
    val followed = select(WANTED_VERSION.ID, WANTED_VERSION.FOLLOWS_ID)
        .from(WANTED_VERSION)
        .join(first)
        .on(first.ID.eq(WANTED_VERSION.FOLLOWS_ID))
        // Both would be alike otherwise.
        .where(WANTED_VERSION.ID.`in`(ids), WANTED_VERSION.QUALITY_PROFILE_ID.ne(first.QUALITY_PROFILE_ID))
        .fetchAsync()
        .await()
        .associate { it.value1()!! to it.value2()!! }
    val requests = selectFrom(MEDIA_REQUEST)
        .where(MEDIA_REQUEST.VERSION_ID.`in`((ids + followed.values).distinct()))
        .and(MEDIA_REQUEST.GRANTED_AT.isNotNull.or(MEDIA_REQUEST.STATE.eq(RequestState.AVAILABLE)))
        .awaitInto<MediaRequestRow>()
        .groupBy { it.versionId!! }
    return ids
        .associateWith { id ->
            requests[id].orEmpty().filter { it.grantedAt != null } +
                followed[id]?.let(requests::get).orEmpty().mapNotNull { it.toGrantOf(id) }
        }.filterValues { it.isNotEmpty() }
}

/** The grant of a movie ends with its first file, but the second version can still be missing then. */
private fun MediaRequestRow.toGrantOf(second: WantedVersionId): MediaRequestRow? {
    if (grantedAt != null) return copy(versionId = second)
    val time = readyAt.takeIf { hasGrantForSecond } ?: return null
    return copy(versionId = second, grantedAt = time, appliedAt = time)
}

/** Writes what [MediaRequestDao.move] and [MediaRequestDao.end] change, and what the user is told about it. */
private suspend fun DSLContext.saveRequest(
    present: MediaRequestRow,
    changed: MediaRequestRow,
    now: Instant,
): MediaRequestRow {
    val id = present.id!!
    val isEnded = present.grantedAt != null && changed.grantedAt == null
    if (isEnded) endGrants(listOf(id), includesSecond = false)
    val news = findNews(present, changed)
    // A person who says yes again knows better than what was before.
    val isSameGrant = present.grantedAt == changed.grantedAt
    val isNewMovie = changed.mediaKind == MediaKind.MOVIE && changed.state == RequestState.AVAILABLE && present.state != changed.state
    val suspendedAt = when {
        changed.suspendedAt != present.suspendedAt -> changed.suspendedAt

        // What nobody has granted for the first version isn't looked for in the second one either.
        isNewMovie -> now.takeIf { present.grantedAt == null }

        isSameGrant -> present.suspendedAt

        else -> null
    }
    update(MEDIA_REQUEST)
        .set(MEDIA_REQUEST.STATE, changed.state)
        .set(MEDIA_REQUEST.TITLE, changed.title)
        .set(MEDIA_REQUEST.YEAR, changed.year)
        .set(MEDIA_REQUEST.POSTER_URL, changed.posterUrl)
        .set(MEDIA_REQUEST.MIN_AGE, changed.minAge)
        .set(MEDIA_REQUEST.GRANTED_AT, changed.grantedAt)
        .set(MEDIA_REQUEST.CHOSEN_AT, changed.chosenAt)
        .set(MEDIA_REQUEST.LIBRARY_ID, changed.libraryId)
        .set(MEDIA_REQUEST.PROFILE_ID, changed.profileId)
        .set(MEDIA_REQUEST.SUSPENDED_AT, suspendedAt)
        .set(MEDIA_REQUEST.REFUSED, if (isSameGrant) present.refused else null)
        .set(MEDIA_REQUEST.ISSUE, changed.issue)
        .set(MEDIA_REQUEST.PREPARED_AT, changed.preparedAt)
        .set(MEDIA_REQUEST.DECIDED_BY, changed.decidedBy)
        .set(MEDIA_REQUEST.DECIDED_AT, changed.decidedAt)
        .set(MEDIA_REQUEST.ANSWER, changed.answer)
        .set(MEDIA_REQUEST.READY_AT, changed.readyAt)
        .set(MEDIA_REQUEST.NEWS, news ?: present.news)
        // News of the same moment as those that were seen are still new.
        .set(MEDIA_REQUEST.NEWS_AT, if (news == null) present.newsAt else maxOf(now, present.newsAt?.plus(1.milliseconds) ?: now))
        .where(MEDIA_REQUEST.ID.eq(id))
        .awaitFirstOrNull()
    // What the second version still gets depends on the new state.
    if (isEnded || suspendedAt != present.suspendedAt) present.versionId?.let { updateSecondVersions(it) }
    return findRequests(listOf(id)).single()
}

/**
 * No other release takes the place of what a person has chosen for these requests, unless somebody else waits for it as well. What loads
 * goes on.
 */
internal suspend fun DSLContext.leaveSearches(
    requestIds: Set<Int>,
    now: Instant,
) {
    if (requestIds.isEmpty()) return
    selectFrom(RELEASE_SEARCH)
        .where(RELEASE_SEARCH.REQUEST_IDS.isNotNull)
        .awaitInto<ReleaseSearchRow>()
        .filter { search -> search.requestIds!!.any { it in requestIds } }
        .forEach { search ->
            val left = search.requestIds!! - requestIds
            if (left.isNotEmpty()) {
                update(RELEASE_SEARCH).set(RELEASE_SEARCH.REQUEST_IDS, left).where(RELEASE_SEARCH.ID.eq(search.id)).awaitFirstOrNull()
                return@forEach
            }
            update(
                ACQUISITION,
            ).set(ACQUISITION.GAVE_UP_AT, now).where(ACQUISITION.SEARCH_ID.eq(search.id), isWithoutNext()).awaitFirstOrNull()
            deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(search.id)).awaitFirstOrNull()
        }
}

private fun findNews(
    present: MediaRequestRow,
    changed: MediaRequestRow,
): RequestNews? =
    when {
        changed.state != present.state && changed.state == RequestState.DENIED -> RequestNews.DENIED
        changed.state != present.state && changed.state == RequestState.ENDED -> RequestNews.ENDED
        present.readyAt == null && changed.readyAt != null -> RequestNews.READY
        changed.state != present.state && changed.state == RequestState.APPROVED && changed.needsApproval -> RequestNews.APPROVED
        else -> null
    }

/** What decides about the items of a version. */
private class VersionScope(
    val items: List<WantedItemRow>,
    /** Of the episodes, by their id. */
    val seasons: Map<MetadataId, Int?>,
    val choices: StoredChoices,
    val order: String?,
    val deleted: Set<MetadataId>,
)

/** @param deleted those that are known besides the ones of the database. */
private suspend fun DSLContext.loadScope(
    version: WantedVersionRow,
    deleted: Set<MetadataId> = emptySet(),
): VersionScope {
    val titleId = version.metadataId
    val titles = WantedTitleDao(this)
    val items = findItems(version.id)
    return VersionScope(
        items = items,
        seasons = titles.findEpisodes(listOf(titleId)).associate { it.id to it.season },
        choices = titles.findChoices(listOf(titleId))[titleId] ?: StoredChoices(),
        order = titles.findAppliedOrders(listOf(titleId))[titleId],
        deleted = deleted + findDeletedTitles(items.map { it.metadataId }),
    )
}

/** Stores for each item whether a request lets the server download it. What nothing wants anymore isn't searched. */
private suspend fun DSLContext.updateGrants(
    version: WantedVersionRow,
    deleted: Set<MetadataId> = emptySet(),
) {
    val scope = loadScope(version, deleted)
    val grants = RequestGrants(findGrantsOf(version.id), scope.choices, scope.order, scope.deleted)
    saveChanges(scope.items) { item ->
        val grantedAt = grants.find(item, scope.seasons[item.metadataId])
        val isMonitored = version.isMonitored == true && item.isMonitored != false
        val isLost = item.requestGrantedAt != null && grantedAt == null && !isMonitored
        item.copy(requestGrantedAt = grantedAt, nextSearchAt = item.nextSearchAt.takeUnless { isLost })
    }
}

/** The same for those that were added together with this one. */
private suspend fun DSLContext.updateSecondVersions(
    id: WantedVersionId,
    deleted: Set<MetadataId> = emptySet(),
) {
    selectFrom(WANTED_VERSION)
        .where(WANTED_VERSION.FOLLOWS_ID.eq(id))
        .awaitInto<WantedVersionRow>()
        .forEach { updateGrants(it, deleted) }
}

/**
 * Takes back the grants of these requests in the same transaction, with what they have changed. Their state stays.
 *
 * What another request still asks for stays as well, and is taken back with that one.
 *
 * @param includesSecond false when the caller looks after the versions that follow.
 */
internal suspend fun DSLContext.endGrants(
    ids: Collection<Int>,
    includesSecond: Boolean = true,
) {
    val ended = findRequests(ids).filter { it.grantedAt != null }
    ended.forEach {
        update(MEDIA_REQUEST)
            .setNull(MEDIA_REQUEST.GRANTED_AT)
            .setNull(MEDIA_REQUEST.APPLIED_AT)
            .setNull(MEDIA_REQUEST.CHANGED_ITEMS)
            .where(MEDIA_REQUEST.ID.eq(it.id))
            .awaitFirstOrNull()
    }
    ended.filter { it.appliedAt != null }.groupBy { it.versionId }.forEach { (versionId, requests) ->
        // Its items are gone with it.
        val version = versionId?.let { findVersion(it) } ?: return@forEach
        updateGrants(version)
        if (includesSecond) updateSecondVersions(version.id)
        val changes = requests.fold(emptyList<GrantedItemChange>()) { all, it -> all.mergedWith(it.changedItems.orEmpty()) }
        if (changes.isNotEmpty()) undoChanges(version, changes)
    }
}

/** The same for all requests of these versions, for when somebody turns them off. The first version of a title keeps those of a second one. */
internal suspend fun DSLContext.endGrantsOfVersions(ids: Collection<WantedVersionId>) {
    endGrants(ids.distinct().flatMap { findOwnGrantsOf(it) }.map { it.id!! })
    selectFrom(WANTED_VERSION)
        .where(WANTED_VERSION.ID.`in`(ids), WANTED_VERSION.FOLLOWS_ID.isNotNull)
        .awaitInto<WantedVersionRow>()
        .forEach { version ->
            update(WANTED_VERSION).setNull(WANTED_VERSION.FOLLOWS_ID).where(WANTED_VERSION.ID.eq(version.id)).awaitFirstOrNull()
            updateGrants(version)
        }
}

private suspend fun DSLContext.undoChanges(
    version: WantedVersionRow,
    changes: List<GrantedItemChange>,
) {
    val scope = loadScope(version)
    val byItem = changes.associateBy { it.metadataId }
    val (stillGranted, others) = scope.items.filter { it.metadataId in byItem }.partition { it.requestGrantedAt != null }
    addChanges(version, scope, stillGranted, byItem)
    val loading = findLoadingItems(version.id)
    saveChanges(others.filter { it.fileState == WantedFileState.NONE }) { item ->
        val change = byItem.getValue(item.metadataId)
        val isGone = change.wasGone && item.metadataId !in loading
        item.copy(
            fileState = if (isGone) WantedFileState.GONE else item.fileState,
            keepsFile = item.keepsFile || (isGone && change.keptFile),
            // When its download doesn't work out, it still stays away.
            suggestsBecause = if (change.wasGone && !isGone) SuggestReason.DELETED else item.suggestsBecause ?: change.suggestedBecause,
        )
    }
}

/** The requests that let the server download these items know from then on what has to be undone. */
private suspend fun DSLContext.addChanges(
    version: WantedVersionRow,
    scope: VersionScope,
    granted: List<WantedItemRow>,
    changes: Map<MetadataId, GrantedItemChange>,
) {
    val requests = findOwnGrantsOf(version.id)
    granted
        .groupBy { item ->
            requests
                .filter { it.activeGrant == item.requestGrantedAt && it.covers(scope.seasons[item.metadataId], scope.order) }
                .maxByOrNull { it.id!! }
        }.forEach { (request, items) ->
            if (request == null) return@forEach
            val added = items.map { changes.getValue(it.metadataId) }
            update(MEDIA_REQUEST)
                .set(MEDIA_REQUEST.CHANGED_ITEMS, request.changedItems.orEmpty().mergedWith(added))
                .where(MEDIA_REQUEST.ID.eq(request.id))
                .awaitFirstOrNull()
        }
}

/**
 * Somebody only wants to have suggestions for these from now on, while a request lets the server download them. So that counts as soon as
 * the request has ended.
 */
internal suspend fun DSLContext.holdBackLater(
    versionId: WantedVersionId,
    reasons: Map<MetadataId, SuggestReason>,
) {
    val version = findVersion(versionId) ?: return
    val scope = loadScope(version)
    val granted = scope.items.filter { it.metadataId in reasons && it.requestGrantedAt != null }
    addChanges(version, scope, granted, reasons.mapValues { (id, reason) -> GrantedItemChange(id, suggestedBecause = reason) })
}

/**
 * What was only suggested before a request is only suggested again once it has a file, so that a request never brings a better one.
 *
 * @param ids of those that got their file.
 * @return why, it isn't undone again when the request ends.
 */
internal suspend fun DSLContext.takeHeldBack(
    versionId: WantedVersionId,
    ids: Set<MetadataId>,
): Map<MetadataId, SuggestReason> {
    val reasons = mutableMapOf<MetadataId, SuggestReason>()
    for (request in findOwnGrantsOf(versionId)) {
        val (taken, left) = request.changedItems.orEmpty().partition { it.metadataId in ids && it.suggestedBecause != null }
        if (taken.isEmpty()) continue
        taken.filter { it.suggestedBecause != SuggestReason.DELETED }.forEach { reasons[it.metadataId] = it.suggestedBecause!! }
        update(MEDIA_REQUEST).set(MEDIA_REQUEST.CHANGED_ITEMS, left).where(MEDIA_REQUEST.ID.eq(request.id)).awaitFirstOrNull()
    }
    return reasons
}

/**
 * The [change] of a person can forget what was turned off for a show, for example when they choose another rule. For requests that were
 * granted before it stays off.
 */
internal suspend fun DSLContext.keepRefused(
    showId: MetadataId,
    change: MonitoringChange,
) {
    val granted = selectFrom(MEDIA_REQUEST)
        .where(MEDIA_REQUEST.METADATA_ID.eq(showId), MEDIA_REQUEST.GRANTED_AT.isNotNull)
        .awaitInto<MediaRequestRow>()
    if (granted.isEmpty()) return
    val choices = MonitoringChoiceDao(this).find(showId)
    val orders = change.seasons.map { it.episodeOrder }.toSet()
    val isForgotten = change.removesAll || (orders.isNotEmpty() && choices.seasons.any { it.episodeOrder !in orders })
    for (request in granted) {
        val since = request.grantedAt!!
        val seasons = choices.seasons.filter { isForgotten && it.isMonitored == false && it.userId != null && it.chosenAt > since }
        val episodes = choices.episodes.filter { isForgotten && it.isMonitored == false && it.userId != null && it.chosenAt > since }
        val present = request.refused
        if (seasons.isEmpty() && episodes.isEmpty() && present == null) continue
        val order = seasons.firstOrNull()?.episodeOrder ?: present?.episodeOrder.orEmpty()
        val known = present?.seasons?.takeIf { present.episodeOrder == order }.orEmpty()
        // Whoever turns something on again means it.
        val turnedOn = change.seasons.filter { it.isMonitored == true && it.episodeOrder == order }.map { it.season }
        val episodesOn = change.episodes.filter { it.isMonitored == true }.map { it.episodeId }
        val refused = RefusedEpisodes(
            seasons = known + seasons.filter { it.episodeOrder == order }.map { it.season } - change.removedSeasons - turnedOn.toSet(),
            episodeOrder = order,
            episodeIds = present?.episodeIds.orEmpty() + episodes.map { it.episodeId } - change.removedEpisodes - episodesOn.toSet(),
        )
        update(MEDIA_REQUEST).set(MEDIA_REQUEST.REFUSED, refused).where(MEDIA_REQUEST.ID.eq(request.id)).awaitFirstOrNull()
    }
}

/** The grants of a version that count at the moment. */
internal suspend fun DSLContext.findGrantTimes(versionId: WantedVersionId): Set<Instant> =
    findGrantsOf(versionId).mapNotNull { it.activeGrant }.toSet()

/** What a request lets the server download can change with the choices for a show. */
internal suspend fun DSLContext.updateGrantsOf(showId: MetadataId) {
    selectFrom(WANTED_VERSION)
        .where(WANTED_VERSION.METADATA_ID.eq(showId))
        .awaitInto<WantedVersionRow>()
        .filter { findGrantTimes(it.id).isNotEmpty() }
        .forEach { updateGrants(it) }
}

private suspend fun DSLContext.findLoadingItems(versionId: WantedVersionId): Set<MetadataId> =
    select(ACQUISITION_ITEM.METADATA_ID)
        .from(ACQUISITION_ITEM)
        .join(ACQUISITION)
        .on(ACQUISITION.ID.eq(ACQUISITION_ITEM.ACQUISITION_ID))
        .where(
            ACQUISITION.VERSION_ID.eq(versionId),
            ACQUISITION.STATE.`in`(LOADING_STATES),
            ACQUISITION_ITEM.STATE.`in`(AcquisitionItemState.WANTED, AcquisitionItemState.IMPORTED),
        ).awaitInto<MetadataId>()
        .toSet()

/** Whatever has kept the server from downloading something before is kept, also when only one of the changes knows about it. */
private fun List<GrantedItemChange>.mergedWith(later: List<GrantedItemChange>): List<GrantedItemChange> =
    (this + later).groupBy { it.metadataId }.map { (id, changes) ->
        GrantedItemChange(
            metadataId = id,
            wasGone = changes.any { it.wasGone },
            keptFile = changes.any { it.keptFile },
            suggestedBecause = changes.mapNotNull { it.suggestedBecause }.lastOrNull(),
        )
    }
