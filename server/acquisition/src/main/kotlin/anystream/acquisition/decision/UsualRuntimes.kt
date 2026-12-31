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
package anystream.acquisition.decision

import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.models.MetadataId
import kotlin.time.Duration

/** How long movies and episodes are, to notice files that most likely are another edition. */
internal class UsualRuntimes(
    private val runtimes: Map<MetadataId, Duration?>,
) {
    /** Of a file with all of these together, null when it isn't known for one of them. */
    fun find(ids: Collection<MetadataId>): Duration? =
        ids
            .map { runtimes[it] ?: return null }
            .takeIf { it.isNotEmpty() }
            ?.fold(Duration.ZERO, Duration::plus)
}

/** Some providers say 0 when they don't know it. */
internal fun firstRuntimeOf(runtimes: List<Duration?>): Duration? = runtimes.firstOrNull { it != null && it.isPositive() }

/** Only of the [titles] whose own files are replaced, as nothing else needs them. */
internal suspend fun WantedTitleDao.findUsualRuntimes(titles: Collection<WantedTitle>): UsualRuntimes =
    UsualRuntimes(findRuntimes(titles.map { it.title }.filter { it.ownFilesSince != null }.map { it.metadataId }))
