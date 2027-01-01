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
package anystream.ui.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.music.visualizer.VisualSettings
import anystream.ui.music.visualizer.Visualizer
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.ComposePlatform
import anystream.ui.util.EnableFullscreen
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.composePlatform
import anystream.ui.util.isTelevision
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** Of the picture in the player, in pixels. The bar uses the same one, so that it grows without loading another. */
internal const val PLAYER_COVER_WIDTH = 600

internal val MUSIC_BAR_HEIGHT = 64.dp

private val BAR_COVER_SIZE = 48.dp
private val BAR_COVER_START = Space.s

/** Inside of what can be swiped, which starts a little before the cover. */
private val BAR_TITLE_START = BAR_COVER_START - Space.xs + BAR_COVER_SIZE + Space.s
private val TOOLBAR_COVER_SIZE = 40.dp

/** Next to the button that closes the panel. */
private val TOOLBAR_COVER_START = 56.dp

/** How long the colors of the next cover take to appear, in milliseconds. */
private const val COLOR_DURATION = 600

/** Phones and tablets open the player by pulling up the bar. TVs and desktops open a separate player. */
internal val hasMusicSheet: Boolean
    @Composable get() = composePlatform != ComposePlatform.DESKTOP && !isTelevision()

/** The place of everything in pixels of the window. Its functions belong into layouts and drawing. */
internal class SheetPlaces(
    private val sheet: MusicSheetState,
    density: Density,
    val window: Size,
    val cover: CoverPlace,
    insets: PlayerInsets,
) {
    val coverSize = with(density) { cover.size.roundToPx() }

    /** How far the sheet is dragged until it is open. */
    val sheetDistance = with(density) { (window.height - MUSIC_BAR_HEIGHT.toPx()).coerceAtLeast(1f) }
    val panelDistance = with(density) {
        (window.height - (insets.top + PLAYER_TOOLBAR_HEIGHT + PLAYER_TABS_HEIGHT).toPx()).coerceAtLeast(1f)
    }

    /** How far the cover of the open player moves to change the track. */
    val swipeDistance = if (cover.isAside) coverSize / 2f else window.width

    private val barCover = with(density) {
        val size = BAR_COVER_SIZE.toPx()
        Rect(Offset(BAR_COVER_START.toPx(), (MUSIC_BAR_HEIGHT.toPx() - size) / 2), Size(size, size))
    }
    private val openCover = with(density) {
        Rect(Offset(cover.left.toPx(), cover.top.toPx()), Size(coverSize.toFloat(), coverSize.toFloat()))
    }
    private val toolbarCover = with(density) {
        val size = TOOLBAR_COVER_SIZE.toPx()
        val top = insets.top + (PLAYER_TOOLBAR_HEIGHT - TOOLBAR_COVER_SIZE) / 2
        Rect(Offset((insets.left + TOOLBAR_COVER_START).toPx(), top.toPx()), Size(size, size))
    }

    fun sheet(): Rect {
        val whole = Rect(Offset.Zero, window)
        return lerp(sheet.bar ?: whole, whole, sheet.player.progress)
    }

    /** Inside of the [sheet]. */
    fun cover(): Rect {
        val bar = sheet.bar ?: Rect.Zero
        val player = lerp(barCover.translate(bar.topLeft), openCover, sheet.player.progress)
        return lerp(player, toolbarCover, sheet.panel.progress).translate(-sheet().topLeft)
    }
}

/**
 * The bar with what is playing and the player it grows into, over the whole window. The place of the bar is [MusicSheetState.bar].
 *
 * @param adding adds the track to a playlist.
 */
