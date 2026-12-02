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
import anystream.client.AUTOMATIC_QUALITY
import anystream.client.AutomaticQuality
import anystream.client.PlayerTracks
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.client.automaticQuality
import anystream.client.isAtTop
import anystream.client.toSpans
import anystream.models.PlaybackLimits
import anystream.models.PlaybackSource
import anystream.models.SubtitleCue
import anystream.models.VideoQuality
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.detail
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList

private const val OUTLINE = "0 0 4px #000, 1px 1px 2px #000, -1px -1px 2px #000, 1px -1px 2px #000, -1px 1px 2px #000"

/** Below this the bars around a wide video start, on upright screens. */
private const val BAR_HEIGHT = "max(0px, (100vh - 56.25vw) / 2)"

private val LIST_WIDTH = 240.px

/** Draws [cues] over the picture, [isRaised] keeps them above the controls. */
@Composable
fun SubtitleOverlay(
    cues: List<SubtitleCue>,
    isRaised: Boolean,
) {
    val (topCues, bottomCues) = cues.partition(SubtitleCue::isAtTop)
    val margin = "calc($BAR_HEIGHT + 4vh)"
    CueList(topCues, "top", margin)
    CueList(bottomCues, "bottom", if (isRaised) "max($margin, calc(var(--as-player-controls) + 12px))" else margin)
}

