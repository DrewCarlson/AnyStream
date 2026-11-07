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
package anystream.client.util

import anystream.models.ProblemCode
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState

/** Client-side mirror of the item list filters, used to tell whether a changed file belongs in a list. */
fun ItemSummaryView.matches(
    verbState: ItemVerbState?,
    problem: ProblemCode? = null,
    folderPath: String? = null,
): Boolean {
    if (folderPath != null && !filePath.startsWith(folderPath.trimEnd('/') + "/")) return false
    if (problem != null) return problems.any { it.code == problem }
    return when (verbState) {
        null -> true
        ItemVerbState.ATTENTION -> this.verbState == ItemVerbState.UNMATCHED || this.verbState == ItemVerbState.BROKEN
        else -> this.verbState == verbState
    }
}
