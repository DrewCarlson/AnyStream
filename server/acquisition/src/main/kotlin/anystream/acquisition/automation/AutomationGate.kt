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

import anystream.models.StartObstacle
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow

/** Has to be asked right before the server downloads something that nobody has chosen. */
interface AutomationGate {
    /**
     * Null when the server may start something for the title by itself.
     *
     * @param item null when nothing is known about the title yet.
     */
    suspend fun findObstacle(
        version: WantedVersionRow,
        item: WantedItemRow?,
    ): StartObstacle?
}
