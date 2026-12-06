/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.problem

import anystream.models.api.ProblemReport
import anystream.presentation.core.ScreenModel

/** What the user has reported. */
data class ProblemReportsScreenModel(
    /** The newest is first, null until they are loaded. */
    val reports: List<ProblemReport>? = null,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    /** Why the next ones are missing. */
    val failure: String? = null,
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel

/** The movie or show. */
val ProblemReport.heading: String
    get() = (showTitle ?: title).ifEmpty { "Unknown title" }

/** The kind of problem and the episode, like "Sound · S1 · E2 · Pilot". */
val ProblemReport.summary: String
    get() = listOfNotNull(
        type?.label ?: "Problem",
        season?.let { "S$it" },
        episode?.let { "E$it" },
        title.takeIf { showTitle != null && it.isNotEmpty() },
    ).joinToString(" · ")

val ProblemReport.stateLabel: String
    get() = if (isClosed) "Closed" else "Open"
