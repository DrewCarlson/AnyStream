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
package anystream.library

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.di.ServerScope
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.DEFAULT_JOB_PRIORITY
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobScope
import anystream.library.jobs.JobScopeResolver
import anystream.library.jobs.JobState
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.LOOKUP_JOB_PRIORITY
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.library.policy.PolicyOutcome
import anystream.library.policy.PolicyResolver
import anystream.models.LibraryTarget
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thin layer between routes/coordinators and the persistent job queue.
 * Incoming commands are resolved by [PolicyResolver] against live jobs and
 * either accepted, coalesced into an existing job, replace a narrower one,
 * rejected, held under a parent, or trigger descendant cancellation.
 */
@SingleIn(ServerScope::class)
@Inject
class CommandCoordinator(
    private val jobDao: JobDao,
    private val policyResolver: PolicyResolver,
    private val scopeResolver: JobScopeResolver,
) {
    // Resolve+enqueue is a check-then-act pair against the DB. An in-process
    // mutex serializes concurrent callers so the second one sees the first's
    // PENDING row and coalesces. Sufficient while all writers share a JVM;
    // for multi-process writers, move to a SQL-level partial unique index on
    // (stage, target_id) WHERE state IN ('PENDING','RUNNING').
    private val submitLock = Mutex()

    /**
     * Resolve [command] against in-flight work and return the resulting
     * [CommandAcceptance].
     *
     * @param rootJobId Scan-grouping id inherited from the calling worker.
     *  Pass the worker's `rootJobIdForChildren` so any new job submitted
     *  by this command lands under the same Scan in the Activity view.
     *  Top-level callers (e.g. HTTP routes) leave this null and the new
     *  job self-roots.
     * @param isCurrent Whether a refresh of metadata has to load the latest state.
     */
    suspend fun submit(
        command: LibraryCommand,
        rootJobId: JobId? = null,
        scopeOverride: JobScope? = null,
        trigger: JobTrigger = JobTrigger.AUTO,
        cause: RunCause = if (trigger == JobTrigger.MANUAL) RunCause.USER else RunCause.SYSTEM,
        requestedBy: UserId? = null,
        isCurrent: Boolean = false,
    ): CommandAcceptance =
        submitLock.withLock {
            val stage = stageFor(command)
            val target = targetFor(command)
            val path = jobDao.lookupTargetPath(target)
                ?: return@withLock CommandAcceptance.Rejected(RejectionReason.TargetNotFound)
            val scope = scopeOverride ?: scopeResolver.resolve(target)
                ?: return@withLock CommandAcceptance.Rejected(RejectionReason.TargetNotFound)

            val outcome = policyResolver.resolve(command, target, path, stage).let {
                if (isCurrent && it is PolicyOutcome.Coalesce) findCurrentRefresh(path) else it
            }
            val now = System.currentTimeMillis()
            val file = (command as? LibraryCommand.IdentifyTarget)?.target as? LibraryTarget.MediaLink
            val payload = file?.let { jobDao.findRetryPayloads(listOf(it.id))[it.id] } ?: payloadFor(command, isCurrent)
            val priority = priorityFor(command, trigger)

            when (outcome) {
                is PolicyOutcome.ProceedAsNew -> {
                    val jobId = jobDao.enqueue(
                        buildRow(
                            stage,
                            target,
                            path,
                            scope,
                            Origin(trigger, cause, requestedBy),
                            now,
                            parentJobId = null,
                            rootJobId = rootJobId,
                            payload = payload,
                            priority = priority,
                        ),
                    )
                    CommandAcceptance.Accepted(jobId)
                }

                is PolicyOutcome.Coalesce -> {
                    CommandAcceptance.Coalesced(outcome.existingJobId)
                }

                is PolicyOutcome.Replace -> {
                    jobDao.cancel(outcome.existingJobId, now)
                    jobDao.markShouldCancel(outcome.existingJobId, now)
                    val jobId = jobDao.enqueue(
                        buildRow(
                            stage,
                            target,
                            path,
                            scope,
                            Origin(trigger, cause, requestedBy),
                            now,
                            parentJobId = null,
                            rootJobId = rootJobId,
                            payload = payload,
                            priority = priority,
                        ),
                    )
                    CommandAcceptance.Replaced(jobId = jobId, supersededJobId = outcome.existingJobId)
                }

                is PolicyOutcome.Reject -> {
                    CommandAcceptance.Rejected(outcome.reason)
                }

                is PolicyOutcome.Hold -> {
                    val jobId = jobDao.enqueue(
                        buildRow(
                            stage,
                            target,
                            path,
                            scope,
                            Origin(trigger, cause, requestedBy),
                            now,
                            parentJobId = outcome.parentJobId,
                            rootJobId = rootJobId,
                            payload = payload,
                            priority = priority,
                        ),
                    )
                    CommandAcceptance.Accepted(jobId)
                }

                is PolicyOutcome.CancelDescendantsThenRun -> {
                    outcome.descendantJobIds.forEach { id ->
                        jobDao.cancel(id, now)
                        jobDao.markShouldCancel(id, now)
                    }
                    val jobId = jobDao.enqueue(
                        buildRow(
                            stage,
                            target,
                            path,
                            scope,
                            Origin(trigger, cause, requestedBy),
                            now,
                            parentJobId = null,
                            rootJobId = rootJobId,
                            payload = payload,
                            priority = priority,
                        ),
                    )
                    CommandAcceptance.Accepted(jobId)
                }
            }
        }

    /** Another refresh can get an older copy from the provider, so only one that looks for changes as well is enough. */
    private suspend fun findCurrentRefresh(path: String): PolicyOutcome =
        jobDao
            .listByPathPrefix(path, Stage.REFRESH_METADATA, setOf(JobState.PENDING, JobState.RUNNING))
            .find { it.targetPath == path && it.payload.decodeJobPayload<JobPayload.RefreshMetadata>()?.isCurrent == true }
            ?.let { PolicyOutcome.Coalesce(it.id) }
            ?: PolicyOutcome.ProceedAsNew

    private fun buildRow(
        stage: Stage,
        target: CommandTarget,
        path: String,
        scope: JobScope,
        origin: Origin,
        now: Long,
        parentJobId: JobId?,
        rootJobId: JobId? = null,
        payload: String? = null,
        priority: Int,
    ): NewJobRow =
        NewJobRow(
            stage = stage,
            targetKind = target.kind,
            targetId = target.id,
            targetPath = path,
            libraryId = scope.libraryId,
            directoryId = scope.directoryId,
            trigger = origin.trigger,
            cause = origin.cause,
            requestedBy = origin.requestedBy,
            parentJobId = parentJobId,
            rootJobId = rootJobId,
            nextAttemptAt = now,
            payload = payload,
            priority = priority,
        )

    private data class Origin(
        val trigger: JobTrigger,
        val cause: RunCause,
        val requestedBy: UserId?,
    )

    /** Scheduled lookups of books and music are many and slow, so everything else comes first. */
    private fun priorityFor(
        command: LibraryCommand,
        trigger: JobTrigger,
    ): Int {
        val isLookup = trigger == JobTrigger.AUTO && command is LibraryCommand.RefreshMetadata && command.target is MetadataTarget.Book
        return if (isLookup) LOOKUP_JOB_PRIORITY else DEFAULT_JOB_PRIORITY
    }

    private fun payloadFor(
        command: LibraryCommand,
        isCurrent: Boolean,
    ): String? =
        when (command) {
            is LibraryCommand.RematchMediaLink -> JobPayload.ManualMatch(command.remoteId, command.episodeIds).encode()
            is LibraryCommand.RefreshMetadata -> JobPayload.RefreshMetadata(command.depth, isCurrent = isCurrent).encode()
            is LibraryCommand.RefetchImages -> JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY, refetchImages = true).encode()
            is LibraryCommand.AddLibraryRoot -> JobPayload.AddLibraryRoot(command.path).encode()
            is LibraryCommand.RemoveLibraryRoot -> JobPayload.RemoveLibraryRoot.encode()
            else -> null
        }

    companion object {
        /**
         * Static stage selection per command variant. Externalised so tests
         * can assert the mapping without going through the queue.
         */
        fun stageFor(command: LibraryCommand): Stage =
            when (command) {
                is LibraryCommand.AddLibraryRoot -> Stage.DISCOVER

                is LibraryCommand.RemoveLibraryRoot -> Stage.DISCOVER

                is LibraryCommand.RescanDirectory -> Stage.DISCOVER

                is LibraryCommand.CancelDirectory -> Stage.DISCOVER

                is LibraryCommand.IdentifyTarget -> Stage.IDENTIFY

                is LibraryCommand.RematchMediaLink -> Stage.IDENTIFY

                is LibraryCommand.RefreshMetadata -> Stage.REFRESH_METADATA

                // The provider has to be asked for the addresses of the images first.
                is LibraryCommand.RefetchImages -> Stage.REFRESH_METADATA
            }

        /**
         * Map a [LibraryCommand] to the [CommandTarget] the queue keys on.
         */
        fun targetFor(command: LibraryCommand): CommandTarget =
            when (command) {
                is LibraryCommand.AddLibraryRoot -> CommandTarget.Library(command.libraryId, command.path)
                is LibraryCommand.RemoveLibraryRoot -> CommandTarget.Directory(command.directoryId)
                is LibraryCommand.RescanDirectory -> CommandTarget.Directory(command.directoryId)
                is LibraryCommand.CancelDirectory -> CommandTarget.Directory(command.directoryId)
                is LibraryCommand.IdentifyTarget -> targetFor(command.target)
                is LibraryCommand.RematchMediaLink -> CommandTarget.MediaLink(command.mediaLinkId)
                is LibraryCommand.RefreshMetadata -> targetFor(command.target)
                is LibraryCommand.RefetchImages -> targetFor(command.target)
            }

        private fun targetFor(target: LibraryTarget): CommandTarget =
            when (target) {
                is LibraryTarget.Library -> CommandTarget.Library(target.id, target.path)
                is LibraryTarget.Directory -> CommandTarget.Directory(target.id)
                is LibraryTarget.MediaLink -> CommandTarget.MediaLink(target.id)
            }

        private fun targetFor(target: MetadataTarget): CommandTarget =
            when (target) {
                is MetadataTarget.Movie -> CommandTarget.Metadata(target.id)
                is MetadataTarget.Show -> CommandTarget.Metadata(target.id)
                is MetadataTarget.Season -> CommandTarget.Metadata(target.id)
                is MetadataTarget.Episode -> CommandTarget.Metadata(target.id)
                is MetadataTarget.Book -> CommandTarget.Metadata(target.id)
            }
    }
}