@Composable
private fun CueList(
    cues: List<SubtitleCue>,
    edge: String,
    margin: String,
) {
    if (cues.isEmpty()) return
    Div({
        classes("position-absolute", "start-50", "translate-middle-x", "text-center", "text-white", "user-select-none")
        style {
            property(edge, margin)
            property("transition", "bottom .2s")
            property("pointer-events", "none")
            width(90.percent)
            property("font-size", "max(16px, min(5.2vh, 2.9vw))")
            property("line-height", "1.25")
            fontWeight(500)
            property("text-shadow", OUTLINE)
            property("white-space", "pre-line")
        }
    }) {
        cues.forEach { cue ->
            Div {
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

/** The [options] next to the original quality, which is [selected] when it is null. */
data class QualityState(
    val options: List<VideoQuality> = emptyList(),
    val selected: VideoQuality? = null,
    val original: VideoQuality? = null,
    /** Null when nothing is limited. */
    val limits: PlaybackLimits? = null,
    /** Null when the player can't choose. */
    val automatic: AutomaticQuality? = null,
) {
    constructor(source: PlaybackSource) :
        this(source.qualities, source.quality, source.originalQuality, source.limits, source.automaticQuality)

    val hasChoice: Boolean get() = options.isNotEmpty() || automatic != null
}

/**
 * Lets the user choose the audio, the subtitles, the sound, the quality, the speed and when to pause.
 *
 * @param isNightModeOn null when it can't be changed.
 */
@Composable
fun TracksMenu(
    tracks: PlayerTracks.State,
    quality: QualityState,
    isNightModeOn: Boolean?,
    speed: Float,
    sleep: SleepTimer.State?,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
    onSelectQuality: (VideoQuality?) -> Unit,
    onSelectAutomaticQuality: () -> Unit,
    onNightModeChange: (Boolean) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectSleep: (SleepTime?) -> Unit,
    onFindSubtitles: () -> Unit = {},
) {
    Div({
        classes("position-absolute", "end-0", "d-flex", "flex-wrap", "rounded", "text-white", "overflow-auto", "m-3", "p-2")
        ref { element ->
            // Also lets the arrow keys work at once.
            (element.querySelector("[aria-checked=true]") as? HTMLElement)?.focus()
            onDispose { }
        }
        style {
            property("bottom", "var(--as-player-controls)")
            property("z-index", 2)
            property("max-width", "min(800px, calc(100vw - 32px))")
            property("max-height", "calc(100% - var(--as-player-controls) - 92px)")
            backgroundColor(rgba(24, 26, 32, .95))
            fontSize(14.px)
        }
    }) {
        // Unknown while it loads and for older servers.
        val hasTracks = tracks.audio.isNotEmpty() || tracks.subtitles.isNotEmpty()
        if (hasTracks || isNightModeOn != null) {
            Div({
                classes("d-flex", "flex-column", "flex-grow-1")
                style { flexBasis(LIST_WIDTH) }
            }) {
                if (hasTracks) {
                    TrackList("Audio") {
                        if (tracks.audio.isEmpty()) TrackButton("No audio", isSelected = true) {}
                        tracks.audio.forEach { track ->
                            TrackButton(track.label, isSelected = track.index == tracks.audioTrack) { onSelectAudio(track.index) }
                        }
                    }
                }
                if (isNightModeOn != null) NightMode(isNightModeOn, onNightModeChange)
            }
        }
        if (hasTracks) {
            TrackList("Subtitles") {
                TrackButton("Off", isSelected = tracks.subtitleTrack == null) { onSelectSubtitles(null) }
                tracks.subtitles.forEach { track ->
                    val isSelected = track.id == tracks.subtitleTrack
                    TrackButton(
                        label = track.label,
                        isSelected = isSelected,
                        detail = when {
                            !tracks.canShow(track) -> tracks.missingSubtitlesNote
                            !isSelected -> null
                            tracks.subtitleStatus == SubtitleStatus.LOADING -> "Loading…"
                            tracks.subtitleStatus == SubtitleStatus.FAILED -> "Could not be loaded, select it to try again"
                            else -> null
                        },
                        isEnabled = tracks.canShow(track),
                    ) { onSelectSubtitles(track.id) }
                }
                if (tracks.canFindSubtitles) {
                    TrackButton("Find subtitles…", isSelected = false, role = null) { onFindSubtitles() }
                }
            }
        }
        if (quality.hasChoice || quality.limits != null) {
            TrackList("Quality", quality.limits?.qualityNote) {
                val isAutomatic = quality.automatic?.isOn == true
                quality.automatic?.let { automatic ->
                    TrackButton(AUTOMATIC_QUALITY, isAutomatic, detail = automatic.detail, onClick = onSelectAutomaticQuality)
                }
                if (quality.limits?.maxBitrate == null) {
                    TrackButton("Original", isSelected = quality.selected == null && !isAutomatic, detail = quality.original?.label) {
                        onSelectQuality(null)
                    }
                }
                quality.options.forEach { option ->
                    TrackButton(option.label, isSelected = option == quality.selected && !isAutomatic) { onSelectQuality(option) }
                }
            }
        }
        TrackList("Speed") {
            PLAYBACK_SPEEDS.forEach { (value, label) ->
                TrackButton(label, isSelected = value == speed) { onSelectSpeed(value) }
            }
        }
        TrackList("Sleep timer") {
            TrackButton("Off", isSelected = sleep == null) { onSelectSleep(null) }
            SleepTime.entries.forEach { time ->
                val isSelected = time == sleep?.time
                TrackButton(time.label, isSelected, detail = sleep?.detail.takeIf { isSelected }) { onSelectSleep(time) }
            }
        }
    }
}

@Composable
private fun NightMode(
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Div({ classes("fw-bold", "p-2") }) { Text("Sound") }
    TrackButton("Night mode", isSelected = isOn, detail = "Louder speech, quieter effects", role = "checkbox") { onChange(!isOn) }
}

@Composable
private fun TrackList(
    title: String,
    note: String? = null,
    content: @Composable () -> Unit,
) {
    Div({
        classes("d-flex", "flex-column", "flex-grow-1")
        attr("role", "radiogroup")
        attr("aria-label", title)
        note?.let { attr("aria-describedby", "as-player-note") }
        onKeyDown { event ->
            val step = when (event.key) {
                "ArrowDown", "ArrowRight" -> 1
                "ArrowUp", "ArrowLeft" -> -1
                else -> return@onKeyDown
            }
            event.preventDefault()
            val buttons = (event.currentTarget as Element).querySelectorAll("button:not(:disabled)").asList()
            val index = buttons.indexOfFirst { it == document.activeElement }
            (buttons.getOrNull(index + step) as? HTMLElement)?.focus()
        }
        style { flexBasis(LIST_WIDTH) }
    }) {
        Div({ classes("fw-bold", "p-2") }) { Text(title) }
        note?.let {
            Div({
                id("as-player-note")
                classes("small", "opacity-75", "px-2", "pb-2")
            }) { Text(it) }
        }
        content()
    }
}

@Composable
private fun TrackButton(
    label: String,
    isSelected: Boolean,
    detail: String? = null,
    isEnabled: Boolean = true,
    /** Null for a button that only does something. */
    role: String? = "radio",
    onClick: () -> Unit,
) {
    Button({
        classes("btn", "btn-sm", "text-white", "text-start", "d-flex", "border-0")
        if (role != null) {
            attr("role", role)
            attr("aria-checked", isSelected.toString())
        }
        if (!isEnabled) disabled()
        style { gap(8.px) }
        onClick { onClick() }
    }) {
        I({
            classes("bi", "bi-check-lg")
            if (!isSelected) classes("invisible")
        })
        Div {
            Div { Text(label) }
            detail?.let { Div({ classes("small", "opacity-75") }) { Text(it) } }
        }
    }
}
