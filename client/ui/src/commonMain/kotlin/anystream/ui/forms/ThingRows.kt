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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import anystream.models.UserPublic
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingItem
import anystream.presentation.settings.things.ThingRow
import anystream.presentation.settings.things.ThingState
import anystream.presentation.settings.things.ThingsModel
import anystream.ui.components.Avatar
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.pages.Chevron
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.RowLine
import anystream.ui.settings.pages.RowText
import anystream.ui.settings.pages.settingRowHeight
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.scrollsWithKeys
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

/** Something can be entered on a phone while the TV shows the code for it. */
private val PHONE_CHECKS = 30.seconds

private val ICON_SIZE = 22.dp
private val PERSON_SIZE = 32.dp

/** Loads again when the page is back in front, as nobody tells about changes. */
@Composable
internal fun ReloadThings(
    onReload: () -> Unit,
    isEnteredElsewhere: Boolean = false,
) {
    val currentOnReload by rememberUpdatedState(onReload)
    var isInFront by remember { mutableStateOf(false) }
    // Everything is new when the page opens.
    var wasLeft by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        isInFront = true
        if (wasLeft) currentOnReload()
        onPauseOrDispose {
            isInFront = false
            wasLeft = true
        }
    }
    LaunchedEffect(isInFront, isEnteredElsewhere) {
        while (isInFront && isEnteredElsewhere) {
            delay(PHONE_CHECKS)
            currentOnReload()
        }
    }
}

/**
 * The things of a page as rows, for the inside of a card. What is new is asked for in [StepsScreen].
 *
 * @param onOpen with the id of a thing.
 * @param isFirst whether the focus of the page starts here.
 * @param emptyIcon for a list that starts empty, where adding something is all there is to do.
 * @param isAddFirst for long lists, whose end is out of sight.
 * @param moreActions of a thing that only this device has, like downloading a backup.
 */
@Composable
internal fun ThingListItems(
    model: ThingsModel,
    onOpen: (id: String) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    emptyIcon: ImageVector? = null,
    isAddFirst: Boolean = false,
    moreActions: (id: String) -> List<ThingAction> = { emptyList() },
) {
    if (model.isForbidden) return
    ReloadThings(model.onRetry)
    val items = model.items
    val isEmpty = items != null && items.isEmpty() && emptyIcon != null
    val firstAdd = model.add.takeIf { isAddFirst && !items.isNullOrEmpty() }
    val actions = listOfNotNull(model.add.takeUnless { isEmpty || firstAdd != null }) + model.actions
    val hasPeople = items.orEmpty().any { it.person != null }
    val iconWidth = if (hasPeople) PERSON_SIZE else ICON_SIZE
    val lineStart = Space.m + iconWidth + Space.m
    var lastFocused by rememberSaveable { mutableIntStateOf(0) }
    val rows = remember(items?.size) { List(items.orEmpty().size) { FocusRequester() } }
    Column(
        modifier
            .keepsFocusInside()
            .focusProperties {
                // After something was deleted, what took its place gets the focus.
                onEnter = {
                    val row = rows.getOrNull(minOf(lastFocused, rows.lastIndex))
                    if (requestedFocusDirection == FocusDirection.Enter) row?.requestFocus()
                }
            }.focusGroup(),
    ) {
        model.banner?.let { banner ->
            RowText(banner.text, Modifier.scrollsWithKeys(isFirst))
            RowLine()
            banner.action?.let {
                ActionItem(it)
                RowLine()
            }
        }
        when {
            items == null && model.hasFailed -> {
                RetryMessage("Couldn't load this. Check your connection.", model.onRetry, isFirst = isFirst)
            }

            items == null -> {
                LoadingRows(count = 2)
            }

            else -> {
                firstAdd?.let { ActionItem(it, iconWidth = iconWidth, isFirst = isFirst && model.banner == null) }
                items.forEachIndexed { index, item ->
                    if (index > 0 || firstAdd != null) RowLine(lineStart)
                    key(item.id) {
                        ThingItemRow(
                            item = item,
                            iconWidth = iconWidth,
                            actions = moreActions(item.id) + item.actions,
                            isFirst = isFirst && index == 0 && model.banner == null && firstAdd == null,
                            onOpen = { onOpen(item.id) },
                            modifier = Modifier.focusRequester(rows[index]).onFocusChanged { if (it.hasFocus) lastFocused = index },
                        )
                    }
                }
                if (isEmpty) {
                    EmptyThings(model, emptyIcon, isFirst = isFirst && model.banner == null)
                } else if (items.isEmpty()) {
                    RowText(
                        title = model.emptyTitle,
                        modifier = Modifier.scrollsWithKeys(isFirst && model.banner == null && actions.isEmpty()),
                        detail = model.emptyText,
                    )
                }
            }
        }
        if (items != null) {
            actions.forEachIndexed { index, action ->
                RowLine(if (items.isEmpty()) Space.m else lineStart)
                // Without items there is nothing else to do here.
                ActionItem(action, iconWidth = iconWidth, isFirst = isFirst && index == 0 && items.isEmpty() && model.banner == null)
            }
        }
        model.fold?.takeIf { items != null }?.let { fold ->
            var isShown by rememberSaveable { mutableStateOf(false) }
            RowLine(lineStart)
            ExpandableRow("${fold.title} (${fold.items.size})", isShown, onClick = { isShown = !isShown })
            if (isShown) {
                fold.items.forEach { item ->
                    RowLine(lineStart)
                    key(item.id) { ThingItemRow(item, iconWidth, item.actions, isFirst = false, onOpen = { onOpen(item.id) }) }
                }
            }
        }
    }
    // Asked from the menu of an item.
    model.open?.question?.let { QuestionDialog(it) }
}

