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
class NoOpPolicyResolver :
    PolicyResolver(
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
