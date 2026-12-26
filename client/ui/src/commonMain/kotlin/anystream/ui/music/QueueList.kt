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

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Space
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenMargin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** How long a track takes to its new place after it is released, in milliseconds. */
private const val DROP_DURATION = 250

/** How close to the edge a dragged track scrolls the list, and how far with each frame. */
private val SCROLL_EDGE = 32.dp
private val SCROLL_STEP = 6.dp

/** @param id stays the same wherever the track moves, and is never used again. */
internal class QueueItem(
    val id: Int,
    val track: MusicTrack,
)

/** The queue as the list shows it, where the same track can be more than once. */
@Stable
internal class QueueItems(
    queue: MusicQueue,
) {
    private var lastId = 0
    val list = mutableStateListOf<QueueItem>()
    var currentId by mutableIntStateOf(0)
        private set

    init {
        update(queue)
    }

    fun update(queue: MusicQueue) {
        val known = list.groupByTo(mutableMapOf()) { it.track.mediaLinkId }
        val items = queue.playOrder.map { track -> known[track.mediaLinkId]?.removeFirstOrNull() ?: QueueItem(++lastId, track) }
        if (items != list.toList()) {
            list.clear()
            list.addAll(items)
        }
        currentId = items[queue.position].id
    }

    fun indexOf(id: Int): Int = list.indexOfFirst { it.id == id }

    fun move(
        from: Int,
        to: Int,
    ) = list.add(to, list.removeAt(from))

    /** @return where it was, null for the track that plays and for one that is gone. */
    fun remove(id: Int): Int? {
        val index = indexOf(id)
        if (id == currentId || index < 0) return null
        list.removeAt(index)
        return index
    }
}

/** A track that is moved with its handle. */
@Stable
private class QueueDrag(
    private val items: QueueItems,
    private val listState: LazyListState,
    private val scope: CoroutineScope,
) {
    var id by mutableStateOf<Int?>(null)
        private set

    /** From the place that the track has in the list by now. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** Null once it is released. */
    private var startIndex by mutableStateOf<Int?>(null)

    fun start(id: Int) {
        this.id = id
        startIndex = items.indexOf(id)
        offset = 0f
    }

    fun moveBy(distance: Float) {
        offset += distance
        val index = items.indexOf(id ?: return)
        val height = listState.layoutInfo.visibleItemsInfo
            .find { it.key == id }
            ?.size ?: return
        if (index < 0) return
        val target = (index + (offset / height).roundToInt()).coerceIn(items.list.indices)
        if (target == index) return
        // The list would follow the first track that can be seen.
        val first = listState.firstVisibleItemIndex
        if (first == index || first == target) listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        items.move(index, target)
        offset -= (target - index) * height
    }

    fun stop(
        isReduced: Boolean,
        onMove: (from: Int, to: Int) -> Unit,
    ) {
        val dropped = id ?: return
        val from = startIndex ?: return
        startIndex = null
        val to = items.indexOf(dropped)
        if (to >= 0 && from != to) onMove(from, to)
        scope.launch {
            animate(offset, 0f, animationSpec = if (isReduced) snap() else tween(DROP_DURATION)) { value, _ ->
                if (startIndex == null) offset = value
            }
            // The next one can have been taken already.
            if (startIndex == null) end()
        }
    }

    fun end() {
        id = null
        startIndex = null
        offset = 0f
    }

    /** Scrolls while the track is held at the upper or lower end. */
    suspend fun scrollAtEdges(
        edge: Float,
        step: Float,
    ) {
        while (id != null) {
            withFrameNanos {}
            val layout = listState.layoutInfo
            val item = layout.visibleItemsInfo.find { it.key == id }?.takeIf { startIndex != null } ?: continue
            val top = item.offset + offset
            val distance = when {
                top < layout.viewportStartOffset - edge / 2 -> -step
                top + item.size > layout.viewportEndOffset - edge -> step
                else -> continue
            }
            moveBy(listState.scrollBy(distance))
        }
    }
}

/**
 * Everything in the [queue] in the order it is played in. Tracks move with their handle and are removed with a swipe.
 *
 * All functions get the index in the [queue].
 *
 * @param background behind the tracks, only read while drawing.
 * @param isShown false while the list waits to be opened.
 */
@Composable
internal fun QueueList(
    queue: MusicQueue,
    background: () -> Color,
    onPlay: (index: Int) -> Unit,
    onRemove: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    isShown: Boolean = true,
) {
    val items = remember { QueueItems(queue) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = queue.position)
    val scope = rememberCoroutineScope()
    val drag = remember { QueueDrag(items, listState, scope) }
    val isReduced = prefersReducedMotion()
    val currentOnMove by rememberUpdatedState(onMove)
    // The track that is held stays where it is, whatever happens to the queue.
    LaunchedEffect(queue, drag.id) { if (drag.id == null) items.update(queue) }
    val density = LocalDensity.current
    LaunchedEffect(drag.id) { with(density) { drag.scrollAtEdges(SCROLL_EDGE.toPx(), SCROLL_STEP.toPx()) } }
    // It opens at the track that plays.
    LaunchedEffect(isShown, queue.position) { if (!isShown) listState.scrollToItem(queue.position) }
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = screenMargin, vertical = Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Queue", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(
                text = if (queue.tracks.size == 1) "1 track" else "${queue.tracks.size} tracks",
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = Space.xxs))
        LazyColumn(Modifier.weight(1f), listState) {
            items(items.list, key = { it.id }, contentType = { "track" }) { item ->
                val index = items.indexOf(item.id)
                val isDragged = item.id == drag.id
                QueueRow(
                    item = item,
                    isCurrent = item.id == items.currentId,
                    isPlayed = index < items.indexOf(items.currentId),
                    background = background,
                    actions = queueActions(index, queue.position, items.list.lastIndex, onRemove, onMove),
                    onPlay = { onPlay(items.indexOf(item.id)) },
                    onDismiss = { items.remove(item.id)?.let(onRemove) },
                    handleModifier = Modifier.pointerInput(item.id) {
                        detectDragGestures(
                            onDragStart = { drag.start(item.id) },
                            onDrag = { change, amount ->
                                change.consume()
                                drag.moveBy(amount.y)
                            },
                            onDragEnd = { drag.stop(isReduced) { from, to -> currentOnMove(from, to) } },
                            onDragCancel = drag::end,
                        )
                    },
                    modifier = Modifier
                        .then(if (isDragged || isReduced) Modifier else Modifier.animateItem())
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragged) drag.offset else 0f
                            shadowElevation = if (isDragged) 8.dp.toPx() else 0f
                        },
                )
            }
            queue.endNote?.let {
                item(key = "end", contentType = "end") {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryLabelColor,
                        modifier = Modifier.padding(horizontal = screenMargin, vertical = Space.s),
                    )
                }
            }
        }
    }
}

