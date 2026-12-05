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
package anystream.service.imports

import anystream.db.ImportDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.roundToInt

/** Stores what users rated on another server. */
@SingleIn(ServerScope::class)
@Inject
class RatingImporter(
    private val importDao: ImportDao,
) {
    /**
     * Keeps the ratings that the user already gave in AnyStream.
     *
     * @param ratings up to 10, of movies.
     * @return how many are new, also for a preview, which changes nothing.
     */
    suspend fun save(
        userId: UserId,
        serverId: String,
        ratings: Map<MetadataId, Double>,
        isPreview: Boolean,
    ): Int {
        // Other servers also have half stars and fractions.
        val stars = ratings.mapValues { (_, rating) -> rating.roundToInt().coerceIn(1, PersonalRating.MAX) }
        return importDao.saveRatings(userId, serverId, stars, isPreview)
    }
}
