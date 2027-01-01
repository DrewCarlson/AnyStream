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
package anystream.ui.forms

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import anystream.ui.platform.formDialogProperties
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.arrowKeys
import anystream.ui.util.composePlatform
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize
import anystream.ui.video.moveFocus
import kotlinx.coroutines.launch

/** In milliseconds, a little longer than what changes in place. */
private const val OPENING = 220

/** What a page of a form moves by when it follows another one. */
private val STEP_DISTANCE = 24.dp

/** Between the field with the focus and the keyboard. */
private val FIELD_MARGIN = 24.dp

/** Of the height of the window. */
private const val ANSWER_SHARE = 0.35f

/** A sheet that is pulled down this far closes. */
private val CLOSING_DISTANCE = 96.dp

internal enum class FramePlace {
    /** Phones. */
    SCREEN,

    /** Phones, for a form that needs only a part of the height. */
    SHEET,

    /** Tablets and desktops. */
    DIALOG,

    /** At the right on TVs. */
    PANEL,
}

/** A second button next to the main one. */
internal class FormAction(
    val text: String,
    val onRun: () -> Unit,
)

/** What is asked before a form with changes closes. */
internal class ClosingQuestion(
    val title: String,
    val stay: String,
    val leave: String,
    val text: String? = null,
)

private val UNSAVED = ClosingQuestion("Discard your changes?", stay = "Keep editing", leave = "Discard")

/**
 * Around every form, on phones, tablets, desktops and TVs. The keyboard never covers the main button.
 *
 * @param mainText null when a press on an option saves.
 * @param onClose is called after the question for unsaved changes.
 * @param hasChanges whether closing has to be confirmed.
 * @param isBusy nothing closes it meanwhile.
 * @param onBack leads to the step before this one. Back does the same then.
 * @param progress the present step and how many there are.
 * @param page another one slides in and gets the focus, for a frame that stays while everything in it changes.
 * @param isLow a sheet that is as high as its content on phones.
 * @param second next to the main button, like "Save anyway".
 * @param hasCancel false when everything is taken over at once, so that there is nothing to cancel.
 * @param question what is asked instead of discarding the changes.
 * @param answer what the last try to save or to test said. Doesn't scroll with the fields.
 */
@Composable
internal fun FormFrame(
    title: String,
    mainText: String?,
    onMain: () -> Unit,
    onClose: () -> Unit,
    hasChanges: Boolean,
    isBusy: Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    progress: Pair<Int, Int>? = null,
    isLow: Boolean = false,
    second: FormAction? = null,
    hasCancel: Boolean = true,
    question: ClosingQuestion? = null,
    canSend: Boolean = true,
    page: Int = progress?.first ?: 0,
    answer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val frame = remember { FormFrameState() }
    var isAsking by rememberSaveable { mutableStateOf(false) }
    // Beside a keyboard, a phone that lies has no room for a dialog, nor for buttons below the fields.
    val isFlat = mainText != null && windowSize != WindowSize.COMPACT && !LocalKeyFocus.current.isTelevision && isWindowLow()
    val place = when {
        LocalKeyFocus.current.isTelevision -> FramePlace.PANEL
        isFlat -> FramePlace.SCREEN
        windowSize != WindowSize.COMPACT -> FramePlace.DIALOG
        isLow -> FramePlace.SHEET
        else -> FramePlace.SCREEN
    }

    fun close() {
        when {
            isBusy -> Unit
            hasChanges -> isAsking = true
            else -> onClose()
        }
    }

    fun back() {
        when {
            isBusy -> Unit
            frame.part != null -> frame.onPartBack()
            onBack != null -> onBack()
            else -> close()
        }
    }
    Dialog(onDismissRequest = ::back, properties = formDialogProperties()) {
        CompositionLocalProvider(
            LocalFormFrame provides frame,
            LocalContentColor provides colors.onSurface,
        ) {
            FrameSurface(
                place = place,
                title = frame.part?.title ?: title,
                canPull = !isBusy,
                onOutside = ::close,
                modifier = modifier,
            ) {
                val part = frame.part
                val button = part?.button ?: PartButton.FORM
                FrameHeader(
                    title = part?.title ?: title,
                    hasBack = part != null || onBack != null,
                    onPress = ::back,
                    progress = progress.takeIf { part == null },
                ) {
                    when {
                        !isFlat -> Unit

                        button == PartButton.DONE -> HeaderButtons(
                            mainText = part?.doneText.orEmpty(),
                            onMain = { (frame.onPartDone ?: frame.onPartBack)() },
                            isBusy = false,
                            second = null,
                            focus = frame.focus,
                        )

                        button == PartButton.FORM -> HeaderButtons(
                            mainText,
                            onMain,
                            isBusy,
                            second,
                            frame.focus,
                            canSend,
                        )
                    }
                }
                // It belongs to the button, which is above the fields as well.
                val shownAnswer = answer.takeIf { part == null }
                if (isFlat && shownAnswer != null) FrameAnswer(shownAnswer)
                FrameContent(
                    frame = frame,
                    page = "$page ${part?.id}",
                    isForward = isForward(page, part),
                    fills = place == FramePlace.SCREEN,
                    top = if (progress != null && part == null) 20.dp else Space.s,
                    content = content,
                )
                val hasAnswer = !isFlat && shownAnswer != null
                if (hasAnswer) {
                    HorizontalDivider(color = colors.outlineVariant)
                    FrameAnswer(shownAnswer)
                }
                when {
                    isFlat -> Unit

                    button == PartButton.DONE -> FrameButtons(
                        place = place,
                        mainText = part?.doneText.orEmpty(),
                        onMain = { (frame.onPartDone ?: frame.onPartBack)() },
                        onCancel = { (frame.onPartCancel ?: frame.onPartBack)() },
                        isBusy = false,
                        second = null,
                        focus = frame.focus,
                    )

                    button == PartButton.FORM && mainText != null -> FrameButtons(
                        place = place,
                        mainText = mainText,
                        onMain = onMain,
                        onCancel = ::close,
                        isBusy = isBusy,
                        second = second,
                        focus = frame.focus,
                        canSend = canSend,
                        hasCancel = hasCancel,
                        hasDivider = !hasAnswer,
                    )
                }
            }
        }
    }
    // It can be saved while the question is open.
    if (isAsking && hasChanges && !isBusy) {
        val asked = question ?: UNSAVED
        QuestionDialog(
            title = asked.title,
            text = asked.text,
            stay = asked.stay,
            confirm = asked.leave,
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                onClose()
            },
        )
    }
}

