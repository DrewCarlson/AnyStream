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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AUTOMATIC_QUALITY
import anystream.client.AutomaticQuality
import anystream.client.PlayerTracks
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.client.SeekPreviews
import anystream.client.automaticQuality
import anystream.components.activity.BiIcon
import anystream.models.MediaMarker
import anystream.models.PlaybackLimits
import anystream.models.PlaybackSource
import anystream.models.VideoQuality
import anystream.models.api.chapterName
import anystream.presentation.player.BURNED_SUBTITLES
import anystream.presentation.player.DELAY_STEPS
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.REMEMBERED_TRACKS_NOTE
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.delayLabel
import anystream.presentation.player.delayStepLabel
import anystream.presentation.player.detail
import anystream.util.formatted
import anystream.util.toImageUrl
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

/** What the panel above the controls shows. */
enum class PlayerMenu(
    val title: String,
) {
    TRACKS(TRACKS_MENU),
    SETTINGS(PLAYER_MENU),
    QUALITY("Quality"),
    SPEED("Speed"),
    CHAPTERS("Chapters"),
    SLEEP("Sleep timer"),
    ;

    /** Where going back leads to, null when that closes the panel. */
    val parent: PlayerMenu? get() = SETTINGS.takeUnless { this == TRACKS || this == SETTINGS }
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

    /** Whether there is something to tell, even when nothing can be chosen. */
    val isKnown: Boolean get() = hasChoice || limits != null
}

/**
 * Lets the user choose the audio, the subtitles, the sound, the quality, the speed, a chapter and when to pause.
 *
 * @param isNightModeOn null when it can't be changed.
 */
@Composable
fun PlayerMenuPanel(
    menu: PlayerMenu,
    onMenuChange: (PlayerMenu) -> Unit,
    tracks: PlayerTracks.State,
    quality: QualityState,
    isNightModeOn: Boolean?,
    speed: Float,
    sleep: SleepTimer.State?,
    chapters: List<MediaMarker>,
    currentChapter: MediaMarker?,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
    onFindSubtitles: () -> Unit,
    onSubtitleDelayChange: (Duration) -> Unit,
    onSelectQuality: (VideoQuality?) -> Unit,
    onSelectAutomaticQuality: () -> Unit,
    onNightModeChange: (Boolean) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectChapter: (MediaMarker) -> Unit,
    onSelectSleep: (SleepTime?) -> Unit,
    onShowKeys: () -> Unit,
    onReportProblem: () -> Unit,
    previews: SeekPreviews? = null,
    onCopyLink: (() -> Unit)? = null,
) {
    var lastMenu by remember { mutableStateOf<PlayerMenu?>(null) }
    Div({
        classes("as-player-menu")
        if (menu == PlayerMenu.TRACKS) classes("is-wide")
    }) {
        menu.parent?.let { parent ->
            Div({ classes("as-player-menu-header") }) {
                PlayerButton("Back to ${parent.title.lowercase()}", "bi-chevron-left") { onMenuChange(parent) }
                H2 { Text(menu.title) }
            }
        }
        when (menu) {
            PlayerMenu.TRACKS -> {
                TracksPage(tracks, onSelectAudio, onSelectSubtitles, onFindSubtitles, onSubtitleDelayChange)
            }

            PlayerMenu.SETTINGS -> {
                val rows = menuRows(tracks, quality, speed, sleep, chapters, currentChapter)
                SettingsPage(rows, onMenuChange, isNightModeOn, onNightModeChange, onShowKeys, onReportProblem, onCopyLink)
            }

            PlayerMenu.QUALITY -> {
                QualityPage(quality, onSelectQuality, onSelectAutomaticQuality)
            }

            PlayerMenu.SPEED -> {
                OptionList(menu.title) {
                    PLAYBACK_SPEEDS.forEach { (value, label) ->
                        OptionButton(label, isSelected = value == speed) { onSelectSpeed(value) }
                    }
                }
            }

            PlayerMenu.CHAPTERS -> {
                OptionList(menu.title) {
                    chapters.forEach { chapter ->
                        OptionButton(
                            label = chapter.name(chapters),
                            isSelected = chapter == currentChapter,
                            detail = chapter.start.formatted(),
                            picture = previews?.sceneAt(chapter.start),
                        ) { onSelectChapter(chapter) }
                    }
                }
            }

            PlayerMenu.SLEEP -> {
                OptionList(menu.title) {
                    OptionButton("Off", isSelected = sleep == null) { onSelectSleep(null) }
                    SleepTime.entries.forEach { time ->
                        val isSelected = time == sleep?.time
                        OptionButton(time.label, isSelected, detail = sleep?.detail.takeIf { isSelected }) { onSelectSleep(time) }
                    }
                }
            }
        }
        // Also lets the arrow keys work at once.
        DisposableEffect(menu) {
            val target = scopeElement.querySelector("[data-menu=${lastMenu?.name}]")
                ?: scopeElement.querySelector("[aria-checked=true][role=radio]")
                ?: scopeElement.querySelector("button")
            (target as? HTMLElement)?.focus()
            lastMenu = menu
            onDispose { }
        }
    }
}

