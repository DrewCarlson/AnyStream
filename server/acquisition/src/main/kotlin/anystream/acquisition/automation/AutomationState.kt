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
package anystream.acquisition.automation

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.isRequested
import anystream.acquisition.wanted.isWanted
import anystream.db.AutomationStateDao
import anystream.di.ServerScope
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.StartObstacle
import anystream.models.UserId
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Instant

/** Something is wrong with the server or a client then, and more downloads would only make it worse. */
private const val FAILURES_UNTIL_STOP = 5
private const val PROBLEMS_UNTIL_STOP = 10

/** What stops everything, so that nothing is searched either. */
val GENERAL_OBSTACLES = setOf(StartObstacle.OFF, StartObstacle.PAUSED, StartObstacle.STOPPED, StartObstacle.CLOCK_WRONG)

/** Whether the server may download something by itself, as people have set it. */
@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<AutomationGate>(),
)
@Inject
class AutomationState(
    private val dao: AutomationStateDao,
    private val states: AcquisitionStates,
    private val clockCheck: ClockCheck,
    private val items: WantedItems,
    private val clock: Clock,
) : AutomationGate {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val changeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Not when a pause ends by itself. */
    val changes: SharedFlow<Unit> = changeFlow.asSharedFlow()

    /** Stops after too many failures from then on. */
    fun start(scope: CoroutineScope) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            states.changes.collect { change ->
                val acquisition = change.acquisition
                val isProblem = acquisition.state == AcquisitionState.FAILED || acquisition.state == AcquisitionState.NEEDS_ATTENTION
                if (acquisition.chosenBy != ChosenBy.SERVER || !isProblem || change.previous == acquisition.state) return@collect
                try {
                    checkFailures()
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    logger.error("Couldn't look at the failures of automatic downloads", e)
                }
            }
        }
    }

    suspend fun checkFailures() {
        val state = dao.find()
        if (state.stoppedAt != null) return
        // The same failures must not stop it again. A time from a wrong clock would keep all later ones from stopping it.
        val since = state.continuedAt?.takeIf { it <= clock.now() }
        val hasTooMany = dao.haveAllFailed(FAILURES_UNTIL_STOP, since) || dao.countNeedingAttention(since) >= PROBLEMS_UNTIL_STOP
        if (!hasTooMany) return
        logger.warn("Automatic downloads stop because several failed or need attention, until somebody continues them")
        dao.stop(clock.now())
        changeFlow.tryEmit(Unit)
    }

    /** Without a pause that is over. */
    suspend fun find(): AutomationStateRow {
        val state = dao.find()
        val isOver = state.resumeAt?.let { it <= clock.now() } == true
        return if (isOver) state.copy(pausedAt = null, resumeAt = null, pausedBy = null) else state
    }

    /** One of [GENERAL_OBSTACLES], or null when releases are at least suggested. What was requested is downloaded in every mode. */
    suspend fun findGeneralObstacle(): StartObstacle? {
        val state = find()
        return if (state.mode == AutomationMode.OFF && !hasRequested()) StartObstacle.OFF else state.findStop()
    }

    private suspend fun hasRequested(): Boolean = dao.findRequestedVersions().isNotEmpty()

    /** The only versions that something is looked for, null when it's for all of them. */
    suspend fun findOnlyVersions(): Set<WantedVersionId>? = if (find().mode == AutomationMode.OFF) dao.findRequestedVersions() else null

    /** What also counts for requests. */
    private fun AutomationStateRow.findStop(): StartObstacle? =
        when {
            pausedAt != null -> StartObstacle.PAUSED
            stoppedAt != null -> StartObstacle.STOPPED
            clockCheck.isWrong -> StartObstacle.CLOCK_WRONG
            else -> null
        }

    override suspend fun findObstacle(
        version: WantedVersionRow,
        item: WantedItemRow?,
    ): StartObstacle? = openRound().find(version, item)

    /** For looking at many movies and episodes one after the other, and not for longer than that. */
    suspend fun openRound(): ObstacleRound {
        val state = find()
        val stop = state.findStop()
        val needsSpecials = stop == null && (state.mode != AutomationMode.OFF || hasRequested())
        return ObstacleRound(state.mode, stop, if (needsSpecials) dao.findSpecials() else emptySet())
    }

    class ObstacleRound internal constructor(
        private val mode: AutomationMode,
        private val stop: StartObstacle?,
        private val specials: Set<MetadataId>,
    ) {
        /** The same as [AutomationGate.findObstacle]. */
        fun find(
            version: WantedVersionRow,
            item: WantedItemRow?,
        ): StartObstacle? {
            val isRequested = item?.isRequested == true
            return when {
                mode == AutomationMode.OFF && !isRequested -> StartObstacle.OFF

                stop != null -> stop

                !isWanted(version, item) -> StartObstacle.NOT_MONITORED

                version.managedBy != null -> StartObstacle.MANAGED_ELSEWHERE

                // Nobody knows whether a person has cancelled it before when there is no item.
                item == null || item.suggestsBecause != null -> StartObstacle.SUGGESTS_ONLY

                mode != AutomationMode.ON && !isRequested -> StartObstacle.SUGGESTS_ONLY

                // Every site has other numbers for them.
                item.metadataId in specials -> StartObstacle.SUGGESTS_ONLY

                else -> null
            }
        }
    }

    /** @param includesMissing see [AutomationStateDao.turnOn], only used for [AutomationMode.ON]. */
    suspend fun setMode(
        mode: AutomationMode,
        includesMissing: Boolean,
    ) {
        if (mode == AutomationMode.ON) {
            // A movie or episode that nobody has looked at yet would seem to be a new one.
            if (dao.find().mode != AutomationMode.ON) items.repair()
            dao.turnOn(includesMissing, clock.now())
        } else {
            dao.setMode(mode)
        }
        changeFlow.tryEmit(Unit)
    }

    /** Starts nothing new, what is loading goes on. @param resumeAt null until somebody resumes it. */
    suspend fun pause(
        resumeAt: Instant?,
        userId: UserId?,
    ) {
        dao.pause(clock.now(), resumeAt, userId)
        changeFlow.tryEmit(Unit)
    }

    /** Also goes on after too many failures. */
    suspend fun resume() {
        dao.resume(continuedAt = clock.now())
        changeFlow.tryEmit(Unit)
    }
}