/** Choices and short lists at the right of a TV, in the place of a sheet that a remote control couldn't pull. */
@Composable
internal fun SidePanel(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = formDialogProperties()) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            FrameSurface(
                place = FramePlace.PANEL,
                title = "Options",
                canPull = false,
                onOutside = onDismiss,
                modifier = modifier,
            ) {
                // The focus of a row doesn't touch the edge of the screen.
                Column(Modifier.padding(start = Space.xs, top = TV_MARGIN, end = Space.xs), content = content)
            }
        }
    }
}

@Composable
internal fun isWindowLow(): Boolean =
    with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height
            .toDp()
    } < 480.dp

/** Whether the page follows the last one, else it is one that was open before. */
@Composable
private fun isForward(
    step: Int,
    part: FormPart?,
): Boolean {
    val last = remember { intArrayOf(step, 0) }
    val present = step to if (part == null) 0 else 1
    val isForward = remember(present) {
        val isForward = present.first > last[0] || (present.first == last[0] && present.second >= last[1])
        last[0] = present.first
        last[1] = present.second
        isForward
    }
    return isForward
}

@Suppress("ktlint:compose:modifier-not-used-at-root")
@Composable
internal fun FrameSurface(
    place: FramePlace,
    title: String,
    canPull: Boolean,
    onOutside: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val isStill = prefersReducedMotion()
    val opened = remember { Animatable(if (isStill) 1f else 0f) }
    var pulled by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { opened.animateTo(1f, Motion.enter(if (place == FramePlace.DIALOG) Motion.STANDARD else OPENING)) }
    val currentOnOutside by rememberUpdatedState(onOutside)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { currentOnOutside() } }
            .then(if (place == FramePlace.DIALOG) Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp) else Modifier),
        contentAlignment = when (place) {
            FramePlace.PANEL -> Alignment.CenterEnd
            FramePlace.SHEET -> Alignment.BottomCenter
            else -> Alignment.Center
        },
    ) {
        val focusManager = LocalFocusManager.current
        val shape = when (place) {
            FramePlace.SCREEN, FramePlace.PANEL -> RectangleShape
            FramePlace.SHEET -> RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            FramePlace.DIALOG -> RoundedCornerShape(16.dp)
        }
        val size = when (place) {
            FramePlace.SCREEN -> Modifier.fillMaxSize()
            FramePlace.SHEET -> Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.85f)
            FramePlace.DIALOG -> Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(max = 620.dp)
            FramePlace.PANEL -> Modifier.widthIn(max = 440.dp).fillMaxWidth().fillMaxHeight()
        }
        val insets = when (place) {
            FramePlace.SCREEN -> {
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
            }

            FramePlace.SHEET -> {
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            }

            FramePlace.DIALOG, FramePlace.PANEL -> {
                Modifier
            }
        }
        Column(
            modifier = modifier
                .graphicsLayer {
                    move(place, opened.value)
                    translationY += pulled
                }.then(size)
                .clip(shape)
                .background(if (place == FramePlace.DIALOG) colors.surfaceContainerHigh else colors.surfaceContainer)
                // A press beside the fields puts the keyboard away.
                .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }
                .then(insets)
                .semantics { paneTitle = title }
                .arrowKeys(),
        ) {
            if (place == FramePlace.SHEET) {
                PullHandle(canPull, onPull = { pulled = it }, onClose = onOutside)
            }
            content()
        }
    }
}

