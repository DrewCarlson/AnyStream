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
package anystream.models.api

import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Wire mirror of the server-side `JobState` enum. Kept here so the client can
 * deserialize a [JobView] without depending on `library-manager` internals.
 */
@Serializable
enum class JobState {
    PENDING,
    RUNNING,
    FAILED,
    DONE,
    CANCELLED,
}

/**
 * Wire form of `JobRow` used by the run task list. The server-side
 * `JobRow` carries server-only types (e.g. `TargetKind`); the view flattens
 * those to plain strings so cross-module deserialization is trivial.
 */
@Serializable
data class JobView(
    val id: Long,
    val stage: Stage,
    val targetKind: String,
    val targetId: String,
    val targetPath: String,
    /** File name, title or folder path of the target, when it still exists. */
    val targetLabel: String? = null,
    val state: JobState,
    val attemptCount: Int,
    val maxAttempts: Int,
    val lastError: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
    /** Scan grouping id; equals [id] if this job is the root of a scan. */
    val rootJobId: Long?,
)
