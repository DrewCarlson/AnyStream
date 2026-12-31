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
package anystream.screens

import androidx.compose.runtime.Composable
import anystream.presentation.policies.ReleaseScoreModel
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val WHOLE = 100

/** What to know about a release at a glance, like "HEVC" and "1.9 GB". Can be in a button. */
@Composable
internal fun ReleaseLabels(labels: List<String>) {
    if (labels.isEmpty()) return
    Span({ classes("as-labels") }) {
        labels.forEach { label ->
            Span({ classes("as-label") }) { Text(label) }
            // Keeps screen readers from joining the words.
            Text(" ")
        }
    }
}

/** How many points a release gets for each item of the policy. */
@Composable
internal fun ReleaseScoreParts(
    score: ReleaseScoreModel,
    isValueShown: Boolean = true,
) {
    Ul({
        classes("as-score")
        attr("aria-label", "Points")
    }) {
        score.parts.forEach { part ->
            Li {
                Span { Text(if (isValueShown) part.label else part.name) }
                Span({
                    classes("as-score-bar")
                    attr("aria-hidden", "true")
                }) {
                    Span({ style { width((part.share * WHOLE).percent) } })
                }
                Span({ classes("as-score-points") }) { Text(part.points) }
            }
        }
    }
}
