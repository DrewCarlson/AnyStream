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
package anystream.ui.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import anystream.client.AutomaticQuality
import anystream.client.PlayerTracks
import anystream.client.SkipMode
import anystream.client.api.ChannelStep
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.PlaybackLimits
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import anystream.models.api.CinemaVideo
import anystream.models.api.OnlineSubtitle
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.BURNED_SUBTITLES
import anystream.presentation.player.PlayNext
import anystream.presentation.player.STILL_WATCHING
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.StillWatching
import anystream.presentation.player.UpNextOffer
import anystream.presentation.subtitles.SubtitleFinderModel
import anystream.ui.theme.AppTheme
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun episode(number: Int) = PlayNext(MediaLinkId("$number"), "S1 E$number · Episode $number")

private const val PLAY_NEXT = "Play now"
private const val SKIP_INTRO = "Skip intro"
private const val NEXT_EPISODE = "Next episode"

private val MARKERS = listOf(
    MediaMarker(MediaMarkerType.INTRO, 9.minutes, 11.minutes),
    MediaMarker(MediaMarkerType.CREDITS, 38.minutes, 40.minutes),
)

/** Runs in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlayerScreenFixture(
    width: Int = 640,
    height: Int = 360,
    density: Density = Density(1f),
    isTelevision: Boolean = false,
    skipMode: SkipMode = SkipMode.BUTTON,
    isScreenReaderOn: Boolean = false,
    episodes: AdjacentEpisodes = AdjacentEpisodes(episode(1), episode(3)),
    continueWatching: List<MediaCardModel> = emptyList(),
    val player: StubPlayerHandle = StubPlayerHandle(),
    subtitleFinder: SubtitleFinderModel = SubtitleFinderModel(),
    onShowDevices: (() -> Unit)? = null,
    onReportProblem: (() -> Unit)? = null,
    hasCenteredButtons: Boolean = false,
    insets: WindowInsets = WindowInsets(0, 0, 0, 0),
    trailers: List<CinemaVideo> = emptyList(),
    channels: ChannelSource? = null,
) : AutoCloseable {
    var closes = 0
    val playedOthers = mutableListOf<MediaLinkId>()

    /** Where it is drawn, and how often it was created. */
    var picture = Rect.Zero
    var pictures = 0
    val playedEpisodes = mutableListOf<MediaLinkId>()
    private val scheduler = TestCoroutineScheduler()
    private val timerScope = CoroutineScope(StandardTestDispatcher(scheduler))
    val sleepTimer = SleepTimer(timerScope, onSleep = player::pause)
    val nextOffer = UpNextOffer()
    private val intro = if (trailers.isEmpty()) null else CinemaIntro(timerScope, player, findVideos = { trailers })
    val channel = channels?.let {
        ChannelPlayer(timerScope, player, it, StillWatching(), sleep = player::pause, onLoad = {}, onClose = { closes++ })
    }
    var inputs = 0
    var automaticStarts = 0
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    val scene = ImageComposeScene(width, height, density, coroutineContext = StandardTestDispatcher(scheduler)) {
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            AppTheme(isTelevision) {
                val trailer = intro?.current
                PlayerScreen(
                    playerHandle = player,
                    mediaLinkId = trailer?.mediaLinkId ?: PLAYED_LINK,
                    title = "The Show · S1 · E2",
                    episodes = episodes,
                    onClose = { closes++ },
                    onPlayEpisode = { playedEpisodes += it },
                    onPlayOther = { playedOthers += it },
                    onStartNext = {
                        playedEpisodes += it
                        automaticStarts++
                    },
                    onInput = { inputs++ },
                    continueWatching = continueWatching,
                    sleepTimer = sleepTimer,
                    nextOffer = nextOffer,
                    skipMode = skipMode,
                    intro = intro.takeIf { trailer != null },
                    channel = channel,
                    onShowDevices = onShowDevices,
                    onReportProblem = onReportProblem,
                    hasCenteredButtons = hasCenteredButtons,
                    insets = insets,
                    isTelevision = isTelevision,
                    isScreenReaderOn = isScreenReaderOn,
                    subtitleFinder = { onDone -> subtitleFinder.copy(onDownload = { onDone() }) },
                ) {
                    LaunchedEffect(Unit) { pictures++ }
                    Box(Modifier.fillMaxSize().onGloballyPositioned { picture = it.boundsInRoot() })
                }
            }
        }
    }

    init {
        intro?.start(PLAYED_LINK)
        channel?.watch(tvPlayback(PLAYED_LINK.value.toInt()))
        advance(500.milliseconds)
    }

    fun advance(time: Duration) {
        val end = scheduler.currentTime + time.inWholeMilliseconds
        while (scheduler.currentTime < end) {
            scheduler.advanceTimeBy(20)
            scheduler.runCurrent()
            scene.render(scheduler.currentTime * 1_000_000).close()
        }
    }

    fun press(
        first: Key,
        second: Key? = null,
        third: Key? = null,
    ) = listOfNotNull(first, second, third).forEach { key ->
        scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyDown))
        advance(40.milliseconds)
        scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyUp))
        advance(40.milliseconds)
    }

    fun send(
        type: PointerEventType,
        position: Offset,
        pointer: PointerType = PointerType.Mouse,
    ) {
        scene.sendPointerEvent(type, position, timeMillis = scheduler.currentTime, type = pointer)
        advance(40.milliseconds)
    }

    fun click(
        position: Offset,
        pointer: PointerType = PointerType.Mouse,
    ) {
        send(PointerEventType.Press, position, pointer)
        send(PointerEventType.Release, position, pointer)
    }

    val nodes: List<SemanticsNode>
        get() {
            fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }
            return scene.semanticsOwners.flatMap { it.rootSemanticsNode.all() }
        }

    val SemanticsNode.name: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
            ?: config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text

    val names: List<String> get() = nodes.mapNotNull { it.name }

    val focused: String?
        get() = nodes.find { it.config.getOrNull(SemanticsProperties.Focused) == true }?.name

    /** The options are in the same row as the play button, which gets the focus first. */
    fun focusOptions() {
        press(Key.DirectionDown)
        repeat(4) { if (focused != PLAYBACK_OPTIONS) press(Key.DirectionRight) }
        focused shouldBe PLAYBACK_OPTIONS
    }

    val areControlsVisible: Boolean get() = "Go back 10 seconds" in names

    fun boundsOf(name: String): Rect = nodes.first { it.name == name }.boundsInRoot

    override fun close() {
        timerScope.cancel()
        scene.close()
        scheduler.runCurrent()
    }
}

