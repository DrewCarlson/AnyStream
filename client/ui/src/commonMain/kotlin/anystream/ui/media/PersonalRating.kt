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
package anystream.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.StarHalf
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.AverageRating
import anystream.models.PersonalRating
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.takesFocus
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private val StarColor = Color(0xFFFFC94D)

/** Five stars in half steps, the choice closes it. */
@Composable
internal fun RatingSheet(
    title: String,
    rating: PersonalRating,
    onRate: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var shown by remember { mutableIntStateOf(rating.value ?: 0) }

    fun choose(value: Int?) {
        onDismiss()
        if (value != rating.value) onRate(value)
    }
    BottomSheet(onDismiss) {
        SheetTitle("Rate $title", if (shown == 0) "Not rated yet" else PersonalRating.describe(shown))
        RatingStars(
            value = shown,
            onValueChange = { shown = it },
            onReset = { shown = rating.value ?: 0 },
            onChoose = { if (shown > 0) choose(shown) },
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs).takesFocus(),
        )
        if (rating.value != null) {
            MenuRow("Remove rating", Icons.Rounded.Close, onClick = { choose(null) })
        }
    }
}

/**
 * Fingers can also move over the stars, and Left and Right change them by a half.
 *
 * @param value from 0 for none to [PersonalRating.MAX].
 * @param onReset when the finger moves the sheet instead.
 */
@Composable
private fun RatingStars(
    value: Int,
    onValueChange: (Int) -> Unit,
    onReset: () -> Unit,
    onChoose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnReset by rememberUpdatedState(onReset)
    val currentOnChoose by rememberUpdatedState(onChoose)
    Row(
        modifier = modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .focusShape(CircleShape)
            .onKeyEvent { event ->
                val step = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) onValueChange((value + step).coerceIn(1, PersonalRating.MAX))
                true
            }.semantics(mergeDescendants = true) {
                contentDescription = if (value == 0) "Not rated yet" else PersonalRating.describe(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..PersonalRating.MAX.toFloat(), PersonalRating.MAX - 1)
                setProgress { target ->
                    onValueChange(target.roundToInt().coerceIn(1, PersonalRating.MAX))
                    true
                }
                onClick("Save rating") {
                    onChoose()
                    true
                }
            }.clickable(onClickLabel = "Save rating", onClick = onChoose)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // The place tells the rating, not only that it was pressed.
                    down.consume()
                    val start = down.position

                    fun show(x: Float) =
                        currentOnValueChange(ceil(x / size.width * PersonalRating.MAX).toInt().coerceIn(1, PersonalRating.MAX))
                    show(start.x)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        if (change == null || change.isConsumed) {
                            currentOnReset()
                            break
                        }
                        show(change.position.x)
                        if (!change.pressed) {
                            change.consume()
                            currentOnChoose()
                            break
                        }
                        val moved = change.position - start
                        if (abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y)) change.consume()
                    }
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(PersonalRating.STARS) { index ->
            val halves = value - index * 2
            Icon(
                imageVector = when {
                    halves <= 0 -> Icons.Outlined.StarOutline
                    halves == 1 -> Icons.AutoMirrored.Rounded.StarHalf
                    else -> Icons.Rounded.Star
                },
                contentDescription = null,
                modifier = Modifier.weight(1f).height(56.dp).padding(Space.xxs),
                tint = if (halves > 0) StarColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * What all users think of a title, and the one who looks at it.
 *
 * @param onClick to change the own one, null when a remote control would have to stop here.
 */
@Composable
internal fun UserRatings(
    average: AverageRating?,
    ownRating: Int?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    alignment: Alignment.Horizontal = Alignment.Start,
) {
    if (average == null && ownRating == null) return
    val isPressable = onClick != null && !LocalKeyFocus.current.isTelevision
    val description = listOfNotNull(
        average?.description,
        ownRating?.let { "Your rating ${PersonalRating.describe(it)}" },
    ).joinToString(". ")
    FlowRow(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description }.then(
            if (isPressable) {
                Modifier.focusShape(Corners.small).clickable(onClickLabel = "Rate", role = Role.Button, onClick = onClick)
            } else {
                Modifier
            },
        ),
        horizontalArrangement = Arrangement.spacedBy(Space.m, alignment),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (average != null) {
            StarRating(average.starsText, starSize = 22.dp, trailing = average.countText)
        }
        if (ownRating != null) {
            StarRating(
                value = PersonalRating.starsText(ownRating),
                starSize = 16.dp,
                leading = "Your rating",
            )
        } else if (isPressable) {
            Text(
                "Rate",
                Modifier.clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun StarRating(
    value: String,
    starSize: Dp,
    leading: String? = null,
    trailing: String? = null,
) {
    Row(
        modifier = Modifier.clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let { RatingNote(it) }
        Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(starSize), tint = StarColor)
        Text(value, style = MaterialTheme.typography.run { if (trailing == null) titleSmall else titleMedium })
        trailing?.let { RatingNote(it) }
    }
}

@Composable
private fun RatingNote(text: String) = Text(text, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
