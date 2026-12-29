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
package anystream.service.requests

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.areLimited
import anystream.db.AutomationStateDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.RequestIssue
import anystream.models.RequestPurpose
import anystream.models.StartObstacle
import anystream.models.WantedVersionRow
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem
import kotlin.time.Clock

private const val GB = 1_000_000_000L

/** Finds out why the server doesn't go on with a request. */
@SingleIn(ServerScope::class)
@Inject
class RequestIssues(
    private val automation: AutomationState,
    private val automationDao: AutomationStateDao,
    private val clients: DownloadClients,
    private val providers: ReleaseProviders,
    private val space: SpaceCheck,
    private val settingsDao: SettingsDao,
    private val importDao: LibraryImportDao,
    private val libraryDao: LibraryDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val files: LibraryFiles,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    /** For looking at many requests one after the other, and not for longer than that. */
    internal suspend fun openRound(): RequestConditions {
        val sites = providers.findEnabled(RequestPurpose.PLANNED)
        return RequestConditions(
            general = findGeneral(),
            hasClient = clients.findEnabled().isNotEmpty(),
            hasSites = sites.isNotEmpty(),
            areSitesLimited = sites.areLimited(clock.now()),
            isFull = automationDao.countActive() >= settingsDao.get(ServerSettings.AutomaticDownloadsAtOnce),
        )
    }

    private suspend fun findGeneral(): RequestIssue? {
        val state = automation.find()
        return when {
            state.pausedAt != null -> RequestIssue.DOWNLOADS_PAUSED
            state.stoppedAt != null -> RequestIssue.DOWNLOADS_STOPPED
            automation.findGeneralObstacle() == StartObstacle.CLOCK_WRONG -> RequestIssue.CLOCK_WRONG
            else -> null
        }
    }

    internal suspend fun find(
        situation: RequestSituation,
        conditions: RequestConditions,
    ): RequestIssue? {
        val version = situation.version
        val place = if (situation.isWaitingForServer && version != null && conditions.general == null) {
            findPlace(version, situation.missing.map { it.id })
        } else {
            null
        }
        return situation.findIssue(conditions, place)
    }

    private suspend fun findPlace(
        version: WantedVersionRow,
        missing: List<MetadataId>,
    ): RequestPlace {
        val disk = space.find(version)
        val kept = settingsDao.get(ServerSettings.KeptFreeSpace) * GB
        return RequestPlace(
            isConnected = (disk != null || isConnected(version.libraryId)) && !hasUnseenFile(version, missing),
            isSetUp = importDao.find(version.libraryId) != null,
            hasRoom = disk?.let { it.freeBytes - it.reservedBytes > kept },
        )
    }

    private suspend fun isConnected(libraryId: LibraryId): Boolean =
        libraryDao.fetchLibraryRootDirectories(libraryId).any { files.isConnected(fs.getPath(it.filePath)) }

    /** A file on a disk that is away isn't downloaded again. */
    private suspend fun hasUnseenFile(
        version: WantedVersionRow,
        missing: List<MetadataId>,
    ): Boolean =
        releaseDao.findMissingVideos(version.libraryId, missing).any { link ->
            link.filePath?.let { !files.isConnected(fs.getPath(it)) } == true
        }
}
