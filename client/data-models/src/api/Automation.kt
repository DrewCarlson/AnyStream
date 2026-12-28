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

import anystream.models.AutomationMode
import anystream.models.AutomationModeSerializer
import anystream.models.StartObstacle
import anystream.models.StartObstacleSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** What the server downloads by itself, and what keeps it from doing so. */
@Poko
@Serializable
class AutomationInfo(
    @Serializable(AutomationModeSerializer::class)
    val mode: AutomationMode?,
    /** Null while it isn't paused. */
    val pausedAt: Instant? = null,
    /** When it goes on by itself, null until somebody resumes it. */
    val resumeAt: Instant? = null,
    /** Null for a pause of another user that this one can't see. */
    val pausedBy: String? = null,
    /** Set after too many failures, until a person continues. */
    val stoppedAt: Instant? = null,
    /** What stops all titles at the moment, null when nothing does. */
    @Serializable(StartObstacleSerializer::class)
    val obstacle: StartObstacle? = null,
    /** False when no site is on that can be searched. */
    val hasProviders: Boolean = true,
    /** False when no download client is on. */
    val hasClients: Boolean = true,
    /** The folders of libraries whose disks don't have enough space. */
    val fullFolders: List<String> = emptyList(),
    val lastDay: AutomationCounts = AutomationCounts(),
)

/** What happened in the last 24 hours, without what people did. */
@Poko
@Serializable
class AutomationCounts(
    val searches: Int = 0,
    val suggestions: Int = 0,
    val downloads: Int = 0,
    val imports: Int = 0,
    val failures: Int = 0,
)

@Poko
@Serializable
class UpdateAutomationBody(
    @Serializable(AutomationModeSerializer::class)
    val mode: AutomationMode?,
    /** Whether titles that are missing already are downloaded too. Only used when it's turned on. */
    val includesMissing: Boolean = false,
)

/** What turning it on would mean. */
@Poko
@Serializable
class AutomationPreview(
    /** Monitored titles that are available and have no file. */
    val missingCount: Int = 0,
    /** Of what is missing, estimated by the quality profiles. */
    val missingBytes: Long = 0,
    /** On the disks that they would go to, null when it isn't known. */
    val freeBytes: Long? = null,
    /** Monitored titles whose file could be replaced by a better one. */
    val upgradeCount: Int = 0,
    /** Of the movies or shows that [missingCount] is about. */
    val missingTitleCount: Int = 0,
)

@Poko
@Serializable
class PauseAutomationBody(
    /** Null until somebody resumes it. */
    val resumeAt: Instant? = null,
)
