/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.LibraryScreenModel
import anystream.ui.components.BackButton
import anystream.ui.components.StatusScreen

@Composable
fun LibraryScreen(
    model: LibraryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onClick = onBackClick)
            Text(
                text = (model as? LibraryScreenModel.Loaded)?.library?.name.orEmpty(),
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        AnimatedContent(targetState = model) { targetState ->
            when (targetState) {
                is LibraryScreenModel.Loaded -> {
                    if (targetState.mediaItems.isEmpty()) {
                        StatusScreen(message = "This library is empty.")
                    } else {
                        MediaItemGrid(
                            mediaItems = targetState.mediaItems,
                            onMediaClick = onMediaClick,
                            onPlayMediaClick = onPlayMediaClick,
                        )
                    }
                }

                LibraryScreenModel.Loading -> {
                    StatusScreen()
                }

                is LibraryScreenModel.LoadingFailed -> {
                    StatusScreen(
                        message = "Couldn't load this library.",
                        onRetry = targetState.onRetry,
                    )
                }

                LibraryScreenModel.NotFound -> {
                    StatusScreen(message = "Library not found.")
                }
            }
        }
    }
}
