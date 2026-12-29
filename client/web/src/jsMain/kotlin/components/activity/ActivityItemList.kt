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
package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.util.name
import anystream.client.util.place
import anystream.client.util.problemText
import anystream.components.ErrorBar
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.presentation.server.ActivityItemGroup
import anystream.presentation.server.ActivityItemsModel
import anystream.screens.settings.sections.LoadingText
import anystream.util.bootstrapIcon
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val ITEMS_SHOWN = 10
private const val MORE_ITEMS = 50

/** The files or titles of a task or of finished work. */
@Composable
internal fun ActivityItemList(model: ActivityItemsModel) {
    val groups = model.groups
    Div({ classes("as-activity-items") }) {
        when {
            groups == null && model.hasFailed -> ErrorBar("Couldn't load the details.", model.onRetry)
            groups == null -> LoadingText()
            groups.isEmpty() -> P({ classes("as-activity-item-detail") }) { Text(ActivityItemsModel.NONE) }
            else -> groups.forEach { group -> key(group.title) { ItemGroup(group) } }
        }
        if (model.isShortened) P({ classes("as-activity-item-detail") }) { Text(ActivityItemsModel.SHORTENED) }
    }
}

@Composable
private fun ItemGroup(group: ActivityItemGroup) {
    var shown by remember { mutableIntStateOf(ITEMS_SHOWN) }
    H4 { Text(group.title) }
    Ul({
        classes("list-unstyled")
        attr("aria-label", group.title)
        if (group.state == ActivityItemState.RUNNING) style { property("--as-rows", "${group.rows}") }
    }) { group.items.take(shown).forEach { Li { ItemRow(it) } } }
    if (group.items.size > shown) {
        Button({
            classes("as-activity-more")
            type(ButtonType.Button)
            attr("aria-label", "Show more: ${group.title}")
            onClick { shown += MORE_ITEMS }
        }) { Text("Show more") }
    }
}

@Composable
private fun ItemRow(item: ActivityItem) {
    BiIcon(item.mediaKind?.bootstrapIcon ?: "bi-file-earmark")
    Div({ classes("as-activity-item-text") }) {
        Div({ item.fileName?.let { title(it) } }) { Text(item.name) }
        val fileName = item.fileName.takeIf { item.state == ActivityItemState.FAILED }
        val detail = listOfNotNull(item.place, fileName).joinToString(" · ")
        if (detail.isNotEmpty()) Div({ classes("as-activity-item-detail") }) { Text(detail) }
        item.problemText?.let { Div({ classes("as-activity-item-detail", "as-text-warning") }) { Text(it) } }
    }
    item.finishedAt?.let { Span({ classes("as-activity-item-detail", "text-nowrap") }) { Text(it.toFinishedTime()) } }
}
