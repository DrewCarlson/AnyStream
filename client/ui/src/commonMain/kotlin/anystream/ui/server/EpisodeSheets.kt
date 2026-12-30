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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.server.EpisodeChoice
import anystream.presentation.server.EpisodeFilesModel
import anystream.presentation.server.EpisodePickerModel
import anystream.presentation.server.SeasonChoice
import anystream.ui.components.BottomSheet
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.manage.MatchRow
import anystream.ui.manage.Picture
import anystream.ui.manage.SearchField
import anystream.ui.manage.SheetHeader
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusShape
import anystream.ui.util.takesFocus

private const val EPISODE_RATIO = 16f / 9
private const val PICTURE_WIDTH = 320

/** At most one of them is open. */
@Composable
internal fun EpisodeSheets(
    files: EpisodeFilesModel?,
    picker: EpisodePickerModel?,
) {
    if (picker != null) {
        EpisodePickerSheet(picker)
    } else if (files != null) {
        EpisodeFilesSheet(files)
    }
}

@Composable
private fun EpisodeFilesSheet(model: EpisodeFilesModel) {
    BottomSheet(model.onDismiss) {
        SheetTitle("Choose episodes", model.name)
        val files = model.files
        when {
            files != null -> files.forEach { file ->
                key(file.id) {
                    MenuRow(file.fileName, icon = null, file.onChoose, detail = file.details, isEnabled = !file.isProcessing)
                }
            }

            model.hasFailed -> RetryMessage("Couldn't load the files.", model.onRetry)

            else -> LoadingRows(count = 2)
        }
    }
}

@Composable
private fun EpisodePickerSheet(model: EpisodePickerModel) {
    val search = model.showSearch
    val isBusy = model.isLoading || model.isSaving
    BottomSheet(
        onDismiss = model.onDismiss,
        header = { SheetHeader(if (search == null) "Choose episode" else "Choose show", model.error ?: model.fileName, isBusy) },
        footer = { if (search == null) PickerFooter(model) },
    ) {
        // The fields keep what was typed only while they are shown.
        key(search == null) {
            if (search == null) Episodes(model) else ShowSearch(search, model)
        }
    }
}

@Composable
private fun ShowSearch(
    search: EpisodePickerModel.ShowSearch,
    model: EpisodePickerModel,
) {
    search.onBack?.let { MenuRow("Back to the episodes", Icons.AutoMirrored.Rounded.ArrowBack, it) }
    SearchField("Name of the show", search.query, search.onQueryChange, search.onSearch, Modifier.takesFocus())
    MenuRow("Search", Icons.Rounded.Search, search.onSearch, isEnabled = !search.isSearching && search.query.isNotBlank())
    Problem(model)
    search.options?.forEach { MatchRow(it, isEnabled = !search.isSearching) }
}

@Composable
private fun Problem(model: EpisodePickerModel) {
    model.message?.let { SettingsMessage(it, Modifier.padding(horizontal = Space.xs)) }
    model.onRetry?.let { MenuRow("Try again", Icons.Rounded.Refresh, it) }
}

@Composable
private fun Episodes(model: EpisodePickerModel) {
    val showTitle = model.showTitle
    if (showTitle != null) {
        MenuRow(showTitle, Icons.Rounded.Tv, model.onChangeShow, detail = "Choose another show", isEnabled = model.canChangeShow)
    } else if (model.canChangeShow) {
        MenuRow("Choose another show", Icons.Rounded.Tv, model.onChangeShow)
    }
    Problem(model)
    if (!model.hasEpisodes || model.isLoading) return
    if (model.filter.isBlank()) {
        EpisodeGroup("Current match", model.current, model.isMultiple)
        EpisodeGroup("Suggested", model.suggested, model.isMultiple)
    }
    GroupHeading("All episodes")
    SearchField("Title or number", model.filter, model.onFilterChange, onSearch = {})
    if (model.filter.isBlank() && model.seasons.size > 1) Seasons(model.seasons)
    model.episodes.forEach { key(it.id) { EpisodeRow(it, model.isMultiple) } }
    if (model.hasMore) MenuRow("Show more", Icons.Rounded.ExpandMore, model.onShowMore)
}

@Composable
private fun Seasons(seasons: List<SeasonChoice>) {
    val selected = seasons.indexOfFirst { it.isSelected }
    val state = rememberLazyListState(selected.coerceAtLeast(0))
    LaunchedEffect(selected) { if (selected >= 0) state.animateScrollToItem(selected) }
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        items(seasons, key = { it.number }) { ChoiceChip(it.name, it.isSelected, it.onSelect, Modifier.widthIn(max = 280.dp)) }
    }
}

@Composable
private fun EpisodeGroup(
    name: String,
    episodes: List<EpisodeChoice>,
    isMultiple: Boolean,
) {
    if (episodes.isEmpty()) return
    GroupHeading(name)
    episodes.forEach { key(it.id) { EpisodeRow(it, isMultiple) } }
}

@Composable
private fun GroupHeading(name: String) =
    Text(
        text = name,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs).semantics { heading() },
    )

@Composable
private fun EpisodeRow(
    episode: EpisodeChoice,
    isMultiple: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusShape(Corners.small)
            .toggleable(episode.isChosen, role = if (isMultiple) Role.Checkbox else Role.RadioButton) { episode.onChoose() }
            .padding(horizontal = Space.l, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isMultiple) {
            Checkbox(checked = episode.isChosen, onCheckedChange = null)
        } else {
            RadioButton(selected = episode.isChosen, onClick = null)
        }
        val url = episode.metadataId?.let { LocalImageProvider.current.url("poster", it, PICTURE_WIDTH) } ?: episode.pictureUrl
        Picture(url, Modifier.width(96.dp).aspectRatio(EPISODE_RATIO))
        Column(Modifier.weight(1f)) {
            Text(
                text = "${episode.number} · ${episode.title}",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Detail(listOfNotNull(episode.airDate, episode.otherFiles).joinToString(" · "))
            Detail(episode.overview.orEmpty())
        }
    }
}

@Composable
private fun Detail(text: String) {
    if (text.isEmpty()) return
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PickerFooter(model: EpisodePickerModel) {
    if (model.isLoading || (!model.hasEpisodes && model.extraLabel == null)) return
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs)) {
        if (model.hasEpisodes) ChosenEpisodes(model)
        model.extraLabel?.let { label ->
            TextButton(model.onSaveAsExtra, Modifier.fillMaxWidth(), enabled = !model.isSaving) { Text(label) }
        }
    }
}

@Composable
private fun ChosenEpisodes(model: EpisodePickerModel) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusShape(Corners.small)
                .toggleable(model.isMultiple, role = Role.Checkbox, onValueChange = model.onMultipleChange)
                .padding(vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = model.isMultiple, onCheckedChange = null)
            Text("Several episodes in this file", style = MaterialTheme.typography.bodyMedium)
        }
        model.chosenLabel?.let {
            Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Button(model.onSave, Modifier.fillMaxWidth().padding(vertical = Space.xs), enabled = model.canSave) { Text(model.saveLabel) }
    }
}