private fun GraphicsLayerScope.move(
    place: FramePlace,
    opened: Float,
) {
    when (place) {
        FramePlace.SCREEN, FramePlace.SHEET -> {
            translationY = (1 - opened) * size.height
        }

        FramePlace.DIALOG -> {
            alpha = opened
            scaleX = 0.96f + 0.04f * opened
            scaleY = scaleX
        }

        FramePlace.PANEL -> {
            alpha = opened
            translationX = (1 - opened) * 0.4f * size.width
        }
    }
}

/** Pulls a sheet down with a finger. With changes it asks and comes back. */
@Composable
private fun PullHandle(
    canPull: Boolean,
    onPull: (Float) -> Unit,
    onClose: () -> Unit,
) {
    var distance by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val limit = with(LocalDensity.current) { CLOSING_DISTANCE.toPx() }
    val state = rememberDraggableState {
        distance = (distance + it).coerceAtLeast(0f)
        onPull(distance)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .draggable(
                state = state,
                orientation = Orientation.Vertical,
                enabled = canPull,
                onDragStopped = { speed ->
                    if (distance > limit || speed > limit * 10) onClose()
                    scope.launch {
                        animate(distance, 0f, animationSpec = Motion.enter()) { value, _ ->
                            distance = value
                            onPull(value)
                        }
                    }
                },
            ).padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(colors.onSurfaceVariant.copy(alpha = 0.4f)),
        )
    }
}

@Composable
internal fun ColumnScope.FrameHeader(
    title: String,
    hasBack: Boolean,
    onPress: () -> Unit,
    progress: Pair<Int, Int>? = null,
    buttons: @Composable RowScope.() -> Unit = {},
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = if (isTelevision) fieldSpace else Space.xxs, end = Space.xxs)
            .padding(top = if (isTelevision) TV_MARGIN else Space.xxs, bottom = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Every remote control has a key for it.
        if (!isTelevision) {
            Box(Modifier.widthIn(min = 64.dp)) {
                FormIconButton(
                    icon = if (hasBack) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Close,
                    label = if (hasBack) "Back" else "Close",
                    onClick = onPress,
                )
            }
        }
        Text(
            text = title,
            style = if (isTelevision) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = if (isTelevision) TextAlign.Start else TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        Box(
            Modifier.widthIn(min = 64.dp).padding(end = if (isTelevision) fieldSpace - Space.xxs else Space.s),
            contentAlignment = Alignment.CenterEnd,
        ) {
            if (progress != null) {
                Text(
                    text = "${progress.first} of ${progress.second}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = "Step ${progress.first} of ${progress.second}" },
                )
            }
        }
        buttons()
    }
    if (progress != null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = fieldSpace).clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        ) {
            repeat(progress.second) { step ->
                Spacer(
                    Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (step < progress.first) Color.White else ButtonColor),
                )
            }
        }
    }
}

