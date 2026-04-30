package anystream.library

import anystream.commands.LibraryCommand
import anystream.library.jobs.CommandTarget
import anystream.library.policy.CommandPolicyDao
import anystream.library.policy.PolicyOutcome
import anystream.library.policy.PolicyResolver
import anystream.library.policy.PolicyRow
import anystream.library.policy.Relation
import anystream.models.Stage

/**
 * Test double that always returns [PolicyOutcome.ProceedAsNew]. Used by
 * tests that don't exercise the conflict matrix (Step 5 logic lives in
 * PolicyResolverTest / CommandCoordinatorPolicyTest).
 */
class NoOpPolicyResolver : PolicyResolver(
    jobDao = InMemoryJobDao(),
    policyDao = object : CommandPolicyDao {
        override suspend fun findRules(
            incomingCommand: String,
            runningStage: Stage,
            runningRelation: Relation,
        ): List<PolicyRow> = emptyList()
    },
) {
    override suspend fun resolve(
        command: LibraryCommand,
        target: CommandTarget,
        targetPath: String,
        plannedStage: Stage,
    ): PolicyOutcome = PolicyOutcome.ProceedAsNew
}
