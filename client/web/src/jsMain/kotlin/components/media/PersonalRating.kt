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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.web.events.SyntheticEvent
import anystream.components.Dialog
import anystream.models.AverageRating
import anystream.models.PersonalRating
import anystream.screens.CancelButton
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.MouseEvent
import kotlin.math.ceil

/** Five stars, each half can be chosen. The choice closes it. */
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
        // Shows the choice before it is made.
        var preview by remember { mutableStateOf<Int?>(null) }
        val shown = preview ?: rating.value ?: 0
        P({
            classes("as-media-muted", "as-rating-value")
            attr("aria-hidden", "true")
        }) { Text(if (shown == 0) "Not rated yet" else PersonalRating.describe(shown)) }
        RatingStars(shown, rating.value, onPreview = { preview = it }, onChoose = ::choose)
        Div({ classes("as-dialog-actions") }) {
            if (rating.value != null) {
                Button({
                    classes("as-btn-secondary")
                    attr("type", "button")
                    onClick { choose(null) }
                }) { Text("Remove rating") }
            }
            CancelButton(onClose)
        }
    }
}

@Composable
private fun RatingStars(
    shown: Int,
    chosen: Int?,
    onPreview: (Int?) -> Unit,
    onChoose: (Int) -> Unit,
) {
    var pressed by remember { mutableStateOf<Int?>(null) }
    Div({
        classes("as-rating-stars")
        attr("role", "group")
        attr("aria-label", "Your rating")
        onMouseLeave { onPreview(null) }
        // A finger can move over the stars, which isn't a click at the end.
        addEventListener("pointerdown") { pressed = it.ratingAt() }
        addEventListener("pointermove") { if (pressed != null) onPreview(it.ratingAt()) }
        addEventListener("pointercancel") {
            pressed = null
            onPreview(null)
        }
        addEventListener("pointerup") { event ->
            val value = event.ratingAt()
            if (pressed != null && pressed != value) onChoose(value)
            pressed = null
        }
        onKeyDown { event ->
            val step = when (event.key) {
                "ArrowLeft", "ArrowDown" -> -1
                "ArrowRight", "ArrowUp" -> 1
                else -> return@onKeyDown
            }
            event.preventDefault()
            val buttons = (event.currentTarget as HTMLElement).querySelectorAll("button")
            val focused = event.target
                .asDynamic()
                .dataset
                ?.rating as? String
            val next = (focused?.toIntOrNull() ?: return@onKeyDown) + step
            (buttons.item(next - 1) as? HTMLElement)?.focus()
        }
    }) {
        repeat(PersonalRating.STARS) { index ->
            val halves = shown - index * 2
            Span({ if (halves > 0) classes("filled") }) {
                MediaIcon(
                    when {
                        halves <= 0 -> "star"
                        halves == 1 -> "star-half"
                        else -> "star-fill"
                    },
                )
                (index * 2 + 1..index * 2 + 2).forEach { value ->
                    Button({
                        attr("type", "button")
                        attr("data-rating", "$value")
                        attr("aria-label", PersonalRating.describe(value))
                        attr("aria-pressed", (value == chosen).toString())
                        // The arrow keys lead to the others.
                        attr("tabindex", if (value == (chosen ?: 1)) "0" else "-1")
                        if (value == chosen) attr("autofocus", "")
                        onMouseEnter { onPreview(value) }
                        onFocus { onPreview(value) }
                        onClick { onChoose(value) }
                    })
                }
            }
        }
    }
}

private fun SyntheticEvent<*>.ratingAt(): Int {
    val area = (currentTarget as HTMLElement).getBoundingClientRect()
    val share = ((nativeEvent as MouseEvent).clientX - area.left) / area.width
    return ceil(share * PersonalRating.MAX).toInt().coerceIn(1, PersonalRating.MAX)
}

/**
 * What all users think of a title, and the one who looks at it.
 *
 * @param onRate null when nothing can be changed.
 */
@Composable
internal fun UserRatings(
    average: AverageRating?,
    ownRating: Int?,
    onRate: (() -> Unit)?,
) {
    if (average == null && ownRating == null) return
    val label = listOfNotNull(
        average?.description,
        ownRating?.let { "Your rating ${PersonalRating.describe(it)}" },
    ).joinToString(". ")
    Button({
        classes("as-user-ratings")
        attr("type", "button")
        attr("aria-label", "$label. Rate")
        if (onRate == null) attr("disabled", "") else onClick { onRate() }
    }) {
        if (average != null) {
            Span({ classes("as-user-rating", "is-average") }) {
                MediaIcon("star-fill")
                Span({ classes("as-user-rating-value") }) { Text(average.starsText) }
                Span({ classes("as-media-muted") }) { Text(average.countText) }
            }
        }
        if (ownRating != null) {
            Span({ classes("as-user-rating") }) {
                Span({ classes("as-media-muted") }) { Text("Your rating") }
                MediaIcon("star-fill")
                Span({ classes("as-user-rating-value") }) { Text(PersonalRating.starsText(ownRating)) }
            }
        } else if (onRate != null) {
            Span({ classes("as-user-rating-rate") }) { Text("Rate") }
        }
    }
}

/** Of the button that opens the [RatingDialog]. */
internal val PersonalRating.changeLabel: String
    get() = value?.let { "Change your rating, ${PersonalRating.describe(it)}" } ?: "Rate"
