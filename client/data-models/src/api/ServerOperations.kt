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

import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

enum class BackupReason {
    MANUAL,
    SCHEDULED,
    BEFORE_UPDATE,
    BEFORE_RESTORE,
}

internal object BackupReasonSerializer : TolerantEnumSerializer<BackupReason>(BackupReason.entries)

@Poko
@Serializable
class DatabaseBackup(
    /** The name of the file, which identifies it. */
    val name: String,
    val createdAt: Instant,
    val sizeBytes: Long,
    /** Null for files that somebody else put into the folder. */
    @Serializable(BackupReasonSerializer::class)
    val reason: BackupReason?,
)

@Poko
@Serializable
class BackupsResponse(
    /** The newest first. */
    val backups: List<DatabaseBackup>,
    /** Where the server keeps them. */
    val folder: String,
    /** The backup that replaces the database when the server starts again. */
    val preparedRestore: String? = null,
    val lastRestore: RestoreResult? = null,
)

/** What happened to the prepared backup when the server started. */
@Poko
@Serializable
class RestoreResult(
    /** Why the server kept its database, null when it was replaced. */
    val problem: String? = null,
)

@Poko
@Serializable
class ServerTask(
    val id: String,
    val name: String,
    val description: String,
    val isRunning: Boolean,
    /** Whether a user can start it. */
    val canStart: Boolean,
    /** What it does at the moment. */
    val detail: String? = null,
    /** Since the server started, like the values below. */
    val lastStartedAt: Instant? = null,
    val lastDuration: Duration? = null,
    /** Why it failed the last time. */
    val problem: String? = null,
    val nextStartAt: Instant? = null,
)

enum class HealthStatus {
    OK,
    WARNING,
    ERROR,
}

internal object HealthStatusSerializer : TolerantEnumSerializer<HealthStatus>(HealthStatus.entries)

@Poko
@Serializable
class HealthCheck(
    val name: String,
    @Serializable(HealthStatusSerializer::class)
    val status: HealthStatus?,
    val message: String,
) {
    companion object {
        /** The name of the check for settings that wait for a restart. */
        const val RESTART = "Restart"
    }
}

@Poko
@Serializable
class ServerLogEntry(
    /** Rises with every entry, also when the server starts again. */
    val id: Long,
    val timestamp: Instant,
    val level: String,
    val logger: String,
    val message: String,
    val stackTrace: String? = null,
)
