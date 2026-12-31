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
package anystream.ui.requests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.presentation.releases.ReleaseFileChoiceModel
import anystream.presentation.releases.ReleaseFileModel
import anystream.ui.forms.FramePlace
import anystream.ui.forms.ListFrame
import anystream.ui.forms.OptionColor
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.PressSurface
import anystream.ui.forms.detailColor
import anystream.ui.forms.fieldSpace
import anystream.ui.forms.optionHeight
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize

/** Asks which file of a release is wanted. Pressing one downloads it. */
@Composable
internal fun ReleaseFileDialog(
    model: ReleaseFileChoiceModel,
    modifier: Modifier = Modifier,
) {
    val place = when {
        LocalKeyFocus.current.isTelevision -> FramePlace.PANEL
        windowSize == WindowSize.COMPACT -> FramePlace.SHEET
        else -> FramePlace.DIALOG
    }
    val state = rememberLazyListState()
    // A TV has no browser.
    val links = if (place == FramePlace.PANEL) emptyList() else model.links
    ListFrame(place, model.title, model.onDismiss, modifier) {
        LazyColumn(
            state = state,
            modifier = Modifier.fadesAtEnds(state, colors.surfaceContainer).scrollsToEnds(state),
            contentPadding = PaddingValues(start = fieldSpace, top = Space.xxs, end = fieldSpace, bottom = fieldSpace),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            item(key = "text") {
                Text(
                    text = model.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Space.xs),
                )
            }
            itemsIndexed(model.files, key = { _, file -> file.id }) { index, file -> FileRow(file, isFirst = index == 0) }
            items(links, key = { it.url }) { ReleaseSiteLink(it) }
        }
    }
}

@Composable
private fun FileRow(
    file: ReleaseFileModel,
    isFirst: Boolean,
) = PressSurface(
    pressModifier = Modifier.clickable(onClickLabel = "Download", role = Role.Button, onClick = file.onChoose),
    modifier = Modifier.keepsFocus(isFirst),
    shape = OptionCorners,
    color = OptionColor,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = optionHeight).padding(horizontal = Space.m, vertical = Space.s),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(remember(file.name) { breakableReleaseName(file.name) }, style = MaterialTheme.typography.bodyLarge)
        file.text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = detailColor) }
    }
}
