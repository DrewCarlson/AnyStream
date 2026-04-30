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
package anystream.library.policy

import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.di.ServerScope
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobState
import anystream.models.Stage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Outcome of consulting [PolicyResolver] for an incoming command. Mirrors
 * plan §2.4's overlap matrix at the application boundary.
 */
sealed interface PolicyOutcome {
    /** Nothing live overlaps; the coordinator can enqueue a new row. */
    data object ProceedAsNew : PolicyOutcome

    /** An equivalent or broader live job already exists; reuse it. */
    data class Coalesce(
        val existingJobId: JobId,
    ) : PolicyOutcome

    /** A narrower live job exists; cancel it and enqueue the new (broader) one. */
    data class Replace(
        val existingJobId: JobId,
    ) : PolicyOutcome

    /** Reject the command outright with [reason]. */
    data class Reject(
        val reason: RejectionReason,
    ) : PolicyOutcome

    /**
     * Enqueue the new command but link it to [parentJobId] so the worker
     * pool waits until the parent completes before claiming it.
     */
    data class Hold(
        val parentJobId: JobId,
    ) : PolicyOutcome

    /** Cancel each [descendantJobIds] then enqueue the new command. */
    data class CancelDescendantsThenRun(
        val descendantJobIds: List<JobId>,
    ) : PolicyOutcome
}

/**
 * Step 5: data-driven conflict resolver.
 *
 * 1. Find every live (`PENDING` or `RUNNING`) job whose `target_path` is
 *    equal to, an ancestor of, or a descendant of the incoming command's
 *    target path.
 * 2. For each candidate, look up the matching `command_policy` row and pick
 *    the highest-priority hit.
 * 3. Translate the winning policy into a typed [PolicyOutcome] the
 *    coordinator can act on.
 *
 * Returns [PolicyOutcome.ProceedAsNew] when no rule fires.
 */
@SingleIn(ServerScope::class)
@Inject
open class PolicyResolver(
    private val jobDao: JobDao,
    private val policyDao: CommandPolicyDao,
) {
    open suspend fun resolve(
        command: LibraryCommand,
        target: CommandTarget,
        targetPath: String,
        plannedStage: Stage,
    ): PolicyOutcome {
        val incomingCommand = command::class.simpleName ?: return PolicyOutcome.ProceedAsNew

        val candidates = findLiveOverlappingJobs(targetPath)
        if (candidates.isEmpty()) return PolicyOutcome.ProceedAsNew

        // Walk relation tiers in declared evaluation order. For each relation
        // tier we look for the highest-priority rule across the matching live
        // jobs. The first relation that produces a rule wins.
        data class Hit(
            val rule: PolicyRow,
            val job: JobRow,
        )

        val hits = mutableListOf<Hit>()
        for ((job, relation) in candidates) {
            val rules = policyDao.findRules(incomingCommand, job.stage, relation)
            for (rule in rules) {
                hits += Hit(rule, job)
            }
        }
        if (hits.isEmpty()) return PolicyOutcome.ProceedAsNew

        val winner = hits.maxByOrNull { it.rule.priority }!!

        return when (winner.rule.policy) {
            Policy.COALESCE -> {
                PolicyOutcome.Coalesce(winner.job.id)
            }

            Policy.REPLACE -> {
                PolicyOutcome.Replace(winner.job.id)
            }

            Policy.REJECT -> {
                PolicyOutcome.Reject(
                    RejectionReason.ConflictsWithRunningJob(winner.job.id),
                )
            }

            Policy.HOLD -> {
                PolicyOutcome.Hold(winner.job.id)
            }

            Policy.CANCEL_DESCENDANTS_THEN_RUN -> {
                val descendants = candidates
                    .filter { (_, rel) ->
                        rel == Relation.DESCENDANT_TARGET || rel == Relation.SAME_TARGET
                    }.map { it.first.id }
                    .ifEmpty { listOf(winner.job.id) }
                PolicyOutcome.CancelDescendantsThenRun(descendants)
            }
        }
    }

    /**
     * Collect every live job (`PENDING` or `RUNNING`) whose target path
     * overlaps [targetPath], paired with the relation between the new
     * command's target and the existing job's target.
     */
    private suspend fun findLiveOverlappingJobs(targetPath: String): List<Pair<JobRow, Relation>> {
        val live = setOf(JobState.PENDING, JobState.RUNNING)
        val out = mutableListOf<Pair<JobRow, Relation>>()

        // SAME_TARGET + DESCENDANT_TARGET (existing.target_path startsWith targetPath).
        // listByPathPrefix matches `target_path = X` OR `target_path LIKE X || '/%'`.
        for (row in jobDao.listByPathPrefix(targetPath, stage = null, states = live)) {
            val relation = when {
                row.targetPath == targetPath -> Relation.SAME_TARGET
                row.targetPath.startsWith("$targetPath/") -> Relation.DESCENDANT_TARGET
                else -> continue
            }
            out += row to relation
        }

        // ANCESTOR_TARGET (existing.target_path is a prefix of targetPath).
        // Walk each ancestor segment and look for live jobs at exactly that path.
        for (ancestorPath in ancestorsOf(targetPath)) {
            val ancestors = jobDao
                .listByPathPrefix(ancestorPath, stage = null, states = live)
                .filter { it.targetPath == ancestorPath }
            for (row in ancestors) {
                out += row to Relation.ANCESTOR_TARGET
            }
        }

        return out
    }

    /**
     * `/lib_a/dir_b/dir_c` → ["/lib_a", "/lib_a/dir_b"]. Excludes the path
     * itself (that's SAME_TARGET) and the empty / single-slash root.
     */
    private fun ancestorsOf(path: String): List<String> {
        if (!path.startsWith("/")) return emptyList()
        val segments = path.removePrefix("/").split('/').filter { it.isNotEmpty() }
        if (segments.size <= 1) return emptyList()
        val out = mutableListOf<String>()
        val acc = StringBuilder()
        for (i in 0 until segments.size - 1) {
            acc.append('/').append(segments[i])
            out += acc.toString()
        }
        return out
    }
}
