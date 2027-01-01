/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import androidx.compose.runtime.*
import anystream.components.ControlSelect
import anystream.components.DialogFrame
import anystream.components.IconButton
import anystream.presentation.music.MusicQueue
import anystream.ui.music.visualizer.*
import anystream.util.formatted
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event

private enum class Panel { Settings, Lyrics, Queue }

internal class VisualSettings {
    private fun read(
        key: String,
        range: IntRange,
        fallback: Int,
    ) = runCatching { window.localStorage.getItem("music.visualizer.$key")?.toIntOrNull() }.getOrNull()?.takeIf { it in range } ?: fallback

    var scene by mutableStateOf(read("scene", titles.indices, DEFAULT_SCENE))
    var palette by mutableStateOf(read("palette", palettes.indices, 0))
    var mode by mutableStateOf(Detail.Mode.entries[read("detail", Detail.Mode.entries.indices, 0)])
    var awake by mutableStateOf(read("awake", 0..1, 1) == 1)
    val detail by derivedStateOf { Detail(mode) }

    fun save() {
        try {
            val storage = window.localStorage
            storage.setItem("music.visualizer.scene", scene.toString())
            storage.setItem("music.visualizer.palette", palette.toString())
            storage.setItem("music.visualizer.detail", mode.ordinal.toString())
            storage.setItem("music.visualizer.awake", if (awake) "1" else "0")
        } catch (_: Throwable) {
            // Private browsing can disable storage. Settings still apply to the open player.
        }
    }
}

@Composable
private fun Settings(settings: VisualSettings) {
    Div({ classes("as-stage-settings") }) {
        ControlSelect("Scene", titles.mapIndexed { i, name -> i to name }, settings.scene) { settings.scene = it }
        ControlSelect("Color", palettes.mapIndexed { i, name -> i to name }, settings.palette) { settings.palette = it }
        ControlSelect("Detail", Detail.Mode.entries.map { it to it.name }, settings.mode) { settings.mode = it }
        if (window.navigator.asDynamic().wakeLock != null) {
            ControlSelect("Keep screen awake", listOf(true to "On", false to "Off"), settings.awake) { settings.awake = it }
        }
    }
}

@Composable
private fun ScreenWakeLock() {
    DisposableEffect(Unit) {
        val api = window.navigator.asDynamic().wakeLock
        var lock: dynamic = null
        var disposed = false

        fun request() {
            if (api != null && document.asDynamic().hidden == false && lock == null) {
                api
                    .request("screen")
                    .then { granted: dynamic ->
                        if (disposed || document.asDynamic().hidden == true || lock != null) granted.release() else lock = granted
                    }.catch { _: dynamic -> Unit }
            }
        }
        val listener: (Event) -> Unit = {
            if (document.asDynamic().hidden == true) {
                lock?.release()
                lock = null
            } else {
                request()
            }
        }
        request()
        document.addEventListener("visibilitychange", listener)
        onDispose {
            disposed = true
            document.removeEventListener("visibilitychange", listener)
            lock?.release()
        }
    }
}

