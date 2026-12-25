/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitleStyle
import anystream.client.isAtTop
import anystream.client.toSpans
import anystream.models.SubtitleCue
import org.jetbrains.compose.web.css.fontWeight
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private const val OUTLINE = "0 0 4px #000, 1px 1px 2px #000, -1px -1px 2px #000, 1px -1px 2px #000, -1px 1px 2px #000"

/** Set by the element around the subtitles. Below the picture are bars on upright screens. */
private const val PICTURE_HEIGHT = "var(--as-picture-height)"
private const val BAR_HEIGHT = "var(--as-picture-bar)"

private val SubtitleColor.css: String get() = "#" + rgb.toString(16).padStart(6, '0')

/**
 * Draws [cues] over the picture like [look].
 *
 * @param isRaised keeps them above the controls.
 * @param isAbovePills keeps them above the [PlayerPills], too.
 */
@Composable
fun SubtitleOverlay(
    cues: List<SubtitleCue>,
    look: SubtitleStyle,
    isRaised: Boolean,
    isAbovePills: Boolean = false,
) {
    val (topCues, bottomCues) = cues.partition(SubtitleCue::isAtTop)
    CueList(topCues, look, "top", "calc($BAR_HEIGHT + $PICTURE_HEIGHT * 0.05)")
    val margin = "calc($BAR_HEIGHT + $PICTURE_HEIGHT * ${look.position.margin})"
    val pills = if (isAbovePills) "44px" else "0px"
    CueList(
        bottomCues,
        look,
        "bottom",
        if (isRaised ||
            isAbovePills
        ) {
            "max($margin, calc(var(--as-player-controls) + $pills + 12px))"
        } else {
            margin
        },
    )
}

@Composable
private fun CueList(
    cues: List<SubtitleCue>,
    look: SubtitleStyle,
    edge: String,
    margin: String,
) {
    if (cues.isEmpty()) return
    Div({
        classes("position-absolute", "start-50", "translate-middle-x", "text-center", "user-select-none")
        style {
            property(edge, margin)
            property("transition", "bottom .2s")
            property("pointer-events", "none")
            width(90.percent)
            property("color", look.color.css)
            property("font-size", "calc(max(16px, $PICTURE_HEIGHT * 0.052) * ${look.size.scale})")
            property("line-height", "1.25")
            fontWeight(500)
            if (look.background == SubtitleBackground.OUTLINE) property("text-shadow", OUTLINE)
            property("white-space", "pre-line")
        }
    }) {
        cues.forEach { cue ->
            Div({
                style {
                    property("width", "fit-content")
                    property("max-width", "100%")
                    property("margin", "0 auto")
                    if (look.background != SubtitleBackground.OUTLINE) {
                        property("background-color", "rgba(0, 0, 0, ${look.background.opacity})")
                        property("padding", ".1em .4em")
                    }
                }
            }) {
                cue.toSpans().forEach { span ->
                    Span({
                        if (span.isBold) classes("fw-bold")
                        if (span.isItalic) classes("fst-italic")
                        if (span.isUnderlined) classes("text-decoration-underline")
                    }) { Text(span.text) }
                }
            }
        }
    }
}
