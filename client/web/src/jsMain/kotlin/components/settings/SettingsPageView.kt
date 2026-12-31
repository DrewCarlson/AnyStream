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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.api.SettingsConnection
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.activity.BiIcon
import anystream.components.prefersReducedMotion
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingPlace
import anystream.presentation.settings.pages.SettingsModel
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import web.dom.Element
import web.resize.ResizeObserver
import kotlin.js.Json
import kotlin.js.json
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val GROUP_ID = "data-group"
private const val SERVER_SECTION = "server"
private const val HOME_PAGE = "home"

private const val PLACE_CHECKS = 40
private val PLACE_CHECK_INTERVAL = 25.milliseconds
private val PLACE_KEPT = 30.seconds
private val USER_INPUTS = listOf("wheel", "touchstart", "pointerdown", "mousedown", "keydown")

/** The heading of a page of the settings, for those that don't come from the server as well. */
@Composable
internal fun SettingsHeading(
    title: String,
    note: String? = null,
    actions: @Composable () -> Unit = {},
) {
    Div({ classes("as-settings-heading") }) {
        Div({ classes("as-setting-text") }) {
            H1 { Text(title) }
            if (note != null) P({ classes("as-setting-hint") }) { Text(note) }
        }
        actions()
    }
}

/**
 * @param place the id of the group or setting that a link or the search leads to.
 * @param placeCount another number leads to the same [place] again.
 * @param above what the client adds to a group, before its rows.
 * @param slot draws the group with this name.
 */
@Composable
internal fun SettingsPageView(
    page: SettingPageModel,
    model: SettingsModel,
    place: String?,
    placeCount: Int = 0,
    above: @Composable (group: SettingGroupModel) -> Unit = {},
    slot: @Composable (name: String) -> Unit,
) {
    var root by remember(page.id) { mutableStateOf<HTMLElement?>(null) }
    var openRow by remember(page.id) { mutableStateOf<String?>(null) }
    val groups = page.groups + page.advanced
    val hasScopes = page.id == HOME_PAGE || groups.mapNotNull { it.scope }.distinct().size > 1

    @Composable
    fun Groups(groups: List<SettingGroupModel>) {
        groups.toBlocks().forEach { block ->
            key(block.head.id) {
                GroupView(block, hasScopes, onOpen = { openRow = it }, above, slot)
            }
        }
    }
    key(page.id) {
        Div({
            classes("as-settings-view")
            ref {
                root = it
                onDispose { root = null }
            }
        }) {
            SettingsHeading(page.title)
            ProblemView(page, model)
            Groups(page.groups)
            if (page.advanced.isNotEmpty()) {
                AdvancedButton("Advanced (${page.advancedCount})", model.isAdvancedShown) {
                    model.onShowAdvanced(!model.isAdvancedShown)
                }
                if (model.isAdvancedShown) Groups(page.advanced)
            }
        }
        val row = groups
            .flatMap { (it.content as? SettingGroupContent.Rows)?.rows.orEmpty() }
            .find { it.id == openRow }
        if (row != null) ValueDialog(row, onClose = { openRow = null })
        model.form?.let { form -> key(form.id) { FormDialog(form.title, form) } }
        ShowPlace(root, page, model, place, placeCount)
    }
    FeedbackToast(model.feedback)
}

@Composable
private fun ProblemView(
    page: SettingPageModel,
    model: SettingsModel,
) {
    val problem = model.problem ?: return
    val section = model.sections.find { section -> section.pages.any { it.id == page.id } }
    if (section?.id != SERVER_SECTION) return
    if (model.connection == SettingsConnection.UNSUPPORTED) {
        P({
            classes("as-settings-problem")
            attr("role", "status")
        }) { Text(problem) }
    } else {
        ErrorBar(problem, onRetry = model.onRetry)
    }
}

/** Forms are rows of one list, below the heading before them. */
private class GroupBlock(
    val head: SettingGroupModel,
    val forms: List<SettingGroupModel>,
)

private fun List<SettingGroupModel>.toBlocks(): List<GroupBlock> {
    val blocks = mutableListOf<GroupBlock>()
    forEach { group ->
        val last = blocks.lastOrNull()
        val canJoin = last != null && (last.head.content == SettingGroupContent.Heading || last.forms.isNotEmpty())
        if (group.content is SettingGroupContent.Form && canJoin) {
            blocks[blocks.lastIndex] = GroupBlock(last.head, last.forms + group)
        } else {
            blocks += GroupBlock(group, listOf(group).filter { it.content is SettingGroupContent.Form })
        }
    }
    return blocks
}