@Composable
internal fun MusicSheet(
    sheet: MusicSheetState,
    player: MusicPlayer,
    state: MusicPlayerState,
    adding: AddToMusicPlaylistModel,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverColors = rememberCoverColors(state.queue.current.coverId)
    val background = animateColorAsState(
        targetValue = coverColors.background,
        animationSpec = if (prefersReducedMotion()) snap() else tween(COLOR_DURATION),
    )
    sheet.player.SettleEffect()
    sheet.panel.SettleEffect()
    SheetBackHandler(sheet)
    HideKeyboardEffect(sheet)
    val scheme = MaterialTheme.colorScheme
    val playerScheme = remember(scheme, coverColors) {
        if (coverColors == CoverColors.Default) scheme else scheme.copy(primary = coverColors.accent, onPrimary = Color.Black)
    }
    MaterialTheme(playerScheme) {
        CompositionLocalProvider(
            LocalContentColor provides playerScheme.onSurface,
            // The cover has fixed places, and controls of music are never mirrored.
            LocalLayoutDirection provides LayoutDirection.Ltr,
        ) {
            BoxWithConstraints(modifier.fillMaxSize().onPlaced { sheet.window = it }) {
                val insets = playerInsets()
                val window = DpSize(maxWidth, maxHeight)
                val controlsHeight = controlsHeight(state)
                val cover = remember(window, insets, controlsHeight) { placeCover(window, insets, controlsHeight) }
                val density = LocalDensity.current
                val places = remember(sheet, density, cover, insets, constraints) {
                    SheetPlaces(sheet, density, Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()), cover, insets)
                }
                val hasBar by remember(sheet) { derivedStateOf { sheet.bar != null } }
                if (hasBar) {
                    Sheet(
                        sheet = sheet,
                        player = player,
                        state = state,
                        places = places,
                        insets = insets,
                        background = { background.value },
                        onAdd = adding.onAdd,
                        onAlbumClick = {
                            sheet.close()
                            onAlbumClick(it)
                        },
                        onBookClick = {
                            sheet.close()
                            onBookClick(it)
                        },
                    )
                }
            }
        }
    }
    AddToMusicPlaylist(adding)
}

@Composable
private fun playerInsets(): PlayerInsets {
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    return PlayerInsets(
        left = insets.calculateLeftPadding(LayoutDirection.Ltr),
        top = insets.calculateTopPadding(),
        right = insets.calculateRightPadding(LayoutDirection.Ltr),
        bottom = insets.calculateBottomPadding(),
    )
}

/** Back closes the panel first, and the gesture for it already moves what it closes. */
@Composable
private fun SheetBackHandler(sheet: MusicSheetState) {
    // Added when the player opens, so it comes before what the screen below uses.
    if (!sheet.player.isOpen) return
    val navigation = rememberNavigationEventState(NavigationEventInfo.None)
    val part = if (sheet.panel.isOpen) sheet.panel else sheet.player
    val isReduced = prefersReducedMotion()
    LaunchedEffect(navigation, part, isReduced) {
        if (isReduced) return@LaunchedEffect
        snapshotFlow { navigation.transitionState }.collect {
            if (it is NavigationEventTransitionState.InProgress && part.isOpen) part.onBackProgress(it.latestEvent.progress)
        }
    }
    NavigationBackHandler(
        state = navigation,
        isBackEnabled = true,
        onBackCancelled = { part.onBack(isDone = false) },
        onBackCompleted = { part.onBack(isDone = true) },
    )
}

@Composable
private fun HideKeyboardEffect(sheet: MusicSheetState) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(sheet.player.isOpen) {
        if (!sheet.player.isOpen) return@LaunchedEffect
        keyboard?.hide()
        focusManager.clearFocus()
    }
}

