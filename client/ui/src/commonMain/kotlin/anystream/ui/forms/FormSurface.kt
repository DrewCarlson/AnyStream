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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import anystream.ui.server.WarningColor
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion

/** On a TV the element with the focus is white with black text, as in the side menu. */
internal val LocalIsInverted = compositionLocalOf { false }

/** Text that tells more, readable on both backgrounds of [PressSurface]. */
internal val detailColor: Color
    @Composable get() = if (LocalIsInverted.current) Color(0xFF3B3D44) else colors.onSurfaceVariant

/** What went wrong, readable on both backgrounds of [PressSurface]. */
internal val problemColor: Color
    @Composable get() = if (LocalIsInverted.current) Color(0xFFB00812) else colors.error

internal val FieldCorners = RoundedCornerShape(10.dp)
internal val OptionCorners = RoundedCornerShape(12.dp)

/** Behind options and buttons. */
internal val OptionColor = Color.White.copy(alpha = 0.045f)
internal val ButtonColor = Color.White.copy(alpha = 0.1f)

/** Fields are darker than what is around them. */
internal val FieldColor = colors.background
internal val FieldBorder = Color.White.copy(alpha = 0.22f)
internal val SuccessColor = Color(0xFF5CC98A)

/** Of everything that can be chosen. */
internal val optionHeight: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) 46.dp else 54.dp

internal val fieldSpace: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) TV_MARGIN else 20.dp

/**
 * Something that can be pressed.
 *
 * @param pressModifier makes it clickable, selectable or toggleable.
 * @param modifier has to have [takesFormFocus] or [anystream.ui.util.keepsFocus], so that the focus can start or return here.
 */
@Composable
internal fun PressSurface(
    modifier: Modifier = Modifier,
    pressModifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = Color.Transparent,
    contentColor: Color = colors.onSurface,
    contentAlignment: Alignment = Alignment.CenterStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val keyFocus = LocalKeyFocus.current
    var hasFocus by remember { mutableStateOf(false) }
    val isInverted = hasFocus && keyFocus.isTelevision && keyFocus.isShown
    CompositionLocalProvider(
        LocalContentColor provides if (isInverted) colors.background else contentColor,
        LocalIsInverted provides isInverted,
        // The color already shows the focus.
        LocalRippleConfiguration provides if (keyFocus.isTelevision) null else LocalRippleConfiguration.current,
    ) {
        Box(
            modifier = modifier
                .onFocusChanged { hasFocus = it.isFocused }
                .then(if (keyFocus.isTelevision) Modifier.clip(shape) else Modifier.focusShape(shape))
                .background(if (isInverted) colors.onSurface else color)
                .then(pressModifier),
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}

/** What [FormButton] is for. */
internal enum class ButtonKind { MAIN, NORMAL, DANGEROUS }

/** Everything with the same height and corners, whatever it does. While it is busy it does nothing, but keeps the focus. */
@Composable
internal fun FormButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.NORMAL,
    isBusy: Boolean = false,
    isEnabled: Boolean = true,
    icon: ImageVector? = null,
    minHeight: Dp = if (LocalKeyFocus.current.isTelevision) 46.dp else 48.dp,
    label: String = text,
) {
    val canPress = isEnabled && !isBusy
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button) { if (canPress) onClick() }
            .semantics {
                if (label != text) contentDescription = label
                if (!canPress) disabled()
                if (isBusy) stateDescription = "Busy"
            },
        modifier = modifier,
        shape = FieldCorners,
        color = if (kind == ButtonKind.MAIN && isEnabled) colors.primary else ButtonColor,
        contentColor = if (kind == ButtonKind.DANGEROUS) colors.error else Color.White,
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = minHeight)
                .padding(horizontal = Space.m, vertical = Space.xs)
                .alpha(if (isEnabled) 1f else 0.5f),
            horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isBusy) {
                CircularProgressIndicator(Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            } else if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = if (kind == ButtonKind.DANGEROUS) problemColor else Color.Unspecified,
            )
        }
    }
}

/**
 * Beside each other as long as no word has to be broken, else below each other.
 *
 * @param isEqual whether they share the width, else they are as wide as their text and at the end.
 */
