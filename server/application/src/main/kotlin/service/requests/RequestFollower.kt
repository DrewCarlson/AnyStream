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
package anystream.service.requests

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.wanted.DeletedRequests
import anystream.acquisition.wanted.RequestedDownloads
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.activeGrant
import anystream.di.ServerScope
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.RequestIssue
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.api.MediaRequest
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** Changes of a title come in groups. */
private val COLLECTING_TIME = 1.seconds

/** What nobody tells is found then, like a new client, a library that was set up, or an episode that airs. */
private val FULL_INTERVAL = 1.minutes

/** Somebody who replaces a file by hand deletes the old one first, and the new one can take long to copy. */
private val REPLACING_TIME = 1.hours

/** They count for the limit of a day until then, and are of no use afterwards. */
private val WITHDRAWN_FOR = 30.days

/** A request can take several steps at once, but never the same one again. */
private const val MAX_STEPS = 5

/** Follows the files and downloads of requests, and tells their users. */
@SingleIn(ServerScope::class)
@Inject
class RequestFollower(
    private val dao: MediaRequestDao,
    private val metadataDao: MetadataDao,
    private val downloads: RequestedDownloads,
    private val deletedRequests: DeletedRequests,
    private val statuses: RequestStatuses,
    private val issues: RequestIssues,
    private val starts: RequestStarts,
    private val locks: RequestLocks,
    private val access: RequestAccess,
    private val notifier: RequestNotifier,
    private val states: AcquisitionStates,
    private val wantedItems: WantedItems,
    private val wantedDownloads: WantedDownloads,
    private val planner: SearchPlanner,
    private val automation: AutomationState,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private val changedTitles = mutableSetOf<MetadataId>()
    private var hasAllChanged = true
    private val signal = Channel<Unit>(Channel.CONFLATED)

    /** What clients show of a request, without what only its progress changes. */
    private data class Shown(
        val state: RequestState,
        val issue: RequestIssue?,
        val progress: RequestProgress?,
        val titleId: MetadataId?,
        val dueCount: Int,
        val hereCount: Int,
        val upcomingCount: Int,
        val canPlay: Boolean,
        val canWithdraw: Boolean,
        val newsAt: Instant?,
    ) {
        constructor(row: MediaRequestRow, request: MediaRequest) : this(
            state = row.state,
            issue = row.issue,
            progress = request.progress,
            titleId = request.metadataId,
            dueCount = request.dueCount,
            hereCount = request.hereCount,
            upcomingCount = request.upcomingCount,
            canPlay = request.canPlay,
            canWithdraw = request.canWithdraw,
            newsAt = row.newsAt,
        )
    }

    /** As it was the last time. */
    private val shown = ConcurrentHashMap<Int, Shown>()

    /** Since when the movies of requests are gone. After a restart it starts again. */
    private val deletedSince = ConcurrentHashMap<Int, Instant>()

    /** @param fullInterval how long all requests aren't looked at after the last time. */
    fun start(
        scope: CoroutineScope,
        fullInterval: Duration = FULL_INTERVAL,
    ) {
        val changes: Flow<Set<MetadataId>?> = merge(
            states.changes.map { setOfNotNull(it.acquisition.metadataId) },
            wantedItems.changes,
            planner.searched.map { setOf(it) },
            wantedDownloads.changes.map { setOf(it) },
            automation.changes.map { null },
        )
        scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            changes.collect { ids ->
                if (ids?.isEmpty() == true) return@collect
                synchronized(changedTitles) { if (ids == null) hasAllChanged = true else changedTitles += ids }
                signal.trySend(Unit)
            }
        }
        // Something of them was deleted while a release was looked for.
        scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { deletedRequests.asked.collect { notifier.tellWaiting(it) } }
        // A title can take long to import, and the others don't wait for that.
        val unapplied = Channel<Set<Int>>(Channel.CONFLATED)
        scope.launch(Dispatchers.Default) {
            for (ids in unapplied) ids.forEach { id -> guard("start the request $id") { look(id) } }
        }
        scope.launch(Dispatchers.Default) {
            var lastFull = TimeSource.Monotonic.markNow()
            while (true) {
                val titles = takeChanged()
                // Also when it fails, so that the next one waits as long.
                if (titles == null) lastFull = TimeSource.Monotonic.markNow()
                guard("follow requests") { lookAtAll(titles).takeIf { it.isNotEmpty() }?.let { unapplied.send(it) } }
                if (titles == null) guard("forget withdrawn requests") { dao.deleteWithdrawn(clock.now() - WITHDRAWN_FOR) }
                withTimeoutOrNull(fullInterval - lastFull.elapsedNow()) {
                    signal.receive()
                    delay(COLLECTING_TIME)
                }
                if (lastFull.elapsedNow() >= fullInterval) synchronized(changedTitles) { hasAllChanged = true }
            }
        }
    }

    /** @return the movies and shows that have changed since the last time, null for all. */
    private fun takeChanged(): Set<MetadataId>? =
        synchronized(changedTitles) {
            val all = hasAllChanged
            val some = changedTitles.toSet()
            changedTitles.clear()
            hasAllChanged = false
            if (all) null else some
        }

    /**
     * Requests that somebody else is busy with are left out, as they're looked at afterwards.
     *
     * @param titleIds of movies and shows, null for all requests.
     * @return those that still have to be prepared or granted, which [look] does.
     */
    internal suspend fun lookAtAll(titleIds: Set<MetadataId>? = null): Set<Int> {
        val active = dao.findActive()
        if (titleIds == null) {
            val ids = active.map { it.id!! }.toSet()
            shown.keys.retainAll(ids)
            deletedSince.keys.retainAll(ids)
        }
        // One that isn't prepared yet only knows its title by the id of the provider.
        val changed = if (titleIds == null) active else active.filter { (it.metadataId ?: findTitleId(it)) in titleIds }
        if (changed.isEmpty()) return emptySet()
        val conditions = issues.openRound()
        val unapplied = mutableSetOf<Int>()
        changed.forEach { request ->
            val id = request.id!!
            guard("look at the request $id") {
                locks.tryWithLock(id) { if (look(id, conditions, canStart = false)) unapplied += id }
            }
        }
        return unapplied
    }

    private suspend fun findTitleId(request: MediaRequestRow): MetadataId? = metadataDao.findByRemoteId(request.remoteId)?.id

    private suspend fun guard(
        name: String,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("Couldn't {}", name, e)
        }
    }

    /** Brings the state of one request up to date. */
    suspend fun look(id: Int) {
        locks.withLocks(listOf(id)) { look(id, issues.openRound(), canStart = true) }
    }

    /**
     * @param canStart whether it may import the title, which can take long.
     * @return whether it still has to be prepared or granted.
     */
    private suspend fun look(
        id: Int,
        conditions: RequestConditions,
        canStart: Boolean,
    ): Boolean {
        val before = dao.find(id) ?: return false
        if (before.state.isFinal) return false
        follow(id)
        val present = load(id) ?: return false
        val request = present.request
        // Somebody can have chosen another library since.
        val isMoved = request.libraryId != null && request.libraryId != present.version?.libraryId
        val isLost = !isMoved && present.findAccessIssue() != null
        if (isLost && request.activeGrant != null) {
            // It counts again when the user can have the title again.
            downloads.suspend(setOf(id))
        }
        // It waits for its version, or the server was stopped in between.
        val isUnapplied = !isLost && request.grantedAt != null && !request.state.isFinal && request.appliedAt != request.grantedAt
        val isDue = isUnapplied && starts.canTryAgain(id)
        if (isDue && canStart) {
            starts.start(setOf(id))
            follow(id)
        }
        val situation = load(id) ?: return false
        val issue = issues.find(situation, conditions)
        val now = if (issue == situation.request.issue) situation.request else saveIssue(situation.request, issue)
        tell(before, now, situation)
        return isDue && !canStart
    }

    private suspend fun load(id: Int): RequestSituation? {
        val request = dao.find(id) ?: return null
        val access = access.find(request.userId) ?: RequestAccess.NOTHING
        return statuses.load(listOf(request), access).single()
    }

    /** Takes all steps that are due. */
    private suspend fun follow(id: Int) {
        repeat(MAX_STEPS) {
            val situation = load(id) ?: return
            val step = situation.findStep(staysDeleted(situation)) ?: return
            take(step, situation.request)
            // It stays when a download is just being added.
            if (step == RequestStep.Reopen) return
        }
    }

    private fun staysDeleted(situation: RequestSituation): Boolean {
        val id = situation.request.id!!
        if (!situation.isDeletedAgain) {
            deletedSince.remove(id)
            return false
        }
        val now = clock.now()
        return now - deletedSince.getOrPut(id) { now } >= REPLACING_TIME
    }

    private suspend fun take(
        step: RequestStep,
        request: MediaRequestRow,
    ) {
        val now = clock.now()

        suspend fun move(change: (MediaRequestRow) -> MediaRequestRow) {
            // A person can have decided meanwhile.
            dao.move(listOf(request.id!!), setOf(request.state), now) { if (it.isAsBefore(request)) change(it) else it }
        }
        when (step) {
            is RequestStep.Move -> move {
                it.copy(
                    state = step.to,
                    grantedAt = it.grantedAt.takeIf { step.keepsGrant },
                    preparedAt = it.preparedAt.takeIf { step.keepsGrant },
                    issue = null,
                    readyAt = it.readyAt ?: now.takeIf { step.isNew },
                )
            }

            RequestStep.ForgetVersion -> move { it.copy(preparedAt = null) }

            RequestStep.TellReady -> move { it.copy(readyAt = now) }

            RequestStep.Reopen -> downloads.reopen(request.id!!)
        }
    }

    private fun MediaRequestRow.isAsBefore(other: MediaRequestRow): Boolean =
        grantedAt == other.grantedAt && chosenAt == other.chosenAt && versionId == other.versionId

    private suspend fun saveIssue(
        request: MediaRequestRow,
        issue: RequestIssue?,
    ): MediaRequestRow =
        dao
            .move(listOf(request.id!!), setOf(request.state), clock.now()) { if (it.isAsBefore(request)) it.copy(issue = issue) else it }
            .singleOrNull() ?: request

    private fun tell(
        before: MediaRequestRow,
        now: MediaRequestRow,
        situation: RequestSituation,
    ) {
        val present = Shown(now, situation.describe())
        val previous = shown.put(before.id!!, present)
        val isStored = now.state != before.state || now.issue != before.issue || now.newsAt != before.newsAt
        // The first time after a start, nobody knows what clients show.
        if (isStored || (previous != null && previous != present)) notifier.tellChanged(now.userId)
    }
}
