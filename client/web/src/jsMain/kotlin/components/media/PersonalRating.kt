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
package anystream.components.media

import androidx.compose.runtime.Composable
import anystream.components.Dialog
import anystream.models.PersonalRating
import anystream.screens.CancelButton
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

/** One star for every point, the choice closes it. */
@Composable
internal fun RatingDialog(
    title: String,
    rating: PersonalRating,
    onRate: (Int?) -> Unit,
    onClose: () -> Unit,
) {
    fun choose(value: Int?) {
        onClose()
        if (value != rating.value) onRate(value)
    }
    Dialog("Rate $title", onClose) {
        val current = rating.value ?: 0
        Div({
            classes("as-rating-stars")
            attr("role", "group")
            attr("aria-label", "My rating")
        }) {
            (1..PersonalRating.MAX).forEach { value ->
                Button({
                    if (value <= current) classes("filled")
                    attr("type", "button")
                    attr("title", "$value of ${PersonalRating.MAX}")
                    attr("aria-label", "$value of ${PersonalRating.MAX}")
                    attr("aria-pressed", (value == current).toString())
                    onClick { choose(value) }
                }) { MediaIcon("star-fill") }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            if (rating.value != null) {
                Button({
                    classes("as-btn-secondary")
                    attr("type", "button")
                    onClick { choose(null) }
                }) { Text("Remove my rating") }
            }
            CancelButton(onClose)
        }
    }
}
