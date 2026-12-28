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
package anystream.service.acquisition

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.Requester
import anystream.db.AutomationStateDao
import anystream.db.SettingsDao
import anystream.db.UserDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.RequestPurpose
import anystream.models.UserId
import anystream.models.api.AutomationInfo
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val GB = 1_000_000_000L

/** What people see of the automatic downloads. */
@SingleIn(ServerScope::class)
@Inject
class AutomationOverview(
    private val automation: AutomationState,
    private val automationDao: AutomationStateDao,
    private val providers: ReleaseProviders,
    private val clients: DownloadClients,
    private val wantedDao: WantedTitleDao,
    private val space: SpaceCheck,
    private val settings: SettingsDao,
    private val userDao: UserDao,
    private val clock: Clock,
) {
    suspend fun describe(requester: Requester): AutomationInfo {
        val state = automation.find()
        return AutomationInfo(
            mode = state.mode,
            pausedAt = state.pausedAt,
            resumeAt = state.resumeAt,
            pausedBy = state.pausedBy?.let { findName(it, requester.userId) },
            stoppedAt = state.stoppedAt,
            obstacle = automation.findGeneralObstacle(),
            hasProviders = providers.findEnabled(RequestPurpose.FEED).isNotEmpty(),
            hasClients = clients.findEnabled().isNotEmpty(),
            fullFolders = findFullFolders(requester.access),
            lastDay = automationDao.count(requester.access, since = clock.now() - 1.days),
        )
    }

    /** Names of others are only for administrators. */
    private suspend fun findName(
        id: UserId,
        viewerId: UserId?,
    ): String? {
        val isVisible = id == viewerId || viewerId?.let { Permission.Global in userDao.fetchPermissions(it) } == true
        return if (isVisible) userDao.fetchUser(id)?.displayName else null
    }

    private suspend fun findFullFolders(access: ContentAccess): List<String> {
        val kept = (settings.get(ServerSettings.KeptFreeSpace) * GB).toLong()
        return wantedDao
            .findAllWanted(access)
            .flatMap { it.versions }
            .filter { it.isMonitored == true && it.managedBy == null }
            // All titles of a folder are on the same disk, except those with a folder that is a mount of its own.
            .distinctBy { it.libraryId to it.directoryId }
            .mapNotNull { space.find(it) }
            .filter { it.freeBytes - it.reservedBytes < kept }
            .map { it.folder }
            .distinct()
            .sorted()
    }
}
