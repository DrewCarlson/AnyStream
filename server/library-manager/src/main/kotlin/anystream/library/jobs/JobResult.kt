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
package anystream.library.jobs

import anystream.models.ItemChangeKind
import anystream.models.ProblemCode

/** @property retryAt when a provider wants to be asked again. */
data class JobProblem(
    val code: ProblemCode,
    val message: String? = null,
    val target: String? = null,
    val retryAt: Long? = null,
)

data class ItemChange(
    val kind: ItemChangeKind,
    val title: String? = null,
)

/** What a successful job did to the file(s) it worked on. */
data class JobResult(
    val change: ItemChange? = null,
    val problem: JobProblem? = null,
) {
    companion object {
        val None = JobResult()
    }
}