@Composable
internal fun MusicStage(
    player: MusicPlayer,
    queue: MusicQueue,
    collapse: () -> Unit,
) {
    val track = queue.current
    val book = player.book
    val settings = remember { VisualSettings() }
    var panel by remember(book?.book?.id) { mutableStateOf<Panel?>(null) }
    var visual by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    var idle by remember { mutableStateOf(false) }
    var timer by remember { mutableStateOf(0) }
    var container by remember { mutableStateOf<HTMLElement?>(null) }

    fun activity() {
        idle = false
        window.clearTimeout(timer)
        if (full) timer = window.setTimeout({ idle = true }, 3500)
    }

    fun fullscreen(value: Boolean) {
        container?.focus()
        full = value
        panel = null
        activity()
        if (value && document.fullscreenEnabled) {
            container?.asDynamic()?.requestFullscreen()?.catch { _: dynamic -> Unit }
        } else if (!value && document.fullscreenElement === container && container != null) {
            document.exitFullscreen()
        }
    }

    fun toggle() {
        if (full) fullscreen(false)
        panel = null
        unavailable = false
        visual = !visual
        if (visual) {
            try {
                player.spectrum.enable()
            } catch (error: Throwable) {
                console.warn(error)
                unavailable = true
                visual = false
            }
        }
    }

    fun close() {
        when {
            panel != null -> panel = null
            full -> fullscreen(false)
            else -> collapse()
        }
    }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = {
            if (document.fullscreenElement == null) full = false
        }
        document.addEventListener("fullscreenchange", listener)
        onDispose {
            window.clearTimeout(timer)
            document.removeEventListener("fullscreenchange", listener)
        }
    }
    LaunchedEffect(settings.scene, settings.palette, settings.mode, settings.awake) { settings.save() }
    if (settings.awake && player.isPlaying) ScreenWakeLock()
    DialogFrame("Now playing", ::close, { classes("as-music-stage") }) {
        Div({
            classes("as-stage")
            attr("tabindex", "-1")
            if (full) classes("is-full")
            if (visual) classes("is-visual")
            if (idle && full && panel == null && player.isPlaying) classes("is-idle")
            onMouseMove { if (full) activity() }
            onTouchStart { if (full) activity() }
            onKeyDown {
                if (full) activity()
                if (visual && panel == null && it.target !is HTMLInputElement && !it.altKey && !it.metaKey && !it.ctrlKey) {
                    when (it.key) {
                        "ArrowUp", "ArrowDown" -> {
                            it.preventDefault()
                            settings.palette = (settings.palette + if (it.key == "ArrowUp") 1 else -1).mod(palettes.size)
                        }

                        "ArrowLeft", "ArrowRight" -> {
                            it.preventDefault()
                            settings.scene = (settings.scene + if (it.key == "ArrowRight") 1 else -1).mod(titles.size)
                        }
                    }
                }
            }
            onClick { if (full) activity() }
            ref {
                container = it
                onDispose { container = null }
            }
        }) {
            Div({ classes("as-stage-backdrop") }) { key(track.coverId) { Cover(track.coverId, 256) } }
            Div({ classes("as-stage-art") }) {
                key(track.coverId) { Cover(track.coverId, 960) }
                var mounted by remember { mutableStateOf(false) }
                LaunchedEffect(visual) {
                    if (!visual) delay(350)
                    mounted = visual
                }
                if (mounted) {
                    Canvas({
                        attr("aria-hidden", "true")
                        ref { canvas ->
                            val renderer = WebVisualizer(canvas, player, settings) {
                                if (full) fullscreen(false)
                                visual = false
                                mounted = false
                                unavailable = true
                            }
                            onDispose { renderer.close() }
                        }
                    })
                }
                if (!full) {
                    Button({
                        attr("aria-label", if (visual) "Show album art" else "Show visualizer")
                        onClick { toggle() }
                    })
                }
            }
            if (!full) {
                Div({ classes("as-stage-header") }) {
                    IconButton("bi-chevron-down", "Collapse player") { collapse() }
                    Span { Text("Now playing") }
                    IconButton("bi-soundwave", "Toggle visualizer", isActive = visual) { toggle() }
                    IconButton("bi-sliders", "Visualizer settings") {
                        if (!visual) toggle()
                        if (visual) panel = Panel.Settings
                    }
                    if (visual) IconButton("bi-fullscreen", "Fullscreen visualizer") { fullscreen(true) }
                }
            }
            Div({ classes("as-stage-info") }) {
                key(track.id, track.coverId) {
                    Div({ classes("as-stage-track") }) {
                        if (full) Cover(track.coverId, 144)
                        Div({ classes("as-music-names") }) {
                            H2 { Text(track.title) }
                            Div({ classes("as-stage-artist") }) { if (book == null) Text(track.artist) else ChapterName(player, book) }
                            if (!full && track.album.isNotBlank()) Div({ classes("as-music-muted") }) { Text(track.album) }
                        }
                    }
                }
                if (unavailable || player.errorMessage != null) {
                    Div({
                        classes("as-music-error")
                        attr("role", "alert")
                    }) {
                        Text(player.errorMessage ?: "Visualizer unavailable. Check WebGL and audio support in your browser.")
                    }
                }
                Div({ classes("as-stage-controls") }) {
                    SeekInput(player)
                    Div({ classes("as-stage-time") }) {
                        Span { Text(player.shownPosition.formatted()) }
                        Span { Text(player.shownDuration.formatted()) }
                    }
                    Div({ classes("as-music-buttons") }) {
                        if (book == null) TrackControls(player, queue) else BookControls(player, book)
                        if (full) {
                            IconButton("bi-sliders", "Visualizer settings") { panel = Panel.Settings }
                            IconButton("bi-fullscreen-exit", "Exit fullscreen") { fullscreen(false) }
                            IconButton("bi-x-lg", "Close visualizer") { toggle() }
                        }
                    }
                    if (!full) {
                        Div({ classes("as-music-extras") }) {
                            if (book == null) {
                                IconButton("bi-chat-square-quote", "Lyrics") { panel = Panel.Lyrics }
                            } else {
                                BookOptions(player, book)
                            }
                            if (book == null || book.chapters.isNotEmpty()) {
                                IconButton("bi-list-ul", if (book == null) "Queue" else "Chapters") { panel = Panel.Queue }
                            }
                            if (player.canChangeVolume) Volume(player)
                        }
                    }
                }
            }
            panel?.let { shown ->
                val title = when (shown) {
                    Panel.Settings -> "Visualizer settings"
                    Panel.Lyrics -> "Lyrics"
                    Panel.Queue -> if (book == null) "Queue" else "Chapters"
                }
                Div({
                    classes("as-stage-scrim")
                    onClick { close() }
                })
                DisposableEffect(shown) {
                    val opener = document.activeElement as? HTMLElement
                    val panelElement = container?.querySelector(".as-music-panel")
                    (panelElement?.querySelector("button") as? HTMLElement)?.focus()
                    onDispose { if (opener?.isConnected == true) opener.focus() }
                }
                PanelFrame(title, ::close) {
                    when (shown) {
                        Panel.Settings -> Settings(settings)
                        Panel.Queue -> QueuePanel(player, queue)
                        Panel.Lyrics -> LyricsPanel(player)
                    }
                }
            }
        }
    }
}