/** @param background of the cover, only read while drawing. */
@Composable
private fun Sheet(
    sheet: MusicSheetState,
    player: MusicPlayer,
    state: MusicPlayerState,
    places: SheetPlaces,
    insets: PlayerInsets,
    background: () -> Color,
    onAdd: (MetadataId) -> Unit,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val swipe = remember(scope) { TrackSwipe(scope) }
    val fling = with(LocalDensity.current) { FLING.toPx() }
    val shownQueue = swipe.shownOf(state.queue)
    val tracks = remember(shownQueue) { SwipedTracks(shownQueue) }
    // The files of a book aren't tracks.
    val shownTracks = if (state.book == null) tracks.all else listOf(tracks.current)
    val content = remember { PanelContent() }
    var visual by rememberSaveable { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var barWidth by remember { mutableFloatStateOf(1f) }
    val hasBar by remember(sheet) { derivedStateOf { sheet.player.progress < 0.999f } }
    val hasPlayer by remember(sheet) { derivedStateOf { sheet.player.progress > 0.001f } }
    val centered by remember(swipe) { derivedStateOf { swipe.offset == 0f } }
    val isStill by remember(sheet) { derivedStateOf { sheet.player.progress > 0.999f && sheet.panel.progress < 0.001f } }
    val hasControls by remember(sheet) { derivedStateOf { sheet.panel.progress < 0.999f } }
    val isReduced = prefersReducedMotion()
    var full by remember(isStill) { mutableStateOf(false) }
    val expansion by animateFloatAsState(
        if (full) 1f else 0f,
        animationSpec = if (isReduced) snap() else tween(280),
        label = "Visualizer expansion",
    )
    if (full) {
        BackHandler { full = false }
        if (hasMusicSheet) EnableFullscreen(isUserRequested = true, areControlsVisible = false, landscape = false)
    }

    @Composable
    fun Modifier.swipesTracks(distance: () -> Float): Modifier =
        draggable(
            state = rememberDraggableState { swipe.dragBy(it / distance(), tracks) },
            orientation = Orientation.Horizontal,
            enabled = state.book == null,
            onDragStarted = { swipe.start() },
            onDragStopped = { velocity -> swipe.release(velocity, fling, state.queue, isReduced, player::jumpTo) },
        )

    Box(
        Modifier
            .layout { measurable, constraints ->
                val place = places.sheet()
                val left = place.left.roundToInt()
                val top = place.top.roundToInt()
                val width = (place.right.roundToInt() - left).coerceAtLeast(0)
                val height = (place.bottom.roundToInt() - top).coerceAtLeast(0)
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(left, top) }
            }.graphicsLayer {
                // Only round on its way, the bar and the open player reach the edges.
                val progress = sheet.player.progress
                val corner = 16.dp * minOf(progress, (1 - progress) * 10, 1f)
                shape = RoundedCornerShape(topStart = corner, topEnd = corner)
                clip = true
            }.drawBehind {
                val panel = sheet.panel.progress
                val start = lerp(background(), colors.background, panel)
                val end = lerp(background(), colors.background, maxOf(sheet.player.progress * 0.7f, panel))
                drawRect(Brush.verticalGradient(listOf(start, end)))
            }.semantics { isTraversalGroup = true }
            // Nothing below it can be touched.
            .pointerInput(Unit) {}
            .slides(sheet.player, places.sheetDistance, fling, isEnabled = !sheet.panel.isOpen && !full),
    ) {
        if (hasBar) {
            BarLayer(
                player = player,
                state = state,
                tracks = tracks,
                shownTracks = shownTracks,
                swipe = swipe,
                onClick = sheet::open,
                titleModifier = Modifier.onSizeChanged { barWidth = it.width.toFloat().coerceAtLeast(1f) }.swipesTracks { barWidth },
                modifier = Modifier.graphicsLayer { alpha = 1 - ((sheet.player.progress - 0.1f) / 0.2f).coerceIn(0f, 1f) },
            )
        }
        if (hasPlayer && hasControls && expansion < 1f) {
            PlayerLayer(
                player = player,
                state = state,
                cover = places.cover,
                insets = insets,
                onClose = sheet::close,
                onAdd = onAdd,
                onAlbumClick = onAlbumClick,
                onBookClick = onBookClick,
                coverModifier = Modifier.swipesTracks { places.swipeDistance },
                isStill = isStill,
                modifier = Modifier.fillsWindow(places).graphicsLayer {
                    alpha = ((sheet.player.progress - 0.7f) / 0.3f).coerceIn(0f, 1f) *
                        // The panel passes over the controls, which would shine through.
                        (1 - sheet.panel.progress * 2).coerceAtLeast(0f)
                },
            )
        }
        if (hasPlayer && expansion < 1f) {
            PanelLayer(
                sheet = sheet,
                player = player,
                state = state,
                content = content,
                insets = insets,
                background = background,
                slideModifier = Modifier.slides(sheet.panel, places.panelDistance, fling, isEnabled = sheet.player.isOpen),
                modifier = Modifier.fillsWindow(places),
            )
        }
        shownTracks.forEach { track ->
            key(track.keyIn(state)) {
                Box(
                    Modifier.placesCover(
                        sheet = sheet,
                        places = places,
                        barWidth = { barWidth },
                        place = { tracks.placeOf(track, swipe.offset) },
                    ),
                ) {
                    Cover(track.coverId, Modifier.fillMaxSize(), PLAYER_COVER_WIDTH)
                }
            }
        }
        // Keep one audio timeline across track changes and both display sizes.
        if (hasPlayer && hasControls) {
            Box(
                Modifier.placesCover(sheet, places, { barWidth }, { swipe.offset }, expansion),
            ) {
                AnimatedVisibility(
                    visible = visual,
                    enter = fadeIn(tween(if (isReduced) 0 else 320)),
                    exit = fadeOut(tween(if (isReduced) 0 else 240)),
                    modifier = Modifier.graphicsLayer {
                        alpha = (sheet.player.progress * (1 - sheet.panel.progress)).coerceIn(0f, 1f)
                    },
                ) {
                    Visualizer(
                        player,
                        state.isPlaying && !state.isLoading,
                        mobileCover = isStill && centered && (expansion == 0f || expansion == 1f) &&
                            transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible,
                    )
                }
            }
        }
        if (isStill) {
            val cover = places.cover
            val target = if (full) {
                Modifier.fillMaxSize().keepScreenOn()
            } else {
                Modifier.offset(cover.left, cover.top).size(cover.size).swipesTracks { places.swipeDistance }
            }
            val label = when {
                full -> "Exit full screen"
                visual -> "Show album art"
                else -> "Show visualizer"
            }
            Box(
                target
                    .semantics { contentDescription = if (visual) "Visualizer" else "Album art" }
                    .combinedClickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = label,
                        onLongClickLabel = "Visualizer settings",
                        onLongClick = if (visual) ({ settings = true }) else null,
                        onClick = { if (full) full = false else visual = !visual },
                    ),
            ) {
                if (visual && centered) {
                    FullscreenButton(full, insets, onClick = { full = !full }, modifier = Modifier.align(Alignment.BottomEnd))
                }
            }
            if (settings) VisualSettings(player.visuals) { settings = false }
        }
    }
}

