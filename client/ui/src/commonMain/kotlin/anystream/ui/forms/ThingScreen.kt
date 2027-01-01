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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingGroup
import anystream.presentation.settings.things.ThingPage
import anystream.presentation.settings.things.ThingRow
import anystream.presentation.settings.things.ThingsModel
import anystream.ui.components.BackButton
import anystream.ui.components.ErrorState
import anystream.ui.components.MessageBar
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsGroup
import anystream.ui.sites.AddSiteScreen
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsVertically

/**
 * The page of one thing, like a webhook. Each of its rows is a topic with a form of its own.
 *
 * @param moreActions of the thing that only this device has, like downloading a backup.
 */
@Composable
internal fun ThingScreen(
    model: ThingsModel,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    moreActions: (id: String) -> List<ThingAction> = { emptyList() },
) {
    val page = model.open
    val hasCode = LocalKeyFocus.current.isTelevision && LocalFormServer.current?.link != null
    ReloadThings(model.onRetry, isEnteredElsewhere = hasCode && page?.form != null)
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Without the title, which is larger below.
            if (onBackClick != null && !LocalKeyFocus.current.isTelevision) {
                Box(Modifier.listWidth().heightIn(min = 56.dp), contentAlignment = Alignment.CenterStart) { BackButton(onBackClick) }
            }
            when {
                page != null -> {
                    key(page.id) { PageContent(page, moreActions(page.id)) }
                }

                model.hasFailed && model.items == null -> {
                    ErrorState("Couldn't load this. Check your connection.", model.onRetry)
                }

                model.steps == null && model.addSite == null -> {
                    LoadingRows(count = 5)
                }
            }
        }
        model.feedback?.let { feedback ->
            key(feedback) {
                MessageBar(
                    message = feedback.text,
                    onDismiss = feedback.onShown,
                    onUndo = feedback.onUndo,
                    modifier = Modifier.align(Alignment.BottomCenter).bottomInset(),
                )
            }
        }
    }
    page?.form?.let { FormSheet(it) }
    page?.question?.let { QuestionDialog(it) }
    page?.rename?.let { RenameSheet(it) }
    model.steps?.let { StepsScreen(it) }
    model.addSite?.let { AddSiteScreen(it) }
}

@Composable
private fun PageContent(
    page: ThingPage,
    moreActions: List<ThingAction>,
) {
    var isAdvancedShown by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    Column(
        Modifier
            .fillMaxSize()
            .fadesAtEnds(scroll)
            .scrollsVertically(scroll)
            .listWidth()
            .bottomInset()
            .padding(bottom = Space.l),
    ) {
        PageHeader(page)
        page.warning?.let { FormProblem(it, Modifier.padding(horizontal = Space.m).padding(top = Space.m)) }
        val groups = page.groups + listOfNotNull(
            moreActions.takeIf { it.isNotEmpty() }?.let { actions -> ThingGroup(null, null, actions.map { ThingRow.Run(it) }) },
        )
        // What can't be undone stays at the end.
        val end = groups.lastOrNull()?.takeIf { group ->
            groups.size > 1 &&
                group.rows.all { (it as? ThingRow.Run)?.action?.isDangerous == true }
        }
        (groups - listOfNotNull(end).toSet()).forEachIndexed { index, group -> key(index) { GroupRows(group, hasFirst = index == 0) } }
        val count = page.advanced.sumOf { it.rows.size }
        if (count > 0) {
            SettingsGroup(title = null) {
                ExpandableRow("Advanced ($count)", isAdvancedShown, onClick = { isAdvancedShown = !isAdvancedShown })
            }
            if (isAdvancedShown) {
                // The row above it already has this name.
                page.advanced.forEachIndexed { index, group ->
                    key(index) { GroupRows(if (group.title == "Advanced") group.copy(title = null) else group, hasFirst = false) }
                }
            }
        }
        end?.let { GroupRows(it, hasFirst = false) }
    }
}

@Composable
private fun PageHeader(page: ThingPage) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m).padding(top = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (page.person != null) {
            ThingImage(page.icon, page.person, 56.dp)
        } else if (thingIcon(page.icon) != null) {
            Box(Modifier.size(56.dp).clip(Corners.large).background(colors.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                ThingImage(page.icon, null, 28.dp)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = page.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            page.text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
        }
    }
}

/** @param hasFirst whether the focus starts in it. */
@Composable
private fun GroupRows(
    group: ThingGroup,
    hasFirst: Boolean,
) {
    val hasEntries = group.rows.any { it is ThingRow.Entry }
    // An entry can only be removed, which nobody comes for first.
    val firstRow = group.rows.indexOfFirst { it !is ThingRow.Entry }.coerceAtLeast(0)
    SettingsGroup(group.title, description = group.help, lineStart = if (hasEntries) ICON_LINE else Space.m) {
        group.rows.forEachIndexed { index, row ->
            ThingRowItem(row, isFirst = hasFirst && index == firstRow, icon = if (hasEntries) Icons.Rounded.Add else null)
        }
    }
}
