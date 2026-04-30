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

import anystream.db.tables.references.COMMAND_POLICY
import anystream.di.ServerScope
import anystream.models.Stage
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.future.await
import org.jooq.DSLContext

/**
 * One row from the seeded `command_policy` table; the data-driven
 * representation of plan §2.4's overlap matrix.
 */
data class PolicyRow(
    val incomingCommand: String,
    val runningStage: Stage,
    val runningRelation: Relation,
    val policy: Policy,
    val priority: Int,
)

/**
 * Spatial relationship between an incoming command's target and an existing
 * live job's target. Matches the `running_relation` CHECK in V2.
 */
enum class Relation {
    SAME_TARGET,
    ANCESTOR_TARGET,
    DESCENDANT_TARGET,
    SAME_SCOPE,
}

/**
 * Policy that applies when the matrix matches. Matches the `policy` CHECK in V2.
 */
enum class Policy {
    COALESCE,
    REPLACE,
    REJECT,
    HOLD,
    CANCEL_DESCENDANTS_THEN_RUN,
}

/**
 * Read-side contract for the `command_policy` table. Step 5 is read-only;
 * the table is seeded by V2 migration.
 */
interface CommandPolicyDao {
    suspend fun findRules(
        incomingCommand: String,
        runningStage: Stage,
        runningRelation: Relation,
    ): List<PolicyRow>
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<CommandPolicyDao>(),
)
@Inject
class SqliteCommandPolicyDao(
    private val db: DSLContext,
) : CommandPolicyDao {
    override suspend fun findRules(
        incomingCommand: String,
        runningStage: Stage,
        runningRelation: Relation,
    ): List<PolicyRow> {
        return db
            .selectFrom(COMMAND_POLICY)
            .where(COMMAND_POLICY.INCOMING_COMMAND.eq(incomingCommand))
            .and(COMMAND_POLICY.RUNNING_STAGE.eq(runningStage.name))
            .and(COMMAND_POLICY.RUNNING_RELATION.eq(runningRelation.name))
            .orderBy(COMMAND_POLICY.PRIORITY.desc())
            .fetchAsync()
            .await()
            .mapNotNull { rec ->
                PolicyRow(
                    incomingCommand = rec.incomingCommand,
                    runningStage = runCatching { Stage.valueOf(rec.runningStage) }
                        .getOrNull() ?: return@mapNotNull null,
                    runningRelation = runCatching { Relation.valueOf(rec.runningRelation) }
                        .getOrNull() ?: return@mapNotNull null,
                    policy = runCatching { Policy.valueOf(rec.policy) }.getOrNull() ?: return@mapNotNull null,
                    priority = rec.priority ?: 100,
                )
            }
    }
}