@Composable
private fun FullscreenButton(
    full: Boolean,
    insets: PlayerInsets,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = if (prefersReducedMotion()) 0 else 180
    var showButton by remember(full) { mutableStateOf(true) }
    if (full) {
        LaunchedEffect(Unit) {
            delay(3000)
            showButton = false
        }
    }
    AnimatedVisibility(
        visible = showButton,
        modifier = modifier.padding(
            end = 8.dp + if (full) insets.right else 0.dp,
            bottom = 8.dp + if (full) insets.bottom else 0.dp,
        ),
        enter = fadeIn(tween(duration)),
        exit = fadeOut(tween(duration)),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(48.dp).background(Color.Black.copy(alpha = .55f), CircleShape),
        ) {
            Icon(
                if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                if (full) "Exit full screen" else "Full screen",
                tint = Color.White,
            )
        }
    }
}

/** A book stays the same one in all of its files. */
private fun MusicTrack.keyIn(state: MusicPlayerState): String = if (state.book == null) mediaLinkId.value else id.value

/** @param place see [SwipedTracks.placeOf]. */
private fun Modifier.placesCover(
    sheet: MusicSheetState,
    places: SheetPlaces,
    barWidth: () -> Float,
    place: () -> Float,
    expansion: Float = 0f,
): Modifier =
    // It takes no space and no touches.
    layout { measurable, _ ->
        fun extent(target: Float) = lerp(places.coverSize.toFloat(), target, expansion).roundToInt()
        val placeable = measurable.measure(Constraints.fixed(extent(places.window.width), extent(places.window.height)))
        layout(0, 0) { placeable.place(0, 0) }
    }.graphicsLayer {
        val progress = sheet.player.progress
        val bounds = places.cover()
        val aside = place()
        val scale = bounds.width / places.coverSize
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = (bounds.left + aside * lerp(barWidth(), places.swipeDistance, progress)) * (1 - expansion)
        translationY = bounds.top * (1 - expansion)
        scaleX = scale
        scaleY = scale
        alpha = if (abs(aside) >= 1) 0f else 1 - abs(aside) * (1 - 0.5f * progress)
        val corner = lerp(lerp(8f, 12f, progress), 6f, sheet.panel.progress)
        shape = RoundedCornerShape((corner * (1 - expansion) / scale).dp)
        clip = true
    }

