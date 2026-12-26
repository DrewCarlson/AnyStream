/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import anystream.presentation.media.EpisodeOrdersModel
import anystream.presentation.media.credit
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.theme.Space
import anystream.ui.util.takesFocus

/** Lets the user choose how the episodes of a show are arranged. */
@Composable
internal fun EpisodeOrdersSheet(model: EpisodeOrdersModel) {
    BottomSheet(model.onDismiss, header = { Header(model) }) {
        // The focus stays where it is when another one gets selected.
        val firstFocus = remember { (model.choices.find { it.isSelected } ?: model.choices.first()).option?.id }
        model.choices.forEach { choice ->
            MenuRow(
                label = choice.name,
                icon = null,
                onClick = { model.onChoose(choice) },
                modifier = Modifier.takesFocus(choice.option?.id == firstFocus),
                isSelected = choice.isSelected,
                detail = choice.detail,
                isEnabled = !model.isUpdating,
            )
        }
        model.onMatchFiles?.let {
            HorizontalDivider(Modifier.padding(vertical = Space.xxs))
            MenuRow(
                label = "Match files again",
                icon = Icons.Rounded.Refresh,
                onClick = it,
                detail = if (model.isMatched) "Your files use this order now" else "If your file names are numbered in this order",
                isEnabled = !model.isUpdating && !model.isMatched,
            )
        }
        model.sources.forEach { Line(it.credit, MaterialTheme.typography.bodySmall) }
    }
}

/** What happens takes the place of the description, so that nothing moves and it is never scrolled away. */
@Composable
private fun Header(model: EpisodeOrdersModel) {
    Column {
        SheetTitle("Episode order")
        Line(
            text = if (model.isUpdating) "Updating episodes…" else model.message ?: "Choose how episodes are sorted into seasons.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Box(Modifier.fillMaxWidth().height(Space.s).padding(horizontal = Space.l)) {
            if (model.isUpdating) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Line(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Text(text, modifier.padding(horizontal = Space.l, vertical = Space.xs), color = SecondaryTextColor, style = style)
}
