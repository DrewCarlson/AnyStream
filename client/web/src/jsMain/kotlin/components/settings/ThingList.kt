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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.components.Avatar
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.OverflowMenu
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import anystream.components.focusPage
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingBanner
import anystream.presentation.settings.things.ThingItem
import anystream.presentation.settings.things.ThingState
import anystream.presentation.settings.things.ThingsModel
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.events.Event

private const val AVATAR_SIZE = 32

/**
 * @param onOpen with the id of an item.
 * @param moreActions of an item that only the browser has, like downloading a backup.
 * @param isAddFirst for a list that is empty until somebody chooses from many: adding is above it, and a button as long as it's empty.
 */
@Composable
internal fun ThingList(
    model: ThingsModel,
    onOpen: (id: String) -> Unit,
    moreActions: (id: String) -> List<ThingAction> = { emptyList() },
    isAddFirst: Boolean = false,
) {
    if (model.isForbidden) {
        // The styles hide the group that it is in, which has the title.
        Span({
            classes("as-things-forbidden")
            attr("hidden", "")
        })
        return
    }
    RetryWhenVisible(model.onRetry)
    FeedbackToast(model.feedback)
    val items = model.items
    val count = items?.size ?: 0
    var lastCount by remember { mutableIntStateOf(count) }
    LaunchedEffect(count) {
        // The row of what was deleted had it.
        if (count < lastCount && hasLostFocus) focusPage()
        lastCount = count
    }
    model.banner?.let { BannerView(it) }
    if (model.hasFailed) ErrorBar("Couldn't load this list.", onRetry = model.onRetry)
    when {
        items == null -> {
            if (!model.hasFailed) {
                Div({
                    classes("as-loading")
                    attr("role", "status")
                    attr("aria-label", "Loading")
                }) { TextSkeleton() }
            }
            return
        }

        items.isEmpty() && isAddFirst -> {
            val add = model.add?.let { EmptyAction(it.title, "bi-plus-lg", it.onRun) }
            EmptyState("bi-globe2", model.emptyTitle, model.emptyText, add)
        }

        items.isEmpty() -> {
            Div({ classes("as-things-empty") }) {
                BiIcon("bi-inbox")
                Div({ classes("as-setting-label") }) { Text(model.emptyTitle) }
                P({ classes("as-setting-hint") }) { Text(model.emptyText) }
            }
        }

        else -> {
            if (isAddFirst) model.add?.let { ActionRow(it, isAdding = true) }
            Ul({ classes("as-things") }) {
                items.forEach { item -> key(item.id) { ItemView(item, moreActions(item.id) + item.actions, onOpen) } }
            }
        }
    }
    if (!isAddFirst) model.add?.let { ActionRow(it, isAdding = true) }
    model.actions.forEach { action -> key(action.id) { ActionRow(action) } }
    model.fold?.let { fold ->
        var isOpen by remember { mutableStateOf(false) }
        AdvancedButton("${fold.title} (${fold.items.size})", isOpen) { isOpen = !isOpen }
        if (isOpen) {
            Ul({ classes("as-things") }) {
                fold.items.forEach { item -> key(item.id) { ItemView(item, item.actions, onOpen) } }
            }
        }
    }
}

@Composable
private fun ItemView(
    item: ThingItem,
    actions: List<ThingAction>,
    onOpen: (id: String) -> Unit,
) {
    val menu = actions.toMenu()
    Li({
        classes("as-thing")
        if (item.state == ThingState.OFF) classes("is-off")
    }) {
        if (item.canOpen) {
            Button({
                classes("as-thing-main")
                attr("type", "button")
                attr("aria-haspopup", "dialog")
                onClick { onOpen(item.id) }
            }) {
                ItemContent(item)
                if (menu.all { it.isEmpty() }) BiIcon("bi-chevron-right", listOf("as-row-chevron"))
            }
        } else {
            Div({ classes("as-thing-main") }) { ItemContent(item) }
        }
        OverflowMenu(menu, label = "More options for ${item.title}")
    }
}

@Composable
private fun ItemContent(item: ThingItem) {
    val person = item.person
    Span({ classes("as-thing-icon") }) {
        if (person == null) BiIcon(settingIcon(item.icon)) else Avatar(person.displayName, AVATAR_SIZE, person.avatarColor)
    }
    Span({ classes("as-setting-text") }) {
        Span({ classes("as-setting-label") }) { Text(item.title) }
        item.text?.let { text ->
            Span({
                classes("as-setting-hint")
                if (item.state == ThingState.WARNING) classes("as-text-warning")
            }) { Text(text) }
        }
    }
    if (item.state == ThingState.BUSY) Span({ classes("spinner-border", "spinner-border-sm") })
}

@Composable
private fun ActionRow(
    action: ThingAction,
    isAdding: Boolean = false,
) {
    Button({
        classes("as-setting-row", "as-thing-action")
        if (isAdding) classes("is-adding")
        if (action.isDangerous) classes("is-dangerous")
        attr("type", "button")
        if (!action.isEnabled || action.isBusy) disabled()
        onClick { action.onRun() }
    }) {
        Span({ classes("as-thing-icon") }) {
            val icon = if (isAdding) "bi-plus-lg" else action.icon?.let(::actionIcon)
            if (icon != null) BiIcon(icon)
        }
        Span({ classes("as-setting-text") }) {
            Span({ classes("as-setting-label") }) { Text(action.title) }
            action.help?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
        }
        if (action.isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
    }
}

@Composable
private fun BannerView(banner: ThingBanner) {
    Div({
        classes("as-things-banner")
        attr("role", "status")
    }) {
        BiIcon("bi-info-circle")
        Div({ classes("as-setting-text") }) { Text(banner.text) }
        banner.action?.let { action ->
            FooterButton(action.title, action.isEnabled && !action.isBusy, action.isDangerous, action.help, onClick = action.onRun)
        }
    }
}

/** Nobody tells about changes that were made in another tab. */
@Composable
internal fun RetryWhenVisible(onRetry: () -> Unit) {
    val currentOnRetry by rememberUpdatedState(onRetry)
    DisposableEffect(Unit) {
        val listener = { _: Event -> if (document.asDynamic().visibilityState == "visible") currentOnRetry() }
        document.addEventListener("visibilitychange", listener)
        onDispose { document.removeEventListener("visibilitychange", listener) }
    }
}
