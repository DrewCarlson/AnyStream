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
package anystream.commands

import anystream.models.LifecycleState
import kotlinx.serialization.Serializable

/**
 * Reason a command was rejected by the command coordinator.
 */
@Serializable
sealed interface RejectionReason {
    @Serializable
    data object UnsupportedMediaKind : RejectionReason

    @Serializable
    data object TargetNotFound : RejectionReason

    @Serializable
    data class ConflictsWithRunningJob(
        val runningJobId: JobId,
    ) : RejectionReason

    @Serializable
    data class InvalidTransition(
        val state: LifecycleState,
    ) : RejectionReason
}

/**
 * Result of submitting a `LibraryCommand` to the coordinator.
 */
@Serializable
sealed interface CommandAcceptance {
    @Serializable
    data class Accepted(
        val jobId: JobId,
    ) : CommandAcceptance

    @Serializable
    data class Replaced(
        val jobId: JobId,
        val supersededJobId: JobId,
    ) : CommandAcceptance

    @Serializable
    data class Coalesced(
        val jobId: JobId,
    ) : CommandAcceptance

    @Serializable
    data class Rejected(
        val reason: RejectionReason,
    ) : CommandAcceptance
}