/** Pulls [part] up and down. */
@Composable
private fun Modifier.slides(
    part: SlidingPart,
    distance: Float,
    fling: Float,
    isEnabled: Boolean,
): Modifier =
    draggable(
        state = rememberDraggableState { part.dragBy(it / distance) },
        orientation = Orientation.Vertical,
        enabled = isEnabled,
        onDragStarted = { part.hold() },
        onDragStopped = { velocity -> part.release(velocity, fling) },
    )

/** Has the size of the window from the start and rises with the upper edge of the sheet, which cuts it off. */
private fun Modifier.fillsWindow(places: SheetPlaces): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(Constraints.fixed(places.window.width.roundToInt(), places.window.height.roundToInt()))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-places.sheet().left.roundToInt(), 0) }
    }

@Composable
private fun BarLayer(
    player: MusicPlayer,
    state: MusicPlayerState,
    tracks: SwipedTracks,
    shownTracks: List<MusicTrack>,
    swipe: TrackSwipe,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().height(MUSIC_BAR_HEIGHT)) {
        BarProgress(player)
        Row(Modifier.fillMaxSize().padding(start = Space.xs, end = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(titleModifier)
                    .clip(Corners.small)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        // Only the ring of the focus is needed.
                        indication = LocalIndication.current.takeIf { LocalKeyFocus.current.isShown },
                        onClickLabel = "Show player",
                        role = Role.Button,
                        onClick = onClick,
                    ),
            ) {
                shownTracks.forEach { track ->
                    key(track.keyIn(state)) {
                        val isCurrent = track === tracks.current
                        BarTitle(
                            track = track,
                            errorMessage = state.message.takeIf { isCurrent },
                            isMoving = isCurrent,
                            modifier = Modifier
                                .then(if (isCurrent) Modifier else Modifier.clearAndSetSemantics {})
                                .clipToBounds()
                                // The cover is in front of it.
                                .padding(start = BAR_TITLE_START)
                                .graphicsLayer {
                                    val place = tracks.placeOf(track, swipe.offset)
                                    translationX = place * (size.width + BAR_TITLE_START.toPx())
                                    alpha = (1 - abs(place)).coerceIn(0f, 1f)
                                },
                        )
                    }
                }
            }
            BarButtons(player, state)
        }
    }
}

/** @param isMoving whether titles that don't fit scroll through. */
@Composable
private fun BarTitle(
    track: MusicTrack,
    errorMessage: String?,
    isMoving: Boolean,
    modifier: Modifier = Modifier,
) {
    val marquee = if (isMoving && !prefersReducedMotion()) Modifier.basicMarquee() else Modifier
    Column(modifier.fillMaxWidth()) {
        Text(
            text = track.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = marquee,
        )
        Text(
            text = errorMessage ?: track.artist,
            style = MaterialTheme.typography.bodySmall,
            color = if (errorMessage == null) SecondaryLabelColor else MaterialTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (errorMessage == null) marquee else marquee.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

private fun lerp(
    start: Float,
    stop: Float,
    share: Float,
): Float = start + (stop - start) * share

/** What [placeCover] keeps free. Large text needs more. */
@Composable
private fun controlsHeight(state: MusicPlayerState): Dp {
    val height = if (state.book == null) 288.dp else 376.dp
    return height * ((1 + LocalDensity.current.fontScale) / 2).coerceAtLeast(1f)
}