class PlayerScreenTest :
    FunSpec({
        test("a remote control shows the controls with the focus on play, and every key keeps them") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.advance(6.seconds)
                screen.areControlsVisible shouldBe false

                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Pause"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Go forward 10 seconds"
                screen.press(Key.DirectionCenter)
                screen.player.calls shouldBe listOf("forward")
                repeat(4) {
                    screen.advance(3.seconds)
                    screen.press(Key.DirectionLeft, Key.DirectionRight)
                }
                screen.areControlsVisible shouldBe true
                screen.focused shouldBe "Go forward 10 seconds"

                screen.advance(7.seconds)
                screen.areControlsVisible shouldBe false
                // The focus is back on the picture.
                screen.press(Key.DirectionCenter)
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.player.calls shouldBe listOf("forward")
            }
        }

        test("the controls appear when the system pauses, and stay until it plays again") {
            PlayerScreenFixture().use { screen ->
                screen.advance(6.seconds)
                screen.areControlsVisible shouldBe false

                screen.player.pause()
                screen.advance(20.seconds)
                screen.areControlsVisible shouldBe true

                screen.player.play()
                screen.advance(6.seconds)
                screen.areControlsVisible shouldBe false
            }
        }

        test("the controls are there when the small window was closed") {
            PlayerScreenFixture().use { screen ->
                screen.advance(6.seconds)
                screen.player.isInPictureInPicture.value = true
                screen.advance(1.seconds)
                screen.player.pause()
                screen.advance(1.seconds)
                screen.areControlsVisible shouldBe false

                screen.player.isInPictureInPicture.value = false
                screen.advance(1.seconds)
                screen.areControlsVisible shouldBe true
            }
        }

        test("the screen stays on only while the video plays here") {
            PlayerHandle.State.entries.filter { keepsScreenOn(true, isInterrupted = false, it, isCasting = false) } shouldBe
                listOf(PlayerHandle.State.BUFFERING, PlayerHandle.State.READY)
            PlayerHandle.State.entries.forEach { state ->
                keepsScreenOn(playWhenReady = false, isInterrupted = false, state, isCasting = false) shouldBe false
                keepsScreenOn(playWhenReady = true, isInterrupted = true, state, isCasting = false) shouldBe false
                keepsScreenOn(playWhenReady = true, isInterrupted = false, state, isCasting = true) shouldBe false
                // A break of a channel.
                keepsScreenOn(playWhenReady = true, isInterrupted = false, state, isCasting = false, isWaiting = true) shouldBe true
                keepsScreenOn(playWhenReady = false, isInterrupted = false, state, isCasting = false, isWaiting = true) shouldBe false
            }
        }

        test("everything can be reached with the arrows") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.player.pause()
                screen.player.tracksFlow.value = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac"), AudioTrack(1, "ac3")))
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Position"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe CLOSE_PLAYER
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Position"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Play"
                val reached = mutableSetOf<String?>()
                repeat(3) {
                    screen.press(Key.DirectionRight)
                    reached += screen.focused
                }
                reached.shouldContainAll("Go forward 10 seconds", PLAYBACK_OPTIONS)
            }
        }

        test("other devices are only offered when the server knows them") {
            val name = "Devices and watch together"
            PlayerScreenFixture().use { it.names shouldNotContain name }
            var requests = 0
            PlayerScreenFixture(onShowDevices = { requests++ }).use { screen ->
                screen.click(screen.boundsOf(name).center)
                requests shouldBe 1
            }
        }

        test("a problem is reported from the options, which are closed then") {
            var reports = 0
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540, onReportProblem = { reports++ }).use { screen ->
                screen.names shouldNotContain REPORT_PROBLEM
                screen.press(Key.Menu)
                screen.advance(500.milliseconds)
                repeat(6) { if (screen.focused != REPORT_PROBLEM) screen.press(Key.DirectionDown) }
                screen.press(Key.DirectionCenter)
                reports shouldBe 1
                screen.advance(500.milliseconds)
                screen.names shouldNotContain REPORT_PROBLEM
            }
        }

        test("a chapter is chosen with a remote control, back leads to the options") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.press(Key.Menu)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain CHAPTERS
                screen.press(Key.Back)
                screen.player.markersFlow.value = listOf(
                    MediaMarker(MediaMarkerType.CHAPTER, ZERO, 8.minutes, "Opening"),
                    MediaMarker(MediaMarkerType.CHAPTER, 8.minutes, 20.minutes),
                    MediaMarker(MediaMarkerType.CHAPTER, 20.minutes, 40.minutes, "Finale"),
                )
                screen.press(Key.Menu)
                screen.advance(500.milliseconds)

                fun openChapters() {
                    repeat(6) { if (screen.focused != CHAPTERS) screen.press(Key.DirectionUp) }
                    screen.focused shouldBe CHAPTERS
                    screen.press(Key.DirectionCenter)
                    screen.advance(500.milliseconds)
                    screen.focused shouldBe "Chapter 2"
                }
                openChapters()
                screen.press(Key.Back)
                screen.advance(500.milliseconds)
                screen.names shouldContain PLAYBACK_OPTIONS
                openChapters()
                screen.press(Key.DirectionDown, Key.DirectionCenter)
                screen.player.seeks shouldBe listOf(20.minutes)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain CHAPTERS
            }
        }

        test("two taps at a side seek there, and every further one adds to it") {
            PlayerScreenFixture().use { screen ->
                fun tap(x: Float) {
                    screen.click(Offset(x, 150f), PointerType.Touch)
                    screen.advance(60.milliseconds)
                }
                screen.advance(6.seconds)
                repeat(3) { tap(600f) }
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(10.minutes + 20.seconds)
                screen.areControlsVisible shouldBe false

                screen.advance(1.seconds)
                repeat(2) { tap(40f) }
                screen.advance(1.seconds)
                screen.player.seeks.last() shouldBe 10.minutes + 10.seconds
                screen.closes shouldBe 0
            }
        }

        test("the buttons for fingers are in the middle of the picture, and keys reach them too") {
            PlayerScreenFixture(hasCenteredButtons = true).use { screen ->
                ((screen.boundsOf("Pause").center - Offset(320f, 180f)).getDistance() < 2f) shouldBe true
                screen.press(Key.DirectionDown)
                screen.advance(200.milliseconds)
                screen.focused shouldBe "Pause"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Position"
                screen.advance(7.seconds)
                screen.areControlsVisible shouldBe false
                screen.press(Key.DirectionRight)
                screen.names shouldContain "Position"
                screen.areControlsVisible shouldBe false
            }
        }

        test("the play button and the spinner around it are in the middle of the window, whatever is at its edges") {
            val cutouts = listOf(
                WindowInsets(0, 0, 0, 0),
                WindowInsets(left = 60, top = 0, right = 0, bottom = 21),
                WindowInsets(left = 0, top = 24, right = 48, bottom = 0),
            )
            val sizes = listOf(640 to 360, 891 to 411, 360 to 780, 320 to 568, 260 to 400)
            val allEpisodes = listOf(AdjacentEpisodes(), AdjacentEpisodes(next = episode(3)), AdjacentEpisodes(episode(1), episode(3)))
            cutouts.forEach { insets ->
                sizes.forEach { (width, height) ->
                    allEpisodes.forEach { episodes ->
                        val fixture = PlayerScreenFixture(width, height, episodes = episodes, hasCenteredButtons = true, insets = insets)
                        fixture.use { screen ->
                            withClue("$width x $height, $insets, $episodes") {
                                screen.player.stateFlow.value = PlayerHandle.State.BUFFERING
                                screen.advance(300.milliseconds)
                                val middle = Offset(width / 2f, height / 2f)
                                val play = screen.boundsOf("Pause").center
                                val spinner = screen.boundsOf(LOADING)
                                ((play - middle).getDistance() <= 1f) shouldBe true
                                ((spinner.center - play).getDistance() <= 1f) shouldBe true
                                (spinner.width > screen.boundsOf("Pause").width) shouldBe true
                                val back = screen.boundsOf("Go back 10 seconds").center
                                val forward = screen.boundsOf("Go forward 10 seconds").center
                                (abs((back + forward).x / 2 - play.x) <= 1f) shouldBe true
                                back.y shouldBe forward.y
                            }
                        }
                    }
                }
            }
        }

        test("the buttons for fingers avoid a camera cutout, and the spinner stays without them") {
            val insets = WindowInsets(left = 60, top = 0, right = 0, bottom = 0)
            PlayerScreenFixture(hasCenteredButtons = true, insets = insets).use { screen ->
                (screen.boundsOf("Previous episode, S1 E1 · Episode 1").left >= 60f) shouldBe true
                (screen.boundsOf("Position").left >= 60f) shouldBe true
                screen.player.stateFlow.value = PlayerHandle.State.BUFFERING
                screen.advance(7.seconds)
                screen.areControlsVisible shouldBe false
                screen.boundsOf(LOADING).center shouldBe Offset(320f, 180f)
            }
        }

        test("left and right show only the position and seek once") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.advance(6.seconds)
                screen.press(Key.DirectionRight, Key.DirectionRight, Key.DirectionRight)
                screen.advance(300.milliseconds)
                screen.names shouldContain "Position"
                screen.areControlsVisible shouldBe false
                screen.names shouldContain "10:30"
                screen.player.seeks.shouldBeEmpty()
                screen.advance(700.milliseconds)
                screen.player.seeks shouldBe listOf(10.minutes + 30.seconds)
                screen.advance(3.seconds)
                screen.names shouldNotContain "Position"

                // OK doesn't wait.
                screen.press(Key.DirectionLeft, Key.DirectionCenter)
                screen.player.seeks.last() shouldBe 10.minutes + 20.seconds
                screen.player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("the buttons stay hidden while the position moves out of the picture") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.advance(6.seconds)
                screen.press(Key.DirectionRight)
                screen.names shouldContain "Position"
                repeat(200) {
                    screen.advance(20.milliseconds)
                    screen.areControlsVisible shouldBe false
                }
                screen.names shouldNotContain "Position"
            }
        }

        test("the seek bar moves with the arrows while it has the focus") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.press(Key.DirectionUp, Key.DirectionUp)
                screen.focused shouldBe "Position"
                screen.press(Key.DirectionLeft, Key.DirectionLeft)
                screen.focused shouldBe "Position"
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(9.minutes + 40.seconds)
            }
        }

        test("back closes the options, then the controls, then the player") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.tracksFlow.value =
                    PlayerTracks.State(audio = listOf(AudioTrack(0, "aac"), AudioTrack(1, "ac3")), audioTrack = 1)
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.names shouldContain "Audio"
                screen.areControlsVisible shouldBe false
                // The selected track.
                screen.press(Key.DirectionCenter)
                screen.player.calls shouldBe listOf("audio 1")
                screen.press(Key.DirectionUp, Key.DirectionCenter)
                screen.player.calls shouldBe listOf("audio 1", "audio 0")

                screen.press(Key.Back)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain "Audio"
                screen.focused shouldBe "Pause"
                screen.press(Key.Escape)
                screen.advance(1.seconds)
                screen.areControlsVisible shouldBe false
                screen.closes shouldBe 0
                screen.press(Key.Back)
                screen.closes shouldBe 1
            }
        }

        test("subtitles are found with a remote control, back and a download return to the options") {
            val finder = SubtitleFinderModel(
                language = "eng",
                languages = listOf("deu" to "German", "eng" to "English"),
                results = listOf(OnlineSubtitle("provider", "1", "eng", "Release")),
            )
            PlayerScreenFixture(isTelevision = true, height = 540, subtitleFinder = finder).use { screen ->
                screen.player.tracksFlow.value = PlayerTracks.State(
                    audio = listOf(AudioTrack(0, "aac")),
                    audioTrack = 0,
                    subtitles = listOf(SubtitleTrack("one", "subrip", "eng")),
                    canFindSubtitles = true,
                )
                screen.focusOptions()

                fun openFinder() {
                    screen.press(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown)
                    screen.focused shouldBe "Find subtitles…"
                    screen.press(Key.DirectionCenter)
                    screen.advance(500.milliseconds)
                    screen.focused shouldBe "Language"
                }
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                openFinder()
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "English"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Language"
                screen.press(Key.Back)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Audio"

                openFinder()
                screen.press(Key.DirectionDown, Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Audio"
                screen.closes shouldBe 0
            }
        }

        test("subtitles are also found for a video without any tracks") {
            listOf(true, false).forEach { canFind ->
                PlayerScreenFixture(isTelevision = true, height = 540).use { screen ->
                    screen.player.tracksFlow.value = PlayerTracks.State(canFindSubtitles = canFind)
                    screen.focusOptions()
                    screen.press(Key.DirectionCenter)
                    screen.advance(1.seconds)
                    ("Find subtitles…" in screen.names) shouldBe canFind
                    (screen.focused != null) shouldBe true
                }
            }
        }

        test("night mode is a choice of its own") {
            PlayerScreenFixture().use { screen ->
                screen.player.nightModeFlow.value = false
                screen.advance(100.milliseconds)
                screen.click(screen.boundsOf(PLAYBACK_OPTIONS).center)
                screen.advance(1.seconds)

                fun row() = screen.nodes.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox }
                row().config[SemanticsProperties.ToggleableState] shouldBe ToggleableState.Off
                (row().boundsInRoot.height >= 48f) shouldBe true
                screen.click(row().boundsInRoot.center)
                screen.player.calls shouldBe listOf("night mode true")
                screen.player.nightModeFlow.value = true
                screen.advance(100.milliseconds)
                row().config[SemanticsProperties.ToggleableState] shouldBe ToggleableState.On
            }
        }

        test("night mode can be turned off with a remote control before the tracks are known") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.player.nightModeFlow.value = true
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                // The options start at the speed.
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Night mode"
                screen.press(Key.DirectionCenter)
                screen.player.calls shouldBe listOf("night mode false")
            }
        }

        test("text subtitles can be shown later or earlier with a remote control") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.player.tracksFlow.value =
                    PlayerTracks.State(subtitles = listOf(SubtitleTrack("text", "subrip", url = "/subtitles")), subtitleTrack = "text")
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.names shouldContain "No delay"
                screen.names shouldNotContain "Audio timing"

                // From the audio over the subtitles to the buttons below them.
                val later = "Subtitle timing: 0.1 s later"
                screen.press(Key.DirectionRight)
                repeat(4) { if (screen.focused?.startsWith("Subtitle timing") != true) screen.press(Key.DirectionDown) }
                repeat(4) { if (screen.focused == "Subtitle timing: Reset") screen.press(Key.DirectionDown) }
                repeat(4) {
                    val isBefore = screen.focused?.endsWith("earlier") == true
                    if (screen.focused != later) screen.press(if (isBefore) Key.DirectionRight else Key.DirectionLeft)
                }
                screen.press(Key.DirectionCenter, Key.DirectionCenter)
                screen.focused shouldBe later
                screen.names shouldContain "0.2 s later"
                screen.player.tracksFlow.value.subtitleDelay shouldBe 200.milliseconds
            }
        }

        test("the timing of images can't be changed, the one of the sound only when the player can do it") {
            PlayerScreenFixture(width = 960, height = 540).use { screen ->
                screen.player.tracksFlow.value = PlayerTracks.State(
                    subtitles = listOf(SubtitleTrack("image", "hdmv_pgs_subtitle", isImage = true)),
                    subtitleTrack = "image",
                    canBurnSubtitles = true,
                )
                screen.player.audioDelayFlow.value = ZERO
                screen.advance(100.milliseconds)
                screen.click(screen.boundsOf(PLAYBACK_OPTIONS).center)
                screen.advance(1.seconds)
                screen.names shouldContain BURNED_SUBTITLES
                screen.names shouldNotContain "Subtitle timing"
                val button = screen.boundsOf("Audio timing: 1 s earlier")
                (button.width >= 48f && button.height >= 48f) shouldBe true
                screen.click(button.center)
                screen.player.audioDelayFlow.value shouldBe (-1).seconds
                screen.advance(100.milliseconds)
                screen.click(screen.boundsOf("Audio timing: Reset").center)
                screen.player.audioDelayFlow.value shouldBe ZERO
            }
        }

        test("the options keep the focus when the tracks arrive or change with the episode") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Normal"

                val tracks = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac"), AudioTrack(1, "ac3")), audioTrack = 1)
                screen.player.tracksFlow.value = tracks
                screen.advance(200.milliseconds)
                screen.press(Key.DirectionUp, Key.DirectionCenter)
                screen.player.calls shouldBe listOf("audio 0")

                screen.player.tracksFlow.value = PlayerTracks.State()
                screen.advance(200.milliseconds)
                screen.focused shouldBe "Normal"
            }
        }

        test("back leaves the player at once on a phone, also after changing the volume") {
            PlayerScreenFixture().use { screen ->
                screen.press(Key.VolumeUp, Key.Back)
                screen.closes shouldBe 1
            }
        }

        test("what is up next takes the keys of a TV, and the small picture goes on in full size") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.press(Key.DirectionUp)
                screen.player.seekTo(37.minutes)
                screen.advance(1.seconds)
                screen.areControlsVisible shouldBe false
                screen.focused shouldBe PLAY_NEXT
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe KEEP_WATCHING
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.names shouldNotContain PLAY_NEXT
                screen.player.playWhenReadyFlow.value shouldBe true
                // The keys belong to the picture again.
                screen.press(Key.DirectionCenter)
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.player.play()
                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.advance(15.seconds)
                screen.playedEpisodes.shouldBeEmpty()

                screen.player.stateFlow.value = PlayerHandle.State.READY
                screen.player.seekTo(10.minutes)
                screen.advance(100.milliseconds)
                screen.player.seekTo(37.minutes)
                screen.advance(1.seconds)
                screen.press(Key.DirectionCenter)
                screen.playedEpisodes shouldBe listOf(MediaLinkId("3"))
            }
        }

        test("the picture moves into the corner while it goes on, and the next episode starts at the end") {
            PlayerScreenFixture().use { screen ->
                val full = screen.picture
                screen.player.seekTo(36.minutes - 1.seconds)
                screen.advance(1.seconds)
                screen.picture shouldBe full
                screen.player.seekTo(36.minutes)
                screen.advance(1.seconds)
                screen.names shouldContain "Up next"
                screen.picture shouldBe screen.boundsOf(KEEP_WATCHING)
                (screen.picture.width < full.width / 2 && screen.picture.left < 40f && screen.picture.top < 40f) shouldBe true
                screen.pictures shouldBe 1
                screen.player.playWhenReadyFlow.value shouldBe true
                screen.advance(15.seconds)
                screen.playedEpisodes.shouldBeEmpty()

                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.advance(9.seconds)
                screen.playedEpisodes.shouldBeEmpty()
                screen.advance(2.seconds)
                screen.playedEpisodes shouldBe listOf(MediaLinkId("3"))
                screen.automaticStarts shouldBe 1
                screen.inputs shouldBe 0
            }
        }

        test("the next episode waits for the user when nobody seems to be watching") {
            listOf(Key.DirectionCenter, Key.MediaPlay, Key.MediaPlayPause).forEach { key ->
                PlayerScreenFixture(isTelevision = true).use { screen ->
                    screen.player.stateFlow.value = PlayerHandle.State.ENDED
                    screen.advance(1.seconds)
                    screen.nextOffer.ask()
                    screen.advance(15.seconds)
                    screen.names shouldContain STILL_WATCHING
                    screen.focused shouldBe "Continue"
                    screen.playedEpisodes.shouldBeEmpty()
                    screen.inputs shouldBe 0

                    screen.press(key)
                    screen.playedEpisodes shouldBe listOf(MediaLinkId("3"))
                    screen.automaticStarts shouldBe 0
                    (screen.inputs > 0) shouldBe true
                    screen.player.seeks.shouldBeEmpty()
                }
            }
        }

        test("something else to continue with is played instead, also after a movie") {
            val others = listOf("a", "b").map { MediaCardModel(MetadataId(it), it, mediaLinkId = MediaLinkId("file-$it")) }
            listOf(AdjacentEpisodes(), AdjacentEpisodes(next = episode(3).copy(card = others[0]))).forEach { episodes ->
                PlayerScreenFixture(width = 960, height = 540, episodes = episodes, continueWatching = others).use { screen ->
                    screen.player.seekTo(37.minutes)
                    screen.advance(1.seconds)
                    (PLAY_NEXT in screen.names) shouldBe (episodes.next != null)
                    screen.names.count { it == "a" } shouldBe 1
                    screen.click(screen.boundsOf("b").center)
                    screen.playedOthers shouldBe listOf(MediaLinkId("file-b"))
                    screen.playedEpisodes.shouldBeEmpty()
                }
            }
        }

        test("the space bar still pauses next to what is up next, the arrows go there") {
            PlayerScreenFixture().use { screen ->
                screen.player.seekTo(39.minutes + 50.seconds)
                screen.advance(6.seconds)
                screen.press(Key.Spacebar)
                screen.playedEpisodes.shouldBeEmpty()
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.press(Key.Spacebar)
                screen.player.playWhenReadyFlow.value shouldBe true
                screen.press(Key.DirectionDown)
                screen.focused shouldBe PLAY_NEXT
                screen.playedEpisodes.shouldBeEmpty()
            }
        }

        fun PlayerScreenFixture.startIntro() {
            player.markersFlow.value = MARKERS
            player.seekTo(8.minutes)
            advance(6.seconds)
            names shouldNotContain SKIP_INTRO
            player.seekTo(9.minutes + 1.seconds)
            advance(500.milliseconds)
            names shouldContain SKIP_INTRO
        }

        test("an intro can be skipped by pressing OK, and the picture has the focus again") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.startIntro()
                screen.press(Key.DirectionCenter)
                screen.player.seeks shouldBe listOf(11.minutes)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain SKIP_INTRO
                screen.press(Key.DirectionCenter)
                screen.player.playWhenReadyFlow.value shouldBe false
            }
        }

        test("the button leaves after some seconds, and is a part of the controls until the intro is over") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.startIntro()
                screen.focused shouldBe SKIP_INTRO
                screen.advance(5.seconds)
                screen.names shouldContain SKIP_INTRO
                screen.advance(1.seconds)
                screen.names shouldNotContain SKIP_INTRO

                // The keys belong to the picture again, and the button doesn't take the focus from play.
                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                screen.names shouldContain SKIP_INTRO
                screen.focused shouldBe "Pause"
                screen.press(Key.DirectionUp, Key.DirectionUp)
                screen.focused shouldBe SKIP_INTRO
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Position"
                screen.press(Key.DirectionUp, Key.DirectionCenter)
                screen.player.seeks shouldBe listOf(11.minutes)
                screen.player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("the button of an intro leaves after its time when the recap before it was skipped from the controls") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.markersFlow.value = listOf(
                    MediaMarker(MediaMarkerType.RECAP, 9.minutes, 11.minutes),
                    MediaMarker(MediaMarkerType.INTRO, 11.minutes, 13.minutes),
                )
                screen.player.seekTo(9.minutes + 1.seconds)
                screen.advance(8.seconds)
                screen.names shouldNotContain "Skip recap"
                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                screen.press(Key.DirectionUp, Key.DirectionUp)
                screen.focused shouldBe "Skip recap"
                screen.press(Key.DirectionCenter)
                screen.player.seeks shouldBe listOf(11.minutes)
                screen.advance(1.seconds)
                screen.focused shouldBe SKIP_INTRO
                screen.advance(8.seconds)
                screen.names shouldNotContain SKIP_INTRO
            }
        }

        test("the arrows lead from skipping one trailer to skipping all of them") {
            val trailers = listOf("a", "b").map { CinemaVideo(MediaLinkId(it), it) }
            PlayerScreenFixture(isTelevision = true, trailers = trailers).use { screen ->
                screen.focused shouldBe "Skip"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Skip all"
                // The user has chosen it, so it waits.
                screen.advance(8.seconds)
                screen.focused shouldBe "Skip all"
                screen.player.seeks.shouldBeEmpty()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.player.calls shouldBe listOf("load a", "load ${PLAYED_LINK.value}")
            }
        }

        test("the button stays while a finger is on it") {
            PlayerScreenFixture().use { screen ->
                screen.startIntro()
                screen.advance(5.2.seconds)
                val button = screen.boundsOf(SKIP_INTRO).center
                screen.send(PointerEventType.Press, button, PointerType.Touch)
                screen.advance(1.seconds)
                screen.names shouldContain SKIP_INTRO
                screen.send(PointerEventType.Release, button, PointerType.Touch)
                screen.player.seeks shouldBe listOf(11.minutes)
            }
        }

        test("the button waits while the video is paused or the mouse is over it") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.startIntro()
                screen.press(Key.MediaPause)
                screen.advance(10.seconds)
                screen.press(Key.MediaPlay)
                screen.advance(5.2.seconds)
                screen.areControlsVisible shouldBe false
                screen.names shouldContain SKIP_INTRO
                screen.advance(1.seconds)
                screen.names shouldNotContain SKIP_INTRO
            }
            PlayerScreenFixture().use { screen ->
                screen.startIntro()
                val button = screen.boundsOf(SKIP_INTRO).center
                screen.send(PointerEventType.Move, button - Offset(1f, 0f))
                screen.send(PointerEventType.Move, button)
                screen.advance(1.seconds)
                screen.send(PointerEventType.Move, screen.boundsOf(SKIP_INTRO).center)
                screen.advance(10.seconds)
                screen.names shouldContain SKIP_INTRO
            }
        }

        test("the button is above the position and the subtitles are above the button") {
            listOf(false, true).forEach { isTelevision ->
                PlayerScreenFixture(isTelevision = isTelevision, width = 960, height = 540).use { screen ->
                    screen.player.cuesFlow.value = listOf(SubtitleCue(ZERO, 40.minutes, "A line of text"))
                    screen.startIntro()

                    fun checkPlace() {
                        val button = screen.boundsOf(SKIP_INTRO)
                        (screen.boundsOf("A line of text").bottom <= button.top) shouldBe true
                        (button.right <= 960f - 16f && button.bottom <= 540f - 16f) shouldBe true
                        button.height shouldBe 48f
                    }
                    checkPlace()
                    val hidden = screen.boundsOf(SKIP_INTRO)
                    screen.press(Key.DirectionDown)
                    screen.advance(500.milliseconds)
                    checkPlace()
                    val shown = screen.boundsOf(SKIP_INTRO)
                    (shown.bottom <= screen.boundsOf("Position").top) shouldBe true
                    // With a mouse it would move away from the pointer.
                    (shown.bottom < hidden.bottom) shouldBe isTelevision
                    shown.right shouldBe hidden.right
                }
            }
        }

        test("the space bar pauses while an intro can be skipped, enter skips it") {
            PlayerScreenFixture().use { screen ->
                screen.press(Key.DirectionDown)
                screen.startIntro()
                screen.focused shouldBe SKIP_INTRO
                screen.press(Key.Spacebar)
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.press(Key.Spacebar)
                screen.player.playWhenReadyFlow.value shouldBe true
                screen.player.seeks.shouldBeEmpty()
                screen.press(Key.Enter)
                screen.player.seeks shouldBe listOf(11.minutes)
            }
        }

        test("who watches the credits after all can still go to the next episode") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.seekTo(37.minutes)
                screen.advance(1.seconds)
                screen.press(Key.DirectionLeft, Key.DirectionCenter)
                screen.advance(6.seconds)
                screen.names shouldNotContain NEXT_EPISODE
                screen.press(Key.DirectionDown, Key.DirectionUp, Key.DirectionUp)
                screen.focused shouldBe NEXT_EPISODE
                screen.press(Key.DirectionCenter)
                screen.playedEpisodes shouldBe listOf(MediaLinkId("3"))
                screen.automaticStarts shouldBe 0
            }
        }

        test("other keys still work while an intro can be skipped") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.startIntro()
                screen.press(Key.DirectionRight)
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(9.minutes + 11.seconds)
                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                screen.names shouldContain SKIP_INTRO
                screen.focused shouldBe "Pause"
            }
        }

        test("skipping an intro replaces a position that keys have just chosen") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.startIntro()
                screen.press(Key.DirectionRight, Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(11.minutes)
            }
        }

        test("the buttons for 10 seconds continue from a position that keys have just chosen") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.press(Key.DirectionDown, Key.DirectionRight)
                screen.focused shouldBe "Go forward 10 seconds"
                screen.press(Key.MediaFastForward, Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.player.calls.shouldBeEmpty()
                screen.player.seeks shouldBe listOf(10.minutes + 20.seconds)
            }
        }

        test("a screen reader replaces a position that keys have just chosen") {
            PlayerScreenFixture(isScreenReaderOn = true).use { screen ->
                screen.press(Key.DirectionRight)
                val bar = screen.nodes.first { with(screen) { it.name } == "Position" }
                bar.config[SemanticsActions.SetProgress].action!!(0.5f)
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(20.minutes)
            }
        }

        test("an intro is skipped once by itself when the user wants that") {
            PlayerScreenFixture(skipMode = SkipMode.AUTOMATIC).use { screen ->
                screen.player.markersFlow.value = MARKERS
                screen.player.stateFlow.value = PlayerHandle.State.BUFFERING
                screen.player.seekTo(9.minutes)
                screen.advance(500.milliseconds)
                screen.player.seeks.shouldBeEmpty()
                screen.player.stateFlow.value = PlayerHandle.State.READY
                screen.advance(500.milliseconds)
                screen.player.seeks shouldBe listOf(11.minutes)
                screen.names shouldContain "Skipped intro"
                screen.names shouldNotContain SKIP_INTRO

                screen.player.seekTo(9.minutes + 5.seconds)
                screen.advance(500.milliseconds)
                screen.player.seeks shouldBe listOf(11.minutes)
                screen.names shouldNotContain "Skipped intro"
            }
        }

        test("skipping an intro automatically replaces a position that keys have just chosen") {
            PlayerScreenFixture(isTelevision = true, skipMode = SkipMode.AUTOMATIC).use { screen ->
                screen.player.markersFlow.value = MARKERS
                screen.player.seekTo(9.minutes - 400.milliseconds)
                screen.press(Key.DirectionRight)
                screen.player.seekTo(9.minutes)
                screen.advance(2.seconds)
                screen.player.seeks shouldBe listOf(11.minutes)
            }
        }

        test("the credits can be skipped while the player is buffering") {
            SkipMode.entries.minus(SkipMode.OFF).forEach { mode ->
                PlayerScreenFixture(isTelevision = true, skipMode = mode, episodes = AdjacentEpisodes()).use { screen ->
                    withClue(mode) {
                        screen.player.markersFlow.value = MARKERS
                        screen.advance(6.seconds)
                        screen.player.seekTo(38.minutes)
                        screen.advance(500.milliseconds)
                        screen.player.stateFlow.value = PlayerHandle.State.BUFFERING
                        screen.advance(500.milliseconds)
                        screen.focused shouldBe "Skip credits"
                        screen.press(Key.DirectionCenter)
                        screen.player.seeks shouldBe listOf(40.minutes)
                        screen.player.playWhenReadyFlow.value shouldBe true
                    }
                }
            }
        }

        test("the intro of an episode that started without the screen is skipped, too") {
            PlayerScreenFixture(skipMode = SkipMode.AUTOMATIC).use { screen ->
                screen.player.markersFlow.value = MARKERS
                screen.player.seekTo(9.minutes)
                screen.advance(500.milliseconds)
                // In the background nothing is composed, so this is still the prompt of the previous episode.
                screen.player.loadMediaLink(MediaLinkId("3"))
                screen.player.seekTo(ZERO)
                screen.advance(500.milliseconds)
                screen.player.seekTo(9.minutes)
                screen.advance(500.milliseconds)
                screen.player.seeks shouldBe listOf(11.minutes, 11.minutes)
            }
        }

        test("the credits are left to the next episode") {
            PlayerScreenFixture().use { screen ->
                screen.player.markersFlow.value = MARKERS
                screen.player.seekTo(38.minutes + 5.seconds)
                screen.advance(500.milliseconds)
                screen.names shouldContain PLAY_NEXT
                screen.names shouldNotContain "Skip credits"
            }
            PlayerScreenFixture(episodes = AdjacentEpisodes()).use { screen ->
                screen.player.markersFlow.value = MARKERS
                screen.player.seekTo(38.minutes + 5.seconds)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Skip credits"
            }
        }

        test("an error offers a retry to keys") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.errorMessageFlow.value = "It broke"
                screen.advance(500.milliseconds)
                screen.areControlsVisible shouldBe false
                screen.press(Key.DirectionCenter)
                screen.player.calls shouldBe listOf("retry")
                screen.advance(500.milliseconds)
                screen.press(Key.DirectionCenter)
                screen.player.playWhenReadyFlow.value shouldBe false
            }
        }

        fun PlayerScreenFixture.moveMouse() {
            // The first event only enters the window.
            send(PointerEventType.Move, Offset(20f, 20f))
            send(PointerEventType.Move, Offset(40f, 20f))
        }

        test("moving the mouse doesn't move the focus in an error") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.player.errorMessageFlow.value = "It broke"
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe CLOSE_PLAYER
                screen.moveMouse()
                screen.press(Key.DirectionDown)
                screen.focused shouldBe CLOSE_PLAYER
            }
        }

        test("moving the mouse doesn't move the focus in the options") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.tracksFlow.value = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac")), audioTrack = 0)
                screen.player.qualitiesFlow.value = PlayerHandle.Qualities(listOf(VideoQuality(720, 4_000_000)))
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.press(Key.DirectionDown, Key.DirectionDown)
                screen.focused shouldBe "Original"
                screen.moveMouse()
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Original"
                screen.player.calls shouldBe listOf("quality null")
            }
        }

        test("the options explain why the original can't be chosen") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                val best = VideoQuality(720, 4_000_000)
                val limits = PlaybackLimits(maxBitrate = 4_000_000, isRemote = true)
                screen.player.tracksFlow.value = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac")), audioTrack = 0)
                screen.player.qualitiesFlow.value = PlayerHandle.Qualities(listOf(best), selected = best, limits = limits)
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.names shouldContain limits.qualityNote
                screen.names shouldNotContain "Original"
                screen.press(Key.DirectionDown, Key.DirectionDown)
                screen.focused shouldBe best.label

                screen.player.qualitiesFlow.value = PlayerHandle.Qualities(limits = PlaybackLimits(allowsEncoding = false))
                screen.advance(500.milliseconds)
                screen.names shouldContain "Your account can only play original quality."
                screen.names shouldContain "Original"
            }
        }

        test("automatic quality can be chosen with a remote control") {
            PlayerScreenFixture(isTelevision = true).use { screen ->
                screen.player.tracksFlow.value = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac")), audioTrack = 0)
                screen.player.qualitiesFlow.value =
                    PlayerHandle.Qualities(listOf(VideoQuality(720, 4_000_000)), automatic = AutomaticQuality(isOn = false))
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                repeat(5) { if (screen.focused?.startsWith("Automatic") != true) screen.press(Key.DirectionDown) }
                screen.focused shouldBe "Automatic"
                screen.press(Key.DirectionCenter)
                screen.player.calls shouldBe listOf("automatic quality")
            }
        }

        test("keys still control the video after a click") {
            PlayerScreenFixture().use { screen ->
                screen.click(screen.boundsOf("Go forward 10 seconds").center)
                screen.player.calls shouldBe listOf("forward")
                screen.press(Key.Spacebar)
                screen.player.calls shouldBe listOf("forward")
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.press(Key.DirectionRight)
                screen.advance(1.seconds)
                screen.player.seeks.size shouldBe 1
            }
        }

        test("a finger shows and hides the controls, and using them keeps them") {
            PlayerScreenFixture().use { screen ->
                val empty = Offset(320f, 150f)
                screen.click(empty, PointerType.Touch)
                screen.advance(1.seconds)
                screen.areControlsVisible shouldBe false
                screen.click(empty, PointerType.Touch)
                screen.advance(1.seconds)
                repeat(4) {
                    screen.click(screen.boundsOf("Go back 10 seconds").center, PointerType.Touch)
                    screen.advance(3.seconds)
                }
                screen.player.calls shouldBe List(4) { "backward" }
                screen.areControlsVisible shouldBe true
                screen.advance(3.seconds)
                screen.areControlsVisible shouldBe false
            }
        }

        test("the end can be replayed") {
            PlayerScreenFixture(isTelevision = true, episodes = AdjacentEpisodes()).use { screen ->
                screen.advance(6.seconds)
                screen.player.seekTo(40.minutes)
                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.advance(10.seconds)
                screen.areControlsVisible shouldBe true
                screen.names shouldContain "Play"
                screen.press(Key.DirectionCenter)
                screen.player.seeks shouldBe listOf(ZERO)
                screen.player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("only the picture is shown in picture-in-picture") {
            PlayerScreenFixture().use { screen ->
                screen.player.isInPictureInPicture.value = true
                screen.player.seekTo(39.minutes + 50.seconds)
                screen.player.errorMessageFlow.value = "It broke"
                screen.advance(1.seconds)
                screen.names.shouldBeEmpty()
            }
        }

        test("the next episode starts by itself in picture-in-picture, also when the options were open") {
            PlayerScreenFixture().use { screen ->
                screen.player.qualitiesFlow.value = PlayerHandle.Qualities(listOf(VideoQuality(720, 4_000_000)))
                screen.advance(100.milliseconds)
                screen.click(screen.boundsOf(PLAYBACK_OPTIONS).center)
                screen.player.isInPictureInPicture.value = true
                screen.player.seekTo(40.minutes)
                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.advance(9.seconds)
                screen.names.shouldBeEmpty()
                screen.playedEpisodes.shouldBeEmpty()
                screen.advance(2.seconds)
                screen.playedEpisodes shouldBe listOf(MediaLinkId("3"))
            }
        }

        test("the speed and the sleep timer can be chosen before the tracks are known") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.focusOptions()
                screen.press(Key.DirectionCenter)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain "Audio"
                screen.press(Key.DirectionRight, Key.DirectionCenter)
                screen.player.speedFlow.value shouldBe 1.25f
                val times = SleepTime.entries.map { it.label } + "Off"
                repeat(3) { if (screen.focused !in times) screen.press(Key.DirectionDown) }
                repeat(4) { if (screen.focused != "Off") screen.press(Key.DirectionLeft) }
                screen.press(Key.DirectionRight, Key.DirectionCenter)
                screen.sleepTimer.state.value
                    ?.time shouldBe SleepTime.MINUTES_15
                screen.advance(100.milliseconds)
                val texts = screen.nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                texts.map { it.text } shouldContain "Pauses in 15 min"
            }
        }

        test("the sleep timer pauses the player, also while the next episode is about to start") {
            PlayerScreenFixture().use { screen ->
                screen.sleepTimer.choose(SleepTime.MINUTES_15)
                screen.advance(14.minutes + 55.seconds)
                screen.player.seekTo(40.minutes)
                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.advance(30.seconds)
                screen.player.playWhenReadyFlow.value shouldBe false
                screen.playedEpisodes.shouldBeEmpty()
                screen.names shouldContain PLAY_NEXT
            }
        }

        test("the controls stay while a screen reader is on") {
            PlayerScreenFixture(isScreenReaderOn = true).use { screen ->
                screen.advance(20.seconds)
                screen.areControlsVisible shouldBe true
                screen.press(Key.Escape)
                screen.closes shouldBe 1
            }
        }

        test("everything that can be pressed has a name, a role and room for a finger") {
            PlayerScreenFixture(isScreenReaderOn = true, width = 320, height = 640).use { screen ->
                screen.player.canSkipBackward.value = false
                screen.player.qualitiesFlow.value = PlayerHandle.Qualities(listOf(VideoQuality(720, 4_000_000)))
                screen.advance(100.milliseconds)
                val buttons = screen.nodes.filter { SemanticsActions.OnClick in it.config }
                buttons.size shouldBe 8
                buttons.forEach { button ->
                    withClue(with(screen) { button.name }) {
                        with(screen) { button.name.isNullOrBlank() } shouldBe false
                        (SemanticsProperties.Role in button.config) shouldBe true
                        val bounds = button.boundsInRoot
                        (bounds.width >= 48f && bounds.height >= 48f) shouldBe true
                        (bounds.left >= 0f && bounds.right <= 320f) shouldBe true
                    }
                }
                buttons.zipWithNext().none { (a, b) -> a.boundsInRoot.overlaps(b.boundsInRoot) } shouldBe true
                val disabled = buttons.filter { SemanticsProperties.Disabled in it.config }
                disabled.map { with(screen) { it.name } } shouldBe listOf("Go back 10 seconds")

                val bar = screen.nodes.first { with(screen) { it.name } == "Position" }
                bar.config[SemanticsProperties.ProgressBarRangeInfo].current shouldBe 0.25f
                bar.config[SemanticsProperties.StateDescription] shouldBe "10 of 40 minutes"
                bar.config[SemanticsActions.SetProgress].action!!(0.5f) shouldBe true
                screen.player.seeks shouldBe listOf(20.minutes)
            }
        }

        test("a channel tells when its next program starts, and can be changed meanwhile") {
            val channels = FakeChannels()
            PlayerScreenFixture(episodes = AdjacentEpisodes(), width = 960, height = 540, channels = channels).use { screen ->
                listOf("Previous channel", "Next channel", "Start over", "Go live", "Guide").forEach { screen.names shouldContain it }
                screen.names.none { it.startsWith("Next program") } shouldBe true

                channels.time = tvPlayback(3).now - 90_000
                screen.player.stateFlow.value = PlayerHandle.State.ENDED
                screen.channel?.update()
                channels.steps.trySend(ChannelStep.Wait(90.seconds, tvPlayback(3).airing))
                screen.advance(200.milliseconds)
                screen.names.single { it.startsWith("Next program at") }.endsWith("Program 3") shouldBe true
                screen.closes shouldBe 0

                screen.click(screen.boundsOf("Next channel").center)
                screen.names shouldContain "CH +1"
                screen.advance(1.seconds)
                channels.requests shouldBe listOf("follow Program 2", "$TV_CHANNEL 1")
                screen.names shouldContain NO_OTHER_CHANNELS
            }
        }
    })
