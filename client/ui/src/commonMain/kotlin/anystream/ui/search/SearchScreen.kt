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
package anystream.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.SearchResponse
import anystream.presentation.search.SearchScreenModel
import anystream.ui.components.StatusScreen
import anystream.ui.util.LocalImageProvider
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private val hintColor = Color(0xFF9E9E9E)

@Composable
internal fun SearchScreen(
    model: SearchScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SearchField(
            query = model.query,
            onQueryChange = model.onQueryChanged,
            modifier = Modifier
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp)
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
        )
        Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
            // The first search shows a spinner instead.
            if (model.isSearching && model.state is SearchScreenModel.State.Loaded) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Updating results" },
                )
            }
        }

        val statusModifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        when (val state = model.state) {
            SearchScreenModel.State.Idle -> {
                StatusScreen(message = "Find movies, shows and episodes in your library.")
            }

            SearchScreenModel.State.Loading -> {
                StatusScreen(modifier = Modifier.semantics { contentDescription = "Searching" })
            }

            is SearchScreenModel.State.Loaded -> {
                SearchResults(
                    results = state.results,
                    onMediaClick = onMediaClick,
                    onPlayMediaClick = onPlayMediaClick,
                    scrollToTopRequests = scrollToTopRequests,
                )
            }

            is SearchScreenModel.State.NoResults -> {
                StatusScreen(
                    modifier = statusModifier,
                    message = "No results for \"${state.query}\".",
                )
            }

            is SearchScreenModel.State.LoadingFailed -> {
                StatusScreen(
                    modifier = statusModifier,
                    message = "Couldn't search your library.",
                    onRetry = state.onRetry,
                )
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // When coming back to results the keyboard would only cover them.
        if (query.isEmpty()) focusRequester.requestFocus()
    }
    OutlinedTextField(
        value = fieldValue,
        onValueChange = {
            fieldValue = it
            onQueryChange(it.text)
        },
        label = { Text("Search your library") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (fieldValue.text.isNotEmpty()) {
                IconButton(
                    onClick = {
                        fieldValue = TextFieldValue()
                        onQueryChange("")
                        focusRequester.requestFocus()
                    },
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            imeAction = ImeAction.Search,
        ),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.onBackground,
            unfocusedBorderColor = Color.Transparent,
            unfocusedContainerColor = Color(0xFF1F222A),
            focusedLabelColor = hintColor,
            unfocusedLabelColor = hintColor,
        ),
        modifier = modifier.focusRequester(focusRequester),
    )
}

@Composable
private fun SearchResults(
    results: SearchResponse,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
) {
    // Without the key, new results above the visible ones stay out of sight.
    val gridState = key(results) { rememberLazyGridState() }
    LaunchedEffect(gridState, scrollToTopRequests) {
        scrollToTopRequests.collect { launch { gridState.animateScrollToItem(0) } }
    }

    @Composable
    fun ResultRow(
        metadataId: MetadataId,
        title: String,
        details: List<String>,
        isEpisode: Boolean = false,
    ) {
        ResultRow(
            metadataId = metadataId,
            title = title,
            details = details.joinToString(" · "),
            imageAspectRatio = if (isEpisode) 16f / 9f else 2f / 3f,
            onClick = { onMediaClick(metadataId) },
            onPlayClick = results.mediaLink[metadataId]?.let { link -> { onPlayMediaClick(link.id) } },
        )
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        section("Movies", results.movies, id = { it.id }) { movie ->
            ResultRow(
                metadataId = movie.id,
                title = movie.title,
                details = listOfNotNull(movie.releaseYear, movie.contentRating),
            )
        }
        section("Shows", results.tvShows, id = { it.tvShow.id }) { result ->
            ResultRow(
                metadataId = result.tvShow.id,
                title = result.tvShow.name,
                details = listOfNotNull(
                    result.tvShow.releaseYear,
                    if (result.seasonCount == 1) "1 season" else "${result.seasonCount} seasons",
                ),
            )
        }
        section("Episodes", results.episodes, id = { it.episode.id }) { result ->
            val episode = result.episode
            ResultRow(
                metadataId = episode.id,
                title = episode.name,
                details = listOf(result.tvShow.name, "S${episode.seasonNumber} E${episode.number}"),
                isEpisode = true,
            )
        }
    }
}

private fun <T> LazyGridScope.section(
    title: String,
    results: List<T>,
    id: (T) -> MetadataId,
    row: @Composable (T) -> Unit,
) {
    if (results.isEmpty()) return
    item(key = title, span = { GridItemSpan(maxLineSpan) }) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .semantics { heading() },
        )
    }
    items(results, key = { id(it).value }) { row(it) }
}

@Composable
private fun ResultRow(
    metadataId: MetadataId,
    title: String,
    details: String,
    imageAspectRatio: Float,
    onClick: () -> Unit,
    onPlayClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open details", onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = LocalImageProvider.current.url("poster", metadataId, 300),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .height(if (imageAspectRatio > 1f) 60.dp else 84.dp)
                .aspectRatio(imageAspectRatio)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF35383F)),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = details,
                style = MaterialTheme.typography.bodyMedium,
                color = hintColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onPlayClick != null) {
            IconButton(onClick = onPlayClick) {
                Icon(
                    Icons.Default.PlayCircle,
                    contentDescription = "Play $title",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
    }
}
