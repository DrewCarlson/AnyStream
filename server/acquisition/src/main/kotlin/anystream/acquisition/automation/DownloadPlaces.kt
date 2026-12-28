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
package anystream.acquisition.automation

import anystream.acquisition.wanted.NEW_FOR
import anystream.db.AutomationStateDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

private const val OLD_STARTS_PER_HOUR = 2

/** How many downloads the server may start by itself. Those that a person has picked don't count. */
@SingleIn(ServerScope::class)
@Inject
class DownloadPlaces(
    private val automationDao: AutomationStateDao,
    private val settingsDao: SettingsDao,
    private val clock: Clock,
) {
    private val lock = Mutex()

    /** For downloads that are about to start. A site can take long to answer, and others must not wait for it. */
    private var reserved = 0
    private var reservedForOld = 0

    /** @param isOld whether it's for a movie that came out long ago or for a better file, which only a few start for in an hour. */
    suspend fun isFree(isOld: Boolean): Boolean = lock.withLock { hasPlace(isOld) }

    /**
     * Keeps a place for the download that the [action] starts, so that two of them never take the last one.
     *
     * @return null without calling the [action] when there is none.
     */
    suspend fun <T : Any> withPlace(
        isOld: Boolean,
        action: suspend () -> T,
    ): T? {
        if (!lock.withLock { hasPlace(isOld).also { if (it) reserve(isOld, 1) } }) return null
        return try {
            action()
        } finally {
            withContext(NonCancellable) { lock.withLock { reserve(isOld, -1) } }
        }
    }

    private fun reserve(
        isOld: Boolean,
        count: Int,
    ) {
        reserved += count
        if (isOld) reservedForOld += count
    }

    private suspend fun hasPlace(isOld: Boolean): Boolean {
        val now = clock.now()
        if (automationDao.countActive() + reserved >= settingsDao.get(ServerSettings.AutomaticDownloadsAtOnce)) return false
        if (!isOld) return true
        val started = automationDao.countOldStarts(since = now - 1.hours, until = now, oldBefore = now - NEW_FOR)
        return started + reservedForOld < OLD_STARTS_PER_HOUR
    }
}