/** What the gestures do, for screen readers and the menu of a track. */
private fun queueActions(
    index: Int,
    position: Int,
    last: Int,
    onRemove: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
): List<MenuAction> {
    val next = if (index < position) position else position + 1
    return listOfNotNull(
        MenuAction("Play next", Icons.AutoMirrored.Rounded.PlaylistPlay) { onMove(index, next) }
            .takeIf { index != position && index != next },
        MenuAction("Move up", Icons.Rounded.KeyboardArrowUp) { onMove(index, index - 1) }.takeIf { index > 0 },
        MenuAction("Move down", Icons.Rounded.KeyboardArrowDown) { onMove(index, index + 1) }.takeIf { index < last },
        MenuAction("Remove from queue", Icons.Rounded.Close) { onRemove(index) }.takeIf { index != position },
    )
}

/** A track that is moved to the right to remove it. */
@Stable
private class RowRemoval(
    private val scope: CoroutineScope,
) {
    var offset by mutableFloatStateOf(0f)
        private set
    val isMoved by derivedStateOf { offset > 0f }
    private var job: Job? = null

    fun moveBy(distance: Float) {
        job?.cancel()
        offset = (offset + distance).coerceAtLeast(0f)
    }

    fun release(
        width: Int,
        velocity: Float,
        fling: Float,
        onDismiss: () -> Unit,
    ) {
        val isRemoved = velocity > fling || (offset > width / 2 && velocity > -fling)
        job = scope.launch {
            animate(offset, if (isRemoved) width.toFloat() else 0f) { value, _ -> offset = value }
            if (isRemoved) onDismiss()
        }
    }
}

/** The other direction leads to the next tab. */
private suspend fun PointerInputScope.swipeRight(
    removal: RowRemoval,
    onDismiss: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, distance ->
        if (change.positionChange().x > 0) {
            change.consume()
            removal.moveBy(distance)
        }
    } ?: return@awaitEachGesture
    val velocity = VelocityTracker()
    velocity.addPointerInputChange(start)
    val isReleased = horizontalDrag(start.id) {
        velocity.addPointerInputChange(it)
        removal.moveBy(it.positionChange().x)
        it.consume()
    }
    removal.release(size.width, if (isReleased) velocity.calculateVelocity().x else -Float.MAX_VALUE, FLING.toPx(), onDismiss)
}

@Composable
private fun QueueRow(
    item: QueueItem,
    isCurrent: Boolean,
    isPlayed: Boolean,
    background: () -> Color,
    actions: List<MenuAction>,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    handleModifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val removal = remember(scope) { RowRemoval(scope) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var isMenuOpen by remember { mutableStateOf(false) }
    Box(modifier.then(if (isCurrent) Modifier else Modifier.pointerInput(removal) { swipeRight(removal) { currentOnDismiss() } })) {
        if (removal.isMoved) {
            Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.errorContainer), contentAlignment = Alignment.CenterStart) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(start = 20.dp).size(24.dp),
                )
            }
        }
        Box(Modifier.graphicsLayer { translationX = removal.offset }.drawBehind { drawRect(background()) }) {
            TrackLine(
                track = item.track,
                isCurrent = isCurrent,
                modifier = Modifier
                    .combinedClickable(
                        onClickLabel = "Play",
                        role = Role.Button,
                        onLongClickLabel = "More options",
                        onLongClick = { isMenuOpen = true },
                        onClick = onPlay,
                    ).semantics {
                        selected = isCurrent
                        customActions = actions.map { action ->
                            CustomAccessibilityAction(action.label) {
                                action.onClick()
                                true
                            }
                        }
                    }.alpha(if (isPlayed) 0.5f else 1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = null,
                    tint = SecondaryLabelColor,
                    modifier = Modifier.then(handleModifier).size(48.dp).padding(Space.s),
                )
            }
            if (isMenuOpen) ActionMenu(listOf(MenuGroup(actions)), onDismiss = { isMenuOpen = false }, title = item.track.title)
        }
    }
}

/** A track with its cover. @param end has room around its icon. */
@Composable
internal fun TrackLine(
    track: MusicTrack,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    end: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(start = screenMargin, top = 6.dp, end = screenMargin - Space.s, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(track.coverId, Modifier.size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        end()
    }
}
