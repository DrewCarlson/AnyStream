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
package anystream.ui.person

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.person.PersonTitleModel
import anystream.ui.components.BackButton
import anystream.ui.components.PersonImage
import anystream.ui.components.PosterCard
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.util.windowSize

@Composable
fun PersonScreen(
    model: PersonScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        BackButton(onClick = onBackClick)
        when (model) {
            is PersonScreenModel.Loaded -> PersonTitles(model, onMediaClick)
            is PersonScreenModel.LoadingFailed -> StatusScreen(message = "Couldn't load this person.", onRetry = model.onRetry)
            PersonScreenModel.Loading -> StatusScreen()
            PersonScreenModel.NotFound -> StatusScreen(message = "This server doesn't know more about this person.")
        }
    }
}

@Composable
private fun PersonTitles(
    model: PersonScreenModel.Loaded,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val size = windowSize
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(size.minGridPosterWidth),
            modifier = Modifier.contentWidth(),
            verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
            horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp + navigationBarHeight()),
        ) {
            item(key = "person", span = { GridItemSpan(maxLineSpan) }) { PersonHeader(model) }
            titles("Movies", model.movies, model.userStates, isFirst = true, onMediaClick)
            titles("Shows", model.tvShows, model.userStates, isFirst = model.movies.isEmpty(), onMediaClick)
        }
    }
}

@Composable
private fun PersonHeader(model: PersonScreenModel.Loaded) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = 8.dp),
    ) {
        PersonImage(model.person, size = 112.dp)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = model.person.name,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = when (val count = model.movies.size + model.tvShows.size) {
                    0 -> "No titles in your library"
                    1 -> "1 title in your library"
                    else -> "$count titles in your library"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = SecondaryTextColor,
            )
        }
    }
}

private fun LazyGridScope.titles(
    name: String,
    titles: List<PersonTitleModel>,
    userStates: Map<MetadataId, UserMediaState>,
    isFirst: Boolean,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    if (titles.isEmpty()) return
    item(key = name, span = { GridItemSpan(maxLineSpan) }) {
        Text(
            text = name,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
    }
    itemsIndexed(titles, key = { _, (title) -> title.id.value }) { index, (title, role) ->
        Column {
            PosterCard(
                title = title.name,
                mediaId = title.id,
                onClick = { onMediaClick(title.id) },
                onPlayClick = null,
                width = Dp.Unspecified,
                subtitle = title.year,
                state = userStates[title.id],
                isFirst = isFirst && index == 0,
            )
            if (role.isNotEmpty()) {
                Text(
                    text = role,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