@Composable
private fun GroupView(
    block: GroupBlock,
    hasScopes: Boolean,
    onOpen: (row: String) -> Unit,
    above: @Composable (group: SettingGroupModel) -> Unit,
    slot: @Composable (name: String) -> Unit,
) {
    val group = block.head
    val isForm = group.content is SettingGroupContent.Form
    Div({
        classes("as-settings-group")
        // Then the text of the group tells it, and not each row again.
        val rows = (group.content as? SettingGroupContent.Rows)?.rows.orEmpty()
        if (group.help != null && rows.isNotEmpty() && rows.all { it.needsRestart }) classes("is-for-restart")
        attr(GROUP_ID, group.id)
    }) {
        val title = group.title.takeUnless { isForm }
        val scope = group.scope.takeIf { hasScopes }
        if (title != null || scope != null) {
            Div({ classes("as-settings-group-heading") }) {
                if (title != null) H2 { Text(title) }
                if (scope != null) Span({ classes("as-setting-hint") }) { Text(scope) }
            }
        }
        group.help?.takeUnless { isForm }?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        above(group)
        when (val content = group.content) {
            is SettingGroupContent.Rows -> content.rows.forEach { row ->
                key(row.id) { SettingRowView(row, onOpen = { onOpen(row.id) }) }
            }

            is SettingGroupContent.Screen -> slot(content.name)

            is SettingGroupContent.Elsewhere -> CardLink(content.path, { classes("as-setting-row") }) {
                Div({ classes("as-setting-text", "as-setting-label") }) { Text(group.title ?: "Open") }
                BiIcon("bi-chevron-right", listOf("as-row-chevron"))
            }

            is SettingGroupContent.Form, SettingGroupContent.Heading -> Unit
        }
        block.forms.forEach { form -> key(form.id) { FormRow(form) } }
    }
}

@Composable
private fun FormRow(group: SettingGroupModel) {
    val content = group.content as SettingGroupContent.Form
    Button({
        classes("as-setting-row")
        attr("type", "button")
        attr("aria-haspopup", "dialog")
        attr(ROW_ID, group.id)
        onClick { content.onOpen() }
    }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(group.title.orEmpty()) }
            group.help?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
        }
        val text = content.text
        if (text == null) {
            Span({ classes("as-setting-loading", "as-shimmer") })
        } else {
            Span({ classes("as-setting-value") }) { Text(text) }
        }
        BiIcon("bi-chevron-right", listOf("as-row-chevron"))
    }
}

/** Unfolds or opens what [id] is in, and shows it once. */
@Composable
private fun ShowPlace(
    root: HTMLElement?,
    page: SettingPageModel,
    model: SettingsModel,
    id: String?,
    count: Int,
) {
    val place = id?.let(model::findPlace)?.takeIf { it.pageId == page.id && it.groupId != null }
    val currentModel by rememberUpdatedState(model)
    LaunchedEffect(root, place?.groupId, place?.id, count) {
        if (root == null || place == null) return@LaunchedEffect
        if (place.isAdvanced && !currentModel.isAdvancedShown) currentModel.onShowAdvanced(true)
        if (place.isInForm) {
            val group = (page.groups + page.advanced).find { it.id == place.groupId }
            (group?.content as? SettingGroupContent.Form)?.onOpen()
        }
        repeat(PLACE_CHECKS) {
            val element = root.findPlace(place)
            if (element != null) {
                element.present()
                if (!place.isInForm) root.keepInPlace { root.findPlace(place) }
                return@LaunchedEffect
            }
            delay(PLACE_CHECK_INTERVAL)
        }
    }
}

/** Lists above it can still load and push it away. Follows it until the user does something. */
private suspend fun HTMLElement.keepInPlace(find: () -> HTMLElement?) {
    val hasTouched = CompletableDeferred<Unit>()
    val onInput: (Event) -> Unit = { hasTouched.complete(Unit) }
    val observer = ResizeObserver { _, _ -> if (hasTouched.isActive) find()?.scrollToCenter() }
    USER_INPUTS.forEach { window.addEventListener(it, onInput, true) }
    try {
        observer.observe(unsafeCast<Element>())
        withTimeoutOrNull(PLACE_KEPT) { hasTouched.await() }
    } finally {
        observer.disconnect()
        USER_INPUTS.forEach { window.removeEventListener(it, onInput, true) }
    }
}

private fun HTMLElement.findPlace(place: SettingPlace): HTMLElement? {
    val id = place.id
    val groupId = place.groupId.orEmpty()
    return when {
        id != null && place.isInForm -> document.querySelector(".as-form-dialog")?.findWith(ROW_ID, id)

        id != null -> findWith(ROW_ID, id)

        // The group of a form is a row.
        else -> findWith(ROW_ID, groupId) ?: findWith(GROUP_ID, groupId)
    }
}

private fun HTMLElement.present() {
    scrollToCenter()
    val control = if (hasAttribute(GROUP_ID)) null else findRowControl()
    if (control == null) tabIndex = -1
    (control ?: this).focusInPlace()
    val frames: Array<Json>
    val duration: Int
    if (prefersReducedMotion()) {
        val outline = json("outline" to "2px solid #fff", "outlineOffset" to "4px")
        frames = arrayOf(outline, outline)
        duration = 2000
    } else {
        val color = "rgba(255, 8, 28, .2)"
        frames = arrayOf(
            json("backgroundColor" to color),
            json("backgroundColor" to color, "offset" to 0.55),
            json("backgroundColor" to "transparent"),
        )
        duration = 2200
    }
    // Not a class, as the next change of the row would take it away.
    asDynamic().animate(frames, json("duration" to duration, "easing" to "ease-out"))
}
