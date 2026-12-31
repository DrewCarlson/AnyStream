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
package anystream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import anystream.models.Library
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.routing.Routes
import anystream.ui.components.SideNavigation
import anystream.ui.theme.AppTheme
import anystream.ui.util.ImageProvider
import anystream.ui.util.KeyFocus
import anystream.ui.util.KeyNavigation
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.RememberFocus
import anystream.ui.video.keyEvent
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Nothing is loaded from a server. */
private val images: ImageProvider = object : ImageProvider {
    override fun url(
        imageType: String,
        metadataId: MetadataId,
        width: Int,
    ): String = "file:///missing"

    override fun url(
        imageType: String,
        tagId: TagId,
        width: Int,
    ): String = "file:///missing"
}

/** Screens with the navigation around them, in virtual time. The size is the one of a TV. */
@OptIn(DelicateCoilApi::class, ExperimentalCoroutinesApi::class)
internal class ScreenFixture(
    width: Int = 960,
    height: Int = 540,
    density: Density = Density(1f),
    isTelevision: Boolean = true,
    hasTabs: Boolean = true,
    libraries: List<Library> = emptyList(),
    navigation: @Composable (
        onTabClick: (Routes) -> Unit,
    ) -> Unit = { SideNavigation(Routes.Home, onTabClick = it, libraries = libraries) },
    private val screens: Map<String, @Composable () -> Unit>,
) : AutoCloseable {
    constructor(
        isTelevision: Boolean = true,
        hasTabs: Boolean = true,
        libraries: List<Library> = emptyList(),
        content: @Composable () -> Unit,
    ) : this(isTelevision = isTelevision, hasTabs = hasTabs, libraries = libraries, screens = mapOf("screen" to content))

    var current by mutableStateOf(screens.keys.first())
    val tabs = mutableListOf<Routes>()
    lateinit var keyFocus: KeyFocus
        private set
    private val scheduler = TestCoroutineScheduler()
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val back = DirectNavigationEventInput()
    private val backOwner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    }
    private val scene = ImageComposeScene(width, height, density, coroutineContext = StandardTestDispatcher(scheduler)) {
        CompositionLocalProvider(
            LocalLifecycleOwner provides lifecycleOwner,
            LocalNavigationEventDispatcherOwner provides backOwner,
            LocalImageProvider provides images,
        ) {
            AppTheme(isTelevision) {
                Surface {
                    KeyNavigation(isEnabled = true, modifier = Modifier.fillMaxSize(), isTelevision = isTelevision) {
                        keyFocus = LocalKeyFocus.current
                        if (hasTabs) navigation { tabs += it }
                        Box(Modifier.weight(1f).focusGroup().background(MaterialTheme.colorScheme.background)) {
                            val open = screens.keys.toList().let { it.take(it.indexOf(current) + 1) }
                            ScreenTransitions(
                                screen = OpenScreen(current, open, Routes.Home),
                                page = current,
                                states = rememberSaveableStateHolder(),
                            ) { shown, isOpen -> RememberFocus(isOpen) { screens.getValue(shown)() } }
                        }
                    }
                }
            }
        }
    }

    init {
        // Images that fail on another thread would change the screen while it is drawn.
        SingletonImageLoader.setUnsafe { context ->
            ImageLoader
                .Builder(context)
                .coroutineContext(Dispatchers.Unconfined)
                .fetcherCoroutineContext(Dispatchers.Unconfined)
                .build()
        }
        advance(500.milliseconds)
    }

    fun advance(time: Duration) {
        val end = scheduler.currentTime + time.inWholeMilliseconds
        while (scheduler.currentTime < end) {
            scheduler.advanceTimeBy(20)
            scheduler.runCurrent()
            // Each picture is megabytes outside of the heap, which don't make the garbage collector run.
            scene.render(scheduler.currentTime * 1_000_000).close()
        }
    }

    fun open(screen: String) {
        current = screen
        advance(500.milliseconds)
    }

    fun press(
        key: Key,
        times: Int = 1,
        holdFor: Duration = 40.milliseconds,
    ) = repeat(times) {
        hold(key, holdFor)
        scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyUp))
        // Scrolling and dialogs are animated.
        advance(600.milliseconds)
    }

    /** Like Escape in the window of a desktop and Back on a TV, which closes what is on top. */
    fun goBack() {
        back.backCompleted()
        advance(600.milliseconds)
    }

    /** Moves the focus with [key] until [name] has it, but not for ever. */
    fun moveTo(
        name: String,
        key: Key,
    ) {
        repeat(20) { if (focused != name) press(key) }
        check(focused == name) { "$focused has the focus instead of $name" }
    }

    fun hold(
        key: Key,
        time: Duration,
    ) {
        val end = scheduler.currentTime + time.inWholeMilliseconds
        while (scheduler.currentTime < end) {
            scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyDown))
            advance(40.milliseconds)
        }
    }

    /** What isn't used here reaches the Android activity, which leaves the screen. */
    fun isUsed(key: Key): Boolean {
        val isUsed = scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyDown))
        advance(100.milliseconds)
        scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyUp))
        advance(100.milliseconds)
        return isUsed
    }

    /** Moves the pointer to something, a finger touches it. */
    fun pointTo(
        name: String,
        type: PointerType,
    ) {
        val eventType = if (type == PointerType.Mouse) PointerEventType.Move else PointerEventType.Press
        scene.sendPointerEvent(eventType, boundsOf(name).center, type = type)
        advance(1.seconds)
    }

    /** Moves a finger to the right by [distance], which stays there for a while. */
    fun drag(
        from: Offset,
        distance: Float,
        holdFor: Duration,
    ) {
        val end = from + Offset(distance, 0f)
        scene.sendPointerEvent(PointerEventType.Press, from, type = PointerType.Touch)
        advance(40.milliseconds)
        scene.sendPointerEvent(PointerEventType.Move, from + Offset(distance / 2, 0f), type = PointerType.Touch)
        advance(40.milliseconds)
        scene.sendPointerEvent(PointerEventType.Move, end, type = PointerType.Touch)
        advance(holdFor)
        scene.sendPointerEvent(PointerEventType.Release, end, type = PointerType.Touch)
        advance(40.milliseconds)
    }

    /** Moves a finger from one place to another within [time] and lifts it there. */
    fun swipe(
        from: Offset,
        to: Offset,
        time: Duration = 1.seconds,
    ) {
        val steps = (time / 20.milliseconds).toInt()

        // The speed of a finger comes from the times of the events.
        fun send(
            type: PointerEventType,
            place: Offset,
        ) = scene.sendPointerEvent(type, place, timeMillis = scheduler.currentTime, type = PointerType.Touch)

        send(PointerEventType.Press, from)
        for (step in 1..steps) {
            advance(20.milliseconds)
            send(PointerEventType.Move, from + (to - from) * (step / steps.toFloat()))
        }
        send(PointerEventType.Release, to)
        advance(1.seconds)
    }

    /** Two fingers move to other places. The first one touches the screen earlier and moves there by [alone]. */
    @OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
    fun pinch(
        from: Pair<Offset, Offset>,
        to: Pair<Offset, Offset>,
        alone: Offset = Offset.Zero,
        time: Duration = 400.milliseconds,
    ) {
        val steps = (time / 20.milliseconds).toInt()

        fun send(
            type: PointerEventType,
            step: Int,
        ) {
            val fingers = listOf(from.first to to.first, from.second to to.second).mapIndexed { index, (start, end) ->
                ComposeScenePointer(
                    // The one of a single pointer.
                    id = PointerId(index.toLong()),
                    position = start + (end - start) * (step / steps.toFloat()),
                    pressed = type != PointerEventType.Release,
                    type = PointerType.Touch,
                )
            }
            scene.sendPointerEvent(type, fingers, timeMillis = scheduler.currentTime)
            advance(20.milliseconds)
        }

        val start = from.first - alone
        scene.sendPointerEvent(PointerEventType.Press, start, timeMillis = scheduler.currentTime, type = PointerType.Touch)
        for (step in 1..5) {
            advance(20.milliseconds)
            scene.sendPointerEvent(
                PointerEventType.Move,
                start + alone * (step / 5f),
                timeMillis = scheduler.currentTime,
                type = PointerType.Touch,
            )
        }
        advance(20.milliseconds)
        send(PointerEventType.Press, step = 0)
        for (step in 1..steps) send(PointerEventType.Move, step)
        send(PointerEventType.Release, steps)
        advance(1.seconds)
    }

    /** Turns the wheel of the mouse down. */
    fun scrollAt(
        x: Float,
        y: Float,
    ) {
        scene.sendPointerEvent(PointerEventType.Scroll, Offset(x, y), scrollDelta = Offset(0f, 3f))
        advance(1.seconds)
    }

    fun click(name: String) {
        check(node(name).config[SemanticsActions.OnClick].action!!()) { "$name can't be clicked" }
        advance(500.milliseconds)
    }

    /** Replaces what is in [field]. */
    fun enterText(
        text: String,
        field: SemanticsNode = fields.single(),
    ) {
        check(field.config[SemanticsActions.SetText].action!!(AnnotatedString(text))) { "The text can't be changed" }
        advance(100.milliseconds)
    }

    val nodes: List<SemanticsNode>
        get() {
            fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }
            return scene.semanticsOwners.flatMap { it.rootSemanticsNode.all() }
        }

    val SemanticsNode.name: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull { it.isNotEmpty() }
            ?: config.getOrNull(SemanticsProperties.Text)?.firstOrNull { it.isNotEmpty() }?.text

    val names: List<String> get() = nodes.mapNotNull { it.name }

    val focusedNode: SemanticsNode? get() = nodes.lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    val focused: String? get() = focusedNode?.name

    val fields: List<SemanticsNode> get() = nodes.filter { SemanticsProperties.EditableText in it.config }

    fun node(name: String): SemanticsNode = nodes.first { it.name == name }

    fun boundsOf(name: String): Rect = node(name).boundsInRoot

    override fun close() {
        scene.close()
        // Its coroutines only end when they run once more, and keep the whole screen in memory until then.
        scheduler.runCurrent()
    }
}
