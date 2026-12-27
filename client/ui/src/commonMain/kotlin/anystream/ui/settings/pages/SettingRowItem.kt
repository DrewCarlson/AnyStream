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
package anystream.ui.settings.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.forms.LocalIsInverted
import anystream.ui.forms.PressSurface
import anystream.ui.forms.SwitchMark
import anystream.ui.forms.detailColor
import anystream.ui.forms.problemColor
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize

internal const val UNKNOWN_TYPE = "Update the app to change this"
internal const val NEEDS_RESTART = "Applies after a restart of the server"

/** Of every row in the settings with one line, longer ones grow. */
internal val settingRowHeight: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) 46.dp else 60.dp

/** Between two rows. It starts where their text does. */
@Composable
internal fun RowLine(start: Dp = Space.m) = HorizontalDivider(Modifier.padding(start = start), color = colors.outlineVariant)

/**
 * A setting. A switch changes at once, everything else in [SettingValueSheet].
 *
 * @param isMarked for some seconds after a link or the search led here.
 */
@Composable
internal fun SettingRowItem(
    row: SettingRow,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    isMarked: Boolean = false,
) {
    val value = row.text
    when (val control = row.control) {
        null -> {
            RowText(row, value = null, modifier.scrollsWithKeys(isFirst)) {
                Skeleton { SkeletonBox(Modifier.width(80.dp).height(16.dp)) }
            }
        }

        is SettingControl.Info -> {
            RowText(row, control.text, modifier.scrollsWithKeys(isFirst))
        }

        is SettingControl.Unsupported -> {
            RowText(row, control.text, modifier.scrollsWithKeys(isFirst), note = UNKNOWN_TYPE)
        }

        is SettingControl.Link -> {
            WebRow(row.title, control.address, modifier, detail = row.help, isFirst = isFirst)
        }

        is SettingControl.Switch -> {
            PressSurface(
                pressModifier = Modifier
                    .toggleable(value = control.isOn, role = Role.Switch) { isOn ->
                        if (row.canPress) row.onSave(SettingInput.Values(isOn.toString()))
                    }.semantics { if (!row.isEnabled) disabled() },
                modifier = modifier.keepsFocus(isFirst),
                color = markColor(isMarked),
            ) { RowText(row, value = null) { SwitchMark(control.isOn) } }
        }

        SettingControl.Action -> {
            PressSurface(
                pressModifier = Modifier
                    .clickable(role = Role.Button) { if (row.canPress) row.onRun() }
                    .semantics { if (!row.isEnabled) disabled() },
                modifier = modifier.keepsFocus(isFirst),
                color = markColor(isMarked),
            ) { RowText(row, value = null) { if (row.isSaving) Busy() } }
        }

        else -> {
            var isOpen by rememberSaveable { mutableStateOf(false) }
            val focus = rememberReturningFocus(isOpen)
            PressSurface(
                pressModifier = Modifier
                    .clickable(onClickLabel = "Change", role = Role.Button) { if (row.canPress) isOpen = true }
                    .semantics { if (!row.isEnabled) disabled() },
                modifier = modifier.focusRequester(focus).keepsFocus(isFirst),
                color = markColor(isMarked),
            ) {
                RowText(row, value) {
                    if (row.isSaving) {
                        Busy()
                    } else if (row.isEnabled) {
                        Chevron()
                    }
                }
            }
            if (isOpen) SettingValueSheet(row, onClose = { isOpen = false })
        }
    }
}

/** While it is saved another press does nothing, but the row keeps the focus. */
private val SettingRow.canPress: Boolean get() = isEnabled && !isSaving

/** Of the row that opened something, which gets the focus back when that is closed. */
@Composable
internal fun rememberReturningFocus(isOpen: Boolean): FocusRequester {
    val focus = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(isOpen) {
        if (wasOpen && !isOpen && keyFocus.isShown) focus.requestFocus()
        wasOpen = isOpen
    }
    return focus
}

/** On a phone the value is below the name, as there is no room for both beside each other. */
@Composable
private fun RowText(
    row: SettingRow,
    value: String?,
    modifier: Modifier = Modifier,
    note: String? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
) = RowText(
    title = row.title,
    modifier = modifier,
    value = value,
    detail = row.help,
    notes = listOfNotNull(row.lockedBy, row.note, note, NEEDS_RESTART.takeIf { row.needsRestart }),
    problem = row.error,
    isEnabled = row.isEnabled || row.control is SettingControl.Info || row.control == null,
    end = end,
)

/**
 * The inside of a row in the settings.
 *
 * @param iconWidth more than the icon has for rows below others with pictures, so that all texts start at the same place.
 * @param isBelow whether [value] is below the title instead of at the end.
 */
@Composable
internal fun RowText(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconColor: Color = Color.Unspecified,
    iconWidth: Dp = 22.dp,
    value: String? = null,
    detail: String? = null,
    notes: List<String> = emptyList(),
    problem: String? = null,
    isEnabled: Boolean = true,
    isBelow: Boolean = windowSize == WindowSize.COMPACT,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    val strength = if (isEnabled) 1f else 0.5f
    val style = MaterialTheme.typography.bodyMedium
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = settingRowHeight)
            .padding(horizontal = Space.m, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.width(iconWidth), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = iconColor.takeOrElse { detailColor }, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.alpha(strength))
            if (!value.isNullOrEmpty() && isBelow) {
                Text(
                    text = value,
                    style = style,
                    color = detailColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alpha(strength),
                )
            } else if (detail != null) {
                // Below a value it would be the third line of every row. It is in the sheet that opens.
                Text(detail, style = style, color = detailColor, modifier = Modifier.alpha(strength))
            }
            notes.forEach { Text(it, style = style, color = detailColor) }
            if (problem != null) {
                Text(problem, style = style, color = problemColor, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (!value.isNullOrEmpty() && !isBelow) {
            Text(
                text = value,
                style = style,
                color = detailColor,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp).alpha(strength),
            )
        }
        end?.invoke(this)
    }
}

/**
 * Opens something else.
 *
 * @param value what is chosen there, null while it isn't known or there is nothing to choose.
 * @param end instead of the arrow, null for none.
 */
@Composable
internal fun OpenRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    value: String? = null,
    detail: String? = null,
    notes: List<String> = emptyList(),
    isFirst: Boolean = false,
    isEnabled: Boolean = true,
    isMarked: Boolean = false,
    end: (@Composable RowScope.() -> Unit)? = { Chevron() },
) {
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button) { if (isEnabled) onClick() }
            .semantics { if (!isEnabled) disabled() },
        modifier = modifier.keepsFocus(isFirst),
        color = markColor(isMarked),
    ) { RowText(title, icon = icon, value = value, detail = detail, notes = notes, isEnabled = isEnabled, end = end) }
}

@Composable
internal fun Chevron() =
    Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = if (LocalIsInverted.current) detailColor else colors.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
    )

@Composable
private fun Busy() =
    CircularProgressIndicator(
        modifier = Modifier.size(18.dp).semantics { stateDescription = "Saving" },
        color = detailColor,
        strokeWidth = 2.dp,
    )

@Composable
internal fun markColor(isMarked: Boolean): Color {
    val color = if (isMarked) Color.White.copy(alpha = 0.14f) else Color.Transparent
    return animateColorAsState(color, if (prefersReducedMotion()) snap() else Motion.enter()).value
}
