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

import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow

/**
 * Whether the server looks for a movie or episode by itself, because somebody monitors it, or because it was requested and has no file.
 * The database has the same rule in `isWantedItem`.
 *
 * @param item null when nobody has looked at it yet.
 */
fun isWanted(
    version: WantedVersionRow,
    item: WantedItemRow?,
): Boolean = isWanted(version, isMonitored = item?.isMonitored != false, isRequested = item?.isRequested == true)

/** The same for many items that are alike. */
internal fun isWanted(
    version: WantedVersionRow,
    isMonitored: Boolean,
    isRequested: Boolean,
): Boolean = isRequested || (version.isMonitored == true && isMonitored)

/** Whether a request lets the server download it. */
val WantedItemRow.isRequested: Boolean get() = requestGrantedAt != null
