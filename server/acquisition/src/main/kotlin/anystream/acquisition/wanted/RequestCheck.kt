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
package anystream.acquisition.wanted

import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.WantedTitleDao
import anystream.db.activeGrant
import anystream.db.findCurrentAccess
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MediaRequestRow
import anystream.models.ReleaseSearchRow
import anystream.models.WantedVersionId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.slf4j.LoggerFactory
import kotlin.time.Clock

/**
 * The last look at requests before something is downloaded for them, as a lot can have changed since somebody has said yes. Has to be
 * asked in [anystream.acquisition.search.ReleaseJudges.decide].
 */
@SingleIn(ServerScope::class)
@Inject
class RequestCheck(
    private val requestDao: MediaRequestDao,
    private val wantedDao: WantedTitleDao,
    private val metadataDao: MetadataDao,
    private val accessDao: UserAccessDao,
    private val userDao: UserDao,
    private val deleted: DeletedRequests,
    private val items: WantedItems,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Takes back what isn't allowed anymore, before the gate is asked about a download of the server: for users who can't have the title
     * by now, and for what was deleted, see [DeletedRequests].
     */
    suspend fun check(versionId: WantedVersionId) {
        val requests = requestDao.findGrants(listOf(versionId))[versionId].orEmpty().filter { it.activeGrant != null }
        if (requests.isNotEmpty()) {
            val libraryId = wantedDao.findVersion(versionId)?.libraryId ?: return
            val lost = requests.filterNot { it.isAllowed(libraryId) }
            if (lost.isNotEmpty()) {
                val suspended = requestDao.suspend(lost.map { it.id!! }, clock.now())
                logger.info("Nothing is downloaded for the requests {}, as their users can't have it anymore", suspended.map { it.id })
                items.refresh(lost.mapNotNull { it.metadataId }.distinct())
            }
        }
        deleted.check(versionId)
    }

    /** Whether somebody who can have it still waits for what a person has chosen. Always when it wasn't for requests. */
    internal suspend fun areWaiting(search: ReleaseSearchRow): Boolean {
        val ids = search.requestIds ?: return true
        return requestDao.findAll(ids).any { !it.state.isFinal && it.isAllowed(search.libraryId) }
    }

    private suspend fun MediaRequestRow.isAllowed(libraryId: LibraryId): Boolean {
        val access = accessDao.findCurrentAccess(userId, userDao) ?: return false
        val minAge = metadataId?.let { metadataDao.find(it) }?.minAge ?: minAge
        return access.allowsLibrary(libraryId) && access.allowsAge(minAge)
    }
}