/** In place of the rows, before anything was added. */
@Composable
private fun EmptyThings(
    model: ThingsModel,
    icon: ImageVector,
    isFirst: Boolean,
) {
    val add = model.add
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (add == null) Modifier.scrollsWithKeys(isFirst) else Modifier)
            .padding(Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Icon(icon, contentDescription = null, tint = detailColor, modifier = Modifier.size(40.dp))
        Text(model.emptyTitle, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            text = model.emptyText,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        if (add != null) {
            FormButton(
                text = add.title,
                onClick = add.onRun,
                modifier = Modifier.padding(top = Space.s).keepsFocus(isFirst),
                kind = ButtonKind.MAIN,
                isBusy = add.isBusy,
                isEnabled = add.isEnabled,
            )
        }
    }
}

@Composable
private fun ThingItemRow(
    item: ThingItem,
    iconWidth: Dp,
    actions: List<ThingAction>,
    isFirst: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.focusGroup(), verticalAlignment = Alignment.CenterVertically) {
        val content = @Composable {
            RowContent(
                title = item.title,
                modifier = Modifier.alpha(if (item.state == ThingState.OFF) 0.6f else 1f),
                detail = item.text,
                minHeight = settingRowHeight,
                start = {
                    Box(Modifier.width(iconWidth), contentAlignment = Alignment.Center) {
                        ThingImage(item.icon, item.person, if (item.person == null) ICON_SIZE else PERSON_SIZE)
                    }
                },
            ) {
                when (item.state) {
                    ThingState.WARNING -> Icon(Icons.Rounded.Warning, "Needs attention", Modifier.size(20.dp), tint = problemColor)
                    ThingState.BUSY -> BusyMark()
                    ThingState.NORMAL, ThingState.OFF -> Unit
                }
                if (item.canOpen && actions.isEmpty()) Chevron()
            }
        }
        if (item.canOpen) {
            PressSurface(
                pressModifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
                modifier = Modifier.weight(1f).keepsFocus(isFirst),
            ) { content() }
        } else {
            Box(Modifier.weight(1f).scrollsWithKeys(isFirst)) { content() }
        }
        ThingMenu(actions, label = "More for ${item.title}", title = item.title)
    }
}