/**
 * @param page another one slides in, starts at its top and gets the focus.
 * @param fills whether the buttons are at the bottom, however little is above them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.FrameContent(
    frame: FormFrameState,
    page: String,
    isForward: Boolean,
    fills: Boolean,
    top: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val isStill = prefersReducedMotion()
    val firstPage = remember { page }
    val moved = remember(page) { Animatable(if (isStill || page == firstPage) 1f else 0f) }
    LaunchedEffect(moved) { moved.animateTo(1f, Motion.enter()) }
    val fields = remember { FocusRequester() }
    LaunchedEffect(page, frame.focus.requests) {
        // Fields appear while they are measured.
        withFrameNanos {}
        withFrameNanos {}
        val usesKeys = keyFocus.isShown || composePlatform == ComposePlatform.DESKTOP
        if (!usesKeys && !frame.focus.isForced) return@LaunchedEffect
        initialFocus(frame.focus, fields)
    }
    val margin = with(LocalDensity.current) { FIELD_MARGIN.toPx() }
    val scrolling = if (keyFocus.isTelevision) LocalBringIntoViewSpec.current else remember(margin) { FieldInView(margin) }
    val scroll = key(page) { rememberScrollState() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrolling) {
        Column(
            modifier = Modifier
                .weight(1f, fill = fills)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = moved.value
                    translationX = (1 - moved.value) * STEP_DISTANCE.toPx() * if (isForward) 1 else -1
                }.focusRequester(fields)
                .focusGroup()
                .onKeyEvent { event ->
                    // Up and Down lead there as well, but not from the start of a long list.
                    keyFocus.isTelevision && event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight &&
                        (focusManager.moveFocus(event) || frame.focus.moveToButtons())
                }.fadesAtEnds(scroll, colors.surfaceContainer)
                .scrollsVertically(scroll)
                .padding(horizontal = fieldSpace)
                .padding(top = top, bottom = 20.dp),
            content = content,
        )
    }
}

/** The same for all forms: the chosen option, else the first field, else the main button. */
private fun initialFocus(
    focus: FormFocus,
    fields: FocusRequester,
) {
    if (!focus.start() && !fields.requestFocus(FocusDirection.Enter)) focus.moveToButtons()
}

@OptIn(ExperimentalFoundationApi::class)
private class FieldInView(
    private val margin: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        val space = minOf(margin, (containerSize - size) / 2).coerceAtLeast(0f)
        return super.calculateScrollDistance(offset - space, size + 2 * space, containerSize)
    }
}

/** A long one scrolls by itself, so that the fields stay in sight. */
@Composable
private fun FrameAnswer(content: @Composable () -> Unit) {
    val window = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height
            .toDp()
    }
    val scroll = rememberScrollState()
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(max = window * ANSWER_SHARE)
            .fadesAtEnds(scroll, colors.surfaceContainer)
            .scrollsVertically(scroll)
            .padding(horizontal = fieldSpace)
            .padding(top = Space.s, bottom = Space.xs),
    ) { content() }
}

@Composable
private fun ColumnScope.FrameButtons(
    place: FramePlace,
    mainText: String,
    onMain: () -> Unit,
    onCancel: () -> Unit,
    isBusy: Boolean,
    second: FormAction?,
    focus: FormFocus,
    canSend: Boolean = true,
    hasCancel: Boolean = true,
    hasDivider: Boolean = true,
) {
    val focusManager = LocalFocusManager.current
    val main = rememberMainFocus(focus)
    if (place != FramePlace.SHEET && hasDivider) HorizontalDivider(color = colors.outlineVariant)
    // Those of a dialog are as wide as their text.
    val isWide = place != FramePlace.DIALOG
    ButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .onKeyEvent { event ->
                place == FramePlace.PANEL && event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft &&
                    (focusManager.moveFocus(event) || focus.returnToFields())
            }.padding(horizontal = fieldSpace)
            .padding(top = 10.dp, bottom = if (place == FramePlace.PANEL) TV_MARGIN else 18.dp),
        isEqual = isWide,
    ) {
        if (!isWide && hasCancel) FormButton("Cancel", onCancel, isEnabled = !isBusy)
        if (second != null) {
            FormButton(second.text, second.onRun, isEnabled = !isBusy)
        }
        FormButton(
            text = mainText,
            onClick = onMain,
            modifier = (if (isWide) Modifier else Modifier.widthIn(min = 150.dp)).focusRequester(main),
            kind = ButtonKind.MAIN,
            isBusy = isBusy,
            isEnabled = canSend,
        )
    }
}

@Composable
private fun rememberMainFocus(focus: FormFocus): FocusRequester {
    val main = remember { FocusRequester() }
    DisposableEffect(focus, main) {
        focus.main = main
        onDispose { if (focus.main === main) focus.main = null }
    }
    return main
}

/** Instead of the buttons at the bottom. */
@Composable
private fun RowScope.HeaderButtons(
    mainText: String,
    onMain: () -> Unit,
    isBusy: Boolean,
    second: FormAction?,
    focus: FormFocus,
    canSend: Boolean = true,
) {
    val main = rememberMainFocus(focus)
    if (second != null) FormButton(second.text, second.onRun, Modifier.padding(end = Space.xs), isEnabled = !isBusy)
    FormButton(
        text = mainText,
        onClick = onMain,
        modifier = Modifier.padding(end = Space.s).focusRequester(main),
        kind = ButtonKind.MAIN,
        isBusy = isBusy,
        isEnabled = canSend,
    )
}