private fun MediaMarker.name(chapters: List<MediaMarker>): String = chapterName(title, chapters.indexOf(this))

/** A line of the settings that leads to [menu], with what is chosen there. */
private class MenuRow(
    val menu: PlayerMenu,
    val icon: String,
    val value: String,
)

private fun menuRows(
    tracks: PlayerTracks.State,
    quality: QualityState,
    speed: Float,
    sleep: SleepTimer.State?,
    chapters: List<MediaMarker>,
    currentChapter: MediaMarker?,
): List<MenuRow> =
    buildList {
        if (tracks.isKnown) {
            val audio = tracks.audio.find { it.index == tracks.audioTrack }?.label
            val subtitles = tracks.subtitles.find { it.id == tracks.subtitleTrack }?.label ?: "No subtitles"
            add(MenuRow(PlayerMenu.TRACKS, "bi-badge-cc", listOfNotNull(audio, subtitles).joinToString(" · ")))
        }
        if (quality.isKnown) {
            val value = if (quality.automatic?.isOn == true) AUTOMATIC_QUALITY else quality.selected?.label ?: "Original"
            add(MenuRow(PlayerMenu.QUALITY, "bi-badge-hd", value))
        }
        val speedLabel = PLAYBACK_SPEEDS.find { it.first == speed }?.second ?: "$speed×"
        add(MenuRow(PlayerMenu.SPEED, "bi-speedometer2", speedLabel))
        if (chapters.isNotEmpty()) add(MenuRow(PlayerMenu.CHAPTERS, "bi-list-ol", currentChapter?.name(chapters).orEmpty()))
        add(MenuRow(PlayerMenu.SLEEP, "bi-moon", sleep?.run { detail ?: time.label } ?: "Off"))
    }

/** Unknown while it loads and for older servers. */
private val PlayerTracks.State.isKnown: Boolean get() = audio.isNotEmpty() || subtitles.isNotEmpty()

@Composable
private fun SettingsPage(
    rows: List<MenuRow>,
    onMenuChange: (PlayerMenu) -> Unit,
    isNightModeOn: Boolean?,
    onNightModeChange: (Boolean) -> Unit,
    onShowKeys: () -> Unit,
    onReportProblem: () -> Unit,
    onCopyLink: (() -> Unit)?,
) {
    Div({
        attr("role", "group")
        attr("aria-label", PLAYER_MENU)
        moveFocusWithArrows()
    }) {
        rows.forEach { row ->
            ActionButton(row.menu.title, row.icon, row.value, attrs = { attr("data-menu", row.menu.name) }, end = {
                BiIcon("bi-chevron-right")
            }) { onMenuChange(row.menu) }
        }
        if (isNightModeOn != null) {
            ActionButton("Night mode", "bi-volume-down", "Louder speech, quieter effects", attrs = {
                attr("role", "checkbox")
                attr("aria-checked", isNightModeOn.toString())
            }, end = {
                Span({
                    classes("as-toggle")
                    if (isNightModeOn) classes("is-on")
                }) { Span({ classes("as-toggle-thumb") }) }
            }) { onNightModeChange(!isNightModeOn) }
        }
        Div({ classes("as-player-menu-divider") })
        if (onCopyLink != null) ActionButton("Copy link to this moment", "bi-link-45deg", onClick = onCopyLink)
        ActionButton("Keyboard shortcuts", "bi-keyboard", attrs = { classes("needs-keyboard") }, onClick = onShowKeys)
        ActionButton(REPORT_PROBLEM, "bi-flag", onClick = onReportProblem)
    }
}

@Composable
private fun TracksPage(
    tracks: PlayerTracks.State,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
    onFindSubtitles: () -> Unit,
    onSubtitleDelayChange: (Duration) -> Unit,
) {
    if (!tracks.isKnown && !tracks.canFindSubtitles) {
        P({ classes("as-player-menu-note") }) { Text("This video has no audio or subtitle options.") }
        return
    }
    if (tracks.hasChoice) P({ classes("as-player-menu-note") }) { Text(REMEMBERED_TRACKS_NOTE) }
    Div {
        OptionList("Audio", hasTitle = true) {
            if (tracks.audio.isEmpty()) OptionButton("No audio", isSelected = true) {}
            tracks.audio.forEach { track ->
                OptionButton(track.label, isSelected = track.index == tracks.audioTrack) { onSelectAudio(track.index) }
            }
        }
    }
    Div {
        OptionList("Subtitles", hasTitle = true) {
            OptionButton("Off", isSelected = tracks.subtitleTrack == null) { onSelectSubtitles(null) }
            tracks.subtitles.forEach { track ->
                val isSelected = track.id == tracks.subtitleTrack
                OptionButton(
                    label = track.label,
                    isSelected = isSelected,
                    detail = when {
                        !tracks.canShow(track) -> tracks.missingSubtitlesNote
                        !isSelected -> null
                        tracks.subtitleStatus == SubtitleStatus.LOADING -> "Loading…"
                        tracks.subtitleStatus == SubtitleStatus.FAILED -> "Couldn't load. Select to try again."
                        else -> null
                    },
                    isEnabled = tracks.canShow(track),
                ) { onSelectSubtitles(track.id) }
            }
            if (tracks.canFindSubtitles) ActionButton("Find subtitles…", "bi-search", onClick = onFindSubtitles)
        }
        SubtitleTiming(tracks, onSubtitleDelayChange)
    }
}

