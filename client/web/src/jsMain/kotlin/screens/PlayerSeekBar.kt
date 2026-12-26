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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.SeekPreviews
import anystream.models.MediaMarker
import anystream.util.PlayerSeeker
import anystream.util.SEEK_STEP
import anystream.util.formatted
import anystream.util.shareOf
import anystream.util.toImageUrl
import org.jetbrains.compose.web.css.left
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import org.w3c.dom.events.MouseEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

/** Kept free at the edges of the player. */
private const val PREVIEW_MARGIN = 8.0
private val PAGE_STEP = 1.minutes

/**
 * Shows the position and changes it with a mouse, a finger or the keyboard.
 *
 * @param duration zero while it is unknown.
 * @param buffered the share of the runtime that is loaded.
 * @param chapters start at the marks.
 */
@Composable
fun SeekBar(
    position: Duration,
    duration: Duration,
    buffered: Double,
    chapters: List<MediaMarker>,
    previews: SeekPreviews?,
    seeker: PlayerSeeker,
) {
    val currentDuration by rememberUpdatedState(duration)
    var hoverShare by remember { mutableStateOf<Double?>(null) }
    var bar by remember { mutableStateOf<Element?>(null) }
    var isDragging by remember { mutableStateOf(false) }
    val shown = seeker.target ?: position

    fun share(position: Duration) = if (duration.isPositive()) (position / duration).coerceIn(0.0, 1.0) else 0.0
    Div({
        classes("as-seek-bar")
        if (isDragging) classes("is-dragging")
        tabIndex(0)
        attr("role", "slider")
        attr("aria-label", "Position")
        attr("aria-valuemin", "0")
        // Keeps the arrow keys for the volume when the mouse was used.
        onMouseDown { it.preventDefault() }
        onKeyDown { event ->
            if (event.ctrlKey || event.altKey || event.metaKey) return@onKeyDown
            when (event.key) {
                "ArrowRight", "ArrowUp" -> seeker.seekBy(SEEK_STEP)
                "ArrowLeft", "ArrowDown" -> seeker.seekBy(-SEEK_STEP)
                "PageUp" -> seeker.seekBy(PAGE_STEP)
                "PageDown" -> seeker.seekBy(-PAGE_STEP)
                "Home" -> seeker.seekTo(ZERO)
                "End" -> seeker.seekTo(currentDuration)
                else -> return@onKeyDown
            }
            event.preventDefault()
        }
        ref { element ->
            bar = element

            fun shareOf(event: MouseEvent): Double {
                val bounds = element.getBoundingClientRect()
                return shareOf(event.clientX.toDouble(), bounds.left, bounds.width)
            }

            fun listen(
                type: String,
                listener: (MouseEvent) -> Unit,
            ) = element.addEventListener(type, { listener(it.unsafeCast<MouseEvent>()) })
            listen("pointerdown") { event ->
                if (event.button.toInt() == 0 && currentDuration.isPositive()) {
                    // The pointer can leave the bar while it is held.
                    element.asDynamic().setPointerCapture(event.asDynamic().pointerId)
                    isDragging = true
                    hoverShare = shareOf(event)
                    seeker.move(currentDuration * shareOf(event))
                }
            }
            listen("pointermove") { event ->
                hoverShare = shareOf(event)
                if (isDragging) seeker.move(currentDuration * shareOf(event))
            }
            listen("pointerup") { event ->
                if (isDragging) {
                    seeker.move(currentDuration * shareOf(event))
                    seeker.commit()
                }
                isDragging = false
            }
            listen("pointercancel") {
                if (isDragging) seeker.cancel()
                isDragging = false
                hoverShare = null
            }
            listen("pointerleave") { hoverShare = null }
            onDispose {
                bar = null
                if (isDragging) seeker.cancel()
            }
        }
    }) {
        // Compose removes all attributes when one changes, and without the tabindex the bar loses the focus.
        SideEffect {
            bar?.setAttribute("aria-valuemax", duration.inWholeSeconds.toString())
            bar?.setAttribute("aria-valuenow", shown.inWholeSeconds.toString())
            bar?.setAttribute("aria-valuetext", "${shown.spoken()} of ${duration.spoken()}")
        }
        Div({ classes("as-seek-track") }) {
            SeekBarPart("as-seek-buffered", buffered)
            SeekBarPart("as-seek-played", share(shown))
            if (duration.isPositive()) {
                chapters.filter { it.start > ZERO && it.start < duration }.forEach { chapter ->
                    Div({
                        classes("as-seek-chapter")
                        style { left((share(chapter.start) * 100).percent) }
                    })
                }
            }
        }
        Div({
            classes("as-seek-thumb")
            style { left((share(shown) * 100).percent) }
        })
        val previewPosition = seeker.target ?: hoverShare?.let { duration * it }
        if (previewPosition != null && duration.isPositive()) {
            Div({
                classes("as-seek-marker")
                style { left((share(previewPosition) * 100).percent) }
            })
            SeekPreview(previewPosition, share(previewPosition), chapters, previews)
        }
    }
}

@Composable
private fun SeekBarPart(
    name: String,
    share: Double,
) {
    Div({
        classes(name)
        style { width((share * 100).percent) }
    })
}

/**
 * What will be played at [position], above the bar. The time and the picture are in the middle of the pointer as long as each of
 * them fits into the player.
 */
@Composable
private fun SeekPreview(
    position: Duration,
    share: Double,
    chapters: List<MediaMarker>,
    previews: SeekPreviews?,
) {
    val picture = previews?.frameAt(position)
    val url = remember(picture) { picture?.toImageUrl() }
    val chapter = chapters.lastOrNull { position >= it.start && position < it.end }?.title
    var preview by remember { mutableStateOf<HTMLElement?>(null) }
    // Their widths are only known now, but nothing was drawn yet.
    SideEffect { preview?.moveTo(share) }
    Div({
        classes("as-seek-preview")
        attr("aria-hidden", "true")
        ref { element ->
            preview = element.unsafeCast<HTMLElement>()
            element.unsafeCast<HTMLElement>().moveTo(share)
            onDispose { preview = null }
        }
    }) {
        if (url != null) Img(src = url, alt = "")
        Div({ classes("as-seek-label") }) {
            if (chapter != null) Div({ classes("text-truncate") }) { Text(chapter) }
            Div { Text(position.formatted()) }
        }
    }
}

/** Places each part of a preview above [share] of the bar that it is in. */
private fun HTMLElement.moveTo(share: Double) {
    val bar = getBoundingClientRect()
    val player = (closest(".as-player") ?: return).getBoundingClientRect()
    children.asList().forEach { part ->
        val start = previewStart(
            center = bar.left + bar.width * share,
            width = part.getBoundingClientRect().width,
            from = player.left + PREVIEW_MARGIN,
            to = player.right - PREVIEW_MARGIN,
        )
        part.unsafeCast<HTMLElement>().style.left = "${start - bar.left}px"
    }
}

/** Where something begins that is around [center], but stays between [from] and [to]. */
internal fun previewStart(
    center: Double,
    width: Double,
    from: Double,
    to: Double,
): Double = (center - width / 2).coerceAtMost(to - width).coerceAtLeast(from)

/** For screen readers, which read "1:02" as anything but a time. */
fun Duration.spoken(): String =
    toComponents { hours, minutes, seconds, _ ->
        listOf(hours to "hour", minutes.toLong() to "minute", seconds.toLong() to "second")
            .filter { (count) -> count != 0L }
            .joinToString(" ") { (count, unit) -> if (count == 1L) "1 $unit" else "$count ${unit}s" }
            .ifEmpty { "0 seconds" }
    }
