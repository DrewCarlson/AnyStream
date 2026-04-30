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

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Lifecycle progress event emitted at worker boundaries.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.3. The
 * variants carrying a [WorkerOutcome.Failure] inherit its serialization
 * caveats around throwables.
 */
sealed interface LifecycleEvent {
    val mediaLinkId: MediaLinkId

    @Serializable
    data class Discovered(
        override val mediaLinkId: MediaLinkId,
    ) : LifecycleEvent

    @Serializable
    data class Identified(
        override val mediaLinkId: MediaLinkId,
        val metadataId: MetadataId,
    ) : LifecycleEvent

    @Serializable
    data class IdentifyFailed(
        override val mediaLinkId: MediaLinkId,
        val failure: WorkerOutcome.Failure,
    ) : LifecycleEvent

    @Serializable
    data class Analyzed(
        override val mediaLinkId: MediaLinkId,
    ) : LifecycleEvent

    @Serializable
    data class Enriched(
        override val mediaLinkId: MediaLinkId,
    ) : LifecycleEvent

    @Serializable
    data class Refreshed(
        override val mediaLinkId: MediaLinkId,
    ) : LifecycleEvent

    @Serializable
    data class FailedAtStage(
        override val mediaLinkId: MediaLinkId,
        val stage: Stage,
        val failure: WorkerOutcome.Failure,
    ) : LifecycleEvent
}
