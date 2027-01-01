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
package anystream.ui.server

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import anystream.presentation.server.FilesModel
import anystream.routing.OverviewPage
import anystream.ui.components.EmptyState
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.RenameSheet
import anystream.ui.manage.TitleFinderSheet
import anystream.ui.settings.ActionRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.listWidth

/** The files that nobody can assign without help. The list of all files is only on web. */
@Composable
internal fun FilesPage(
    model: FilesModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    model.rename?.let { RenameSheet(it) }
    var reviewedGroup by rememberSaveable { mutableStateOf<String?>(null) }
    val groups = model.attention
    if (groups?.isEmpty() == true && !model.hasMore && !model.isServerOutdated) {
        ServerPageBox(model.feedback, modifier) {
            Column(Modifier.fillMaxSize()) {
                ScreenHeader(OverviewPage.FILES.title, onBackClick, Modifier.listWidth())
                EmptyState("No files need attention", Icons.Rounded.CheckCircle)
            }
        }
        model.titleFinder?.let { TitleFinderSheet(it) }
        EpisodeSheets(model.episodeFiles, model.episodePicker)
        return
    }
    ServerSettings(OverviewPage.FILES.title, model.feedback, onBackClick, modifier) {
        when {
            model.isServerOutdated -> {
                SettingsMessage("Update your server to see the files that need attention.", Modifier.padding(vertical = Space.xs))
            }

            else -> {
                SettingsGroup("Needs attention") {
                    if (LocalKeyFocus.current.isTelevision && groups != null) {
                        groups.forEachIndexed { index, group ->
                            InfoRow(group.name, group.details, isFirst = index == 0)
                            group.onImprove?.let { ActionRow("Improve match", it) }
                        }
                        if (model.hasFailed) {
                            RetryMessage("Couldn't load these files.", model.onRetry, isFirst = groups.isEmpty())
                        } else if (model.hasMore) {
                            ActionRow("Show more", model.onShowMore, isFirst = groups.isEmpty())
                        }
                        SettingsMessage(FIX_ELSEWHERE, Modifier.padding(vertical = Space.xs))
                    } else {
                        AttentionRows(
                            groups = groups,
                            hasMore = model.hasMore,
                            hasFailed = model.hasFailed,
                            onShowMore = model.onShowMore,
                            onRetry = model.onRetry,
                            onReviewClick = { reviewedGroup = it.id },
                            isFirst = true,
                        )
                    }
                }
            }
        }
    }
    val shownGroup = groups?.firstOrNull { it.id == reviewedGroup }
    // It can come back with the same ID, which shouldn't open the sheet again.
    LaunchedEffect(reviewedGroup, groups == null, shownGroup == null) {
        if (groups != null && shownGroup == null) reviewedGroup = null
    }
    shownGroup?.let { ReviewSheet(it, onDismiss = { reviewedGroup = null }) }
    model.titleFinder?.let { TitleFinderSheet(it) }
    EpisodeSheets(model.episodeFiles, model.episodePicker)
}