@Composable
private fun QualityPage(
    quality: QualityState,
    onSelect: (VideoQuality?) -> Unit,
    onSelectAutomatic: () -> Unit,
) {
    if (!quality.isKnown) return
    val isAutomatic = quality.automatic?.isOn == true
    OptionList(PlayerMenu.QUALITY.title, note = quality.limits?.qualityNote) {
        quality.automatic?.let { automatic ->
            OptionButton(AUTOMATIC_QUALITY, isAutomatic, detail = automatic.detail, onClick = onSelectAutomatic)
        }
        if (quality.limits?.maxBitrate == null) {
            OptionButton("Original", isSelected = quality.selected == null && !isAutomatic, detail = quality.original?.label) {
                onSelect(null)
            }
        }
        quality.options.forEach { option ->
            OptionButton(option.label, isSelected = option == quality.selected && !isAutomatic) { onSelect(option) }
        }
    }
}

@Composable
private fun SubtitleTiming(
    tracks: PlayerTracks.State,
    onChange: (Duration) -> Unit,
) {
    val shown = tracks.shownSubtitles ?: return
    if (shown.isImage) {
        P({ classes("as-player-menu-note") }) { Text(BURNED_SUBTITLES) }
        return
    }
    val title = "Subtitle timing"
    val delay = tracks.subtitleDelay
    Div({
        classes("as-player-delay")
        attr("role", "group")
        attr("aria-label", title)
    }) {
        Div({ classes("as-player-delay-title") }) {
            Div {
                Div { Text(title) }
                Div({
                    classes("as-player-option-detail")
                    attr("aria-live", "polite")
                }) { Text(delay.delayLabel) }
            }
            DelayButton("Reset", "$title: Reset") { onChange(ZERO) }
        }
        Div({ classes("as-player-delay-steps") }) {
            DELAY_STEPS.forEach { step ->
                DelayButton(step.delayStepLabel, "$title: ${step.delayLabel}") { onChange(delay + step) }
            }
        }
    }
}

@Composable
private fun DelayButton(
    label: String,
    description: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-step")
        attr("type", "button")
        attr("aria-label", description)
        onClick { onClick() }
    }) { Text(label) }
}

/** @param hasTitle otherwise the panel already shows it. */
@Composable
private fun OptionList(
    title: String,
    hasTitle: Boolean = false,
    note: String? = null,
    content: @Composable () -> Unit,
) {
    Div({
        attr("role", "radiogroup")
        attr("aria-label", title)
        note?.let { attr("aria-describedby", "as-player-note") }
        moveFocusWithArrows()
    }) {
        if (hasTitle) H2 { Text(title) }
        note?.let {
            P({
                id("as-player-note")
                classes("as-player-menu-note")
            }) { Text(it) }
        }
        content()
    }
}

private fun AttrsScope<*>.moveFocusWithArrows() {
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
}

/** One of several, of which exactly one is selected. */
@Composable
private fun OptionButton(
    label: String,
    isSelected: Boolean,
    detail: String? = null,
    isEnabled: Boolean = true,
    picture: ByteArray? = null,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-option")
        attr("type", "button")
        attr("role", "radio")
        attr("aria-checked", isSelected.toString())
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) {
        BiIcon("bi-check-lg")
        if (picture != null) Img(src = remember(picture) { picture.toImageUrl() }, alt = "") { classes("as-player-option-picture") }
        OptionText(label, detail)
    }
}

/** Opens or changes something, [end] shows its state. */
@Composable
private fun ActionButton(
    label: String,
    icon: String,
    detail: String? = null,
    attrs: AttrsScope<*>.() -> Unit = {},
    end: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-option")
        attr("type", "button")
        attrs()
        onClick { onClick() }
    }) {
        BiIcon(icon)
        OptionText(label, detail)
        end()
    }
}

@Composable
private fun OptionText(
    label: String,
    detail: String?,
) {
    Div({ classes("as-player-option-text") }) {
        Div { Text(label) }
        detail?.let { Div({ classes("as-player-option-detail") }) { Text(it) } }
    }
}