@Composable
internal fun ButtonRow(
    modifier: Modifier = Modifier,
    isEqual: Boolean = true,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { buttons, constraints ->
        if (buttons.isEmpty()) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val space = 10.dp.roundToPx()
        val spaces = space * (buttons.size - 1)
        val width = constraints.maxWidth
        val share = (width - spaces) / buttons.size
        val isBeside = if (isEqual) {
            buttons.all { it.minIntrinsicWidth(Constraints.Infinity) <= share }
        } else {
            buttons.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + spaces <= width
        }
        val buttonConstraints = when {
            !isBeside -> Constraints(minWidth = width, maxWidth = width)
            isEqual -> Constraints(minWidth = share, maxWidth = share)
            else -> Constraints(maxWidth = width)
        }
        val placed = buttons.map { it.measure(buttonConstraints) }
        val height = if (isBeside) placed.maxOf { it.height } else placed.sumOf { it.height } + spaces
        layout(width, height) {
            var x = if (isBeside) width - placed.sumOf { it.width } - spaces else 0
            var y = 0
            placed.forEach { button ->
                if (isBeside) {
                    button.placeRelative(x, (height - button.height) / 2)
                    x += button.width + space
                } else {
                    button.placeRelative(0, y)
                    y += button.height + space
                }
            }
        }
    }
}

/**
 * At the end of a row that can't be pressed itself.
 *
 * @param label for screen readers, with what it belongs to.
 */
@Composable
internal fun RowButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = text,
) = FormButton(
    text = text,
    onClick = onClick,
    modifier = modifier.padding(end = Space.s).keepsFocus(),
    minHeight = 40.dp,
    label = label,
)

/** A round button with only an icon, for example in a field or behind a row. */
@Composable
internal fun FormIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
) {
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button) { if (isEnabled) onClick() }
            .semantics {
                contentDescription = label
                if (!isEnabled) disabled()
            },
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(48.dp).padding(Space.s).alpha(if (isEnabled) 1f else 0.4f),
        )
    }
}

/**
 * The inside of a row: text, and what is at its end.
 *
 * @param start instead of an [icon].
 */
@Composable
internal fun RowContent(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    minHeight: Dp = optionHeight,
    start: (@Composable () -> Unit)? = null,
    end: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = minHeight).padding(horizontal = Space.m, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        start?.invoke()
        if (icon != null) Icon(icon, contentDescription = null, tint = detailColor, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor)
        }
        end()
    }
}

/** Above a field. */
@Composable
internal fun FieldLabel(
    text: String,
    modifier: Modifier = Modifier,
) = Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    fontWeight = FontWeight.SemiBold,
    modifier = modifier.padding(bottom = Space.xs),
)

/** Below a field. */
@Composable
internal fun FieldHelp(
    text: String,
    modifier: Modifier = Modifier,
) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = colors.onSurfaceVariant,
    modifier = modifier.padding(top = Space.xs),
)

/** What is wrong with a field, screen readers read it when it appears. */
@Composable
internal fun FieldError(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(top = Space.xs).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.error, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.error)
    }
}

/** What should be known before going on, although nothing is wrong with a field. */
@Composable
internal fun FieldWarning(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(FieldCorners)
            .background(WarningColor.copy(alpha = 0.12f))
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = WarningColor, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

/** What is wrong with the whole form, with the way to solve it. */
@Composable
internal fun FormProblem(
    text: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(FieldCorners)
            .background(colors.error.copy(alpha = 0.13f))
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.error, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            action?.invoke()
        }
    }
}

private val markSize: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) 18.dp else 22.dp

private val markBorder: Color
    @Composable get() = if (LocalIsInverted.current) Color(0xFF55585F) else Color.White.copy(alpha = 0.4f)

/** Its row tells screen readers whether it is chosen. */
@Composable
internal fun RadioMark(isChosen: Boolean) {
    val size = markSize
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .background(if (isChosen) Color.White else Color.Transparent)
            .border(if (isChosen) size * 0.32f else 2.dp, if (isChosen) colors.primary else markBorder, RoundedCornerShape(50)),
    )
}

@Composable
internal fun CheckMark(isChosen: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(markSize)
            .clip(shape)
            .background(if (isChosen) colors.primary else Color.Transparent)
            .then(if (isChosen) Modifier else Modifier.border(2.dp, markBorder, shape)),
        contentAlignment = Alignment.Center,
    ) {
        if (isChosen) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/** Its row is what is pressed. */
@Composable
internal fun SwitchMark(isOn: Boolean) {
    val place = animateFloatAsState(if (isOn) 1f else 0f, if (prefersReducedMotion()) snap() else Motion.enter(Motion.QUICK))
    val shape = RoundedCornerShape(12.dp)
    val color = when {
        isOn -> colors.primary
        LocalIsInverted.current -> Color(0xFF9A9CA3)
        else -> Color.White.copy(alpha = 0.16f)
    }
    Box(Modifier.size(42.dp, 24.dp).clip(shape).background(color)) {
        Box(
            Modifier
                .offset { IntOffset((2.dp + 18.dp * place.value).roundToPx(), 2.dp.roundToPx()) }
                .size(20.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White),
        )
    }
}

/** Of what is typed, large enough to read it while typing. */
internal val FIELD_TEXT_SIZE = 17.sp