/** What isn't needed often. The dangerous ones are last. */
@Composable
internal fun ThingMenu(
    actions: List<ThingAction>,
    label: String,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val (dangerous, others) = actions.filter { it.isEnabled && !it.isBusy }.partition { it.isDangerous }
    OverflowMenu(
        groups = listOf(others, dangerous).filter { it.isNotEmpty() }.map { group ->
            MenuGroup(
                group.map {
                    MenuAction(it.title, thingIcon(it.icon), isDestructive = it.isDangerous, detail = it.help, onClick = it.onRun)
                },
            )
        },
        label = label,
        title = title,
        isFilled = false,
        modifier = modifier,
    )
}

@Composable
internal fun ThingImage(
    icon: String,
    person: UserPublic?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    if (person != null) {
        Avatar(person, size, modifier)
    } else {
        thingIcon(icon)?.let { Icon(it, contentDescription = null, tint = detailColor, modifier = modifier.size(size)) }
    }
}

/** A row of a group on the page of a thing. */
@Composable
internal fun ThingRowItem(
    row: ThingRow,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    icon: ImageVector? = null,
) {
    when (row) {
        is ThingRow.Topic -> {
            OpenRow(
                title = row.title,
                onClick = row.onOpen,
                modifier = modifier,
                icon = icon,
                value = row.text,
                detail = row.help,
                notes = listOfNotNull(row.lockedBy),
                isFirst = isFirst,
                isEnabled = row.lockedBy == null,
                end = { if (row.lockedBy == null) Chevron() },
            )
        }

        is ThingRow.Switch -> {
            PressSurface(
                pressModifier = Modifier
                    .toggleable(value = row.isOn, role = Role.Switch) { if (row.isEnabled && !row.isSaving) row.onChange(it) }
                    .semantics { if (!row.isEnabled) disabled() },
                modifier = modifier.keepsFocus(isFirst),
            ) {
                RowText(row.title, detail = row.help, problem = row.error, isEnabled = row.isEnabled) { SwitchMark(row.isOn) }
            }
        }

        is ThingRow.Info -> {
            val title = row.title
            RowText(
                title = title ?: row.text,
                modifier = modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {},
                value = row.text.takeIf { title != null },
            )
        }

        is ThingRow.Run -> {
            Column(modifier) {
                ActionItem(row.action, isFirst = isFirst)
                row.result?.let { ResultText(it, Modifier.padding(start = Space.m, end = Space.m, bottom = Space.s)) }
            }
        }

        is ThingRow.Link -> {
            Column(
                modifier = modifier.fillMaxWidth().scrollsWithKeys(isFirst).padding(Space.m),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) { LinkContent(row.url, row.title, hasQr = true) }
        }

        is ThingRow.Entry -> {
            RowText(row.title, modifier, icon = thingIcon(row.icon)) {
                row.remove?.let { remove ->
                    if (remove.isBusy) {
                        BusyMark()
                    } else {
                        FormIconButton(
                            icon = Icons.Rounded.Close,
                            label = "${remove.title} ${row.title}",
                            onClick = remove.onRun,
                            modifier = Modifier.keepsFocus(isFirst),
                            isEnabled = remove.isEnabled,
                        )
                    }
                }
            }
        }
    }
}

/** Runs something at once, or after a question. */
@Composable
internal fun ActionItem(
    action: ThingAction,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    iconWidth: Dp = ICON_SIZE,
) {
    val canRun = action.isEnabled && !action.isBusy
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button) { if (canRun) action.onRun() }
            .semantics { if (!action.isEnabled) disabled() },
        modifier = modifier.keepsFocus(isFirst),
        contentColor = if (action.isDangerous) colors.error else colors.onSurface,
    ) {
        RowText(
            title = action.title,
            icon = thingIcon(action.icon),
            iconColor = if (action.isDangerous) problemColor else Color.Unspecified,
            iconWidth = iconWidth,
            detail = action.help,
            isEnabled = action.isEnabled,
        ) {
            if (action.isBusy) BusyMark()
        }
    }
}

@Composable
internal fun BusyMark() =
    CircularProgressIndicator(
        modifier = Modifier.size(18.dp).semantics { stateDescription = "Busy" },
        color = detailColor,
        strokeWidth = 2.dp,
    )
