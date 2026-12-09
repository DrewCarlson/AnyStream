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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.api.MusicResults
import anystream.models.api.MusicTrack
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.collection.sizeLabel
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.description
import anystream.presentation.music.albumCountLabel
import anystream.presentation.search.SearchScreenModel
import anystream.ui.collection.CollectionPosters
import anystream.ui.components.MediaImage
import anystream.ui.components.MediaMenu
import anystream.ui.components.MenuButton
import anystream.ui.components.MessageBar
import anystream.ui.components.PersonImage
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.StatusScreen
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.WatchedOverlay
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
internal fun SearchScreen(
    model: SearchScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
    onCollectionClick: (collectionId: CollectionId) -> Unit = {},
    onAlbumClick: (metadataId: MetadataId) -> Unit = {},
    onAudiobookClick: (bookId: MetadataId) -> Unit = {},
    onArtistClick: (metadataId: MetadataId) -> Unit = {},
    onPlayTrackClick: (MusicTrack) -> Unit = {},
    onBookClick: (metadataId: MetadataId) -> Unit = {},
) {
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(menuCard) {
        // The keyboard would cover the menu.
        if (menuCard != null) focusManager.clearFocus()
    }
    MediaMenu(
        card = menuCard,
        onDismiss = { menuCard = null },
        onPlayClick = onPlayMediaClick,
        onMetadataClick = onMediaClick,
        onChange = model.onChange,
    )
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

        when (val state = model.state) {
            SearchScreenModel.State.Idle -> {
                StatusScreen(message = "Find movies, shows, episodes, music, books and people in your library.")
            }

            SearchScreenModel.State.Loading -> {
                StatusScreen(modifier = Modifier.semantics { contentDescription = "Searching" })
            }

            is SearchScreenModel.State.Loaded -> {
                Box {
                    SearchResults(
                        state = state,
                        onMediaClick = onMediaClick,
                        onPlayMediaClick = onPlayMediaClick,
                        onMenuClick = { menuCard = it },
                        onPersonClick = onPersonClick,
                        onCollectionClick = onCollectionClick,
                        onAlbumClick = onAlbumClick,
                        onAudiobookClick = onAudiobookClick,
                        onArtistClick = onArtistClick,
                        onPlayTrackClick = onPlayTrackClick,
                        onBookClick = onBookClick,
                        scrollToTopRequests = scrollToTopRequests,
                    )
                    MessageBar(
                        message = model.message,
                        onDismiss = model.onMessageShown,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }

            is SearchScreenModel.State.NoResults -> {
                StatusScreen(
                    message = "No results for \"${state.query}\".",
                )
            }

            is SearchScreenModel.State.LoadingFailed -> {
                StatusScreen(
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
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(Unit) {
        // When coming back to results the keyboard would only cover them.
        if (query.isEmpty()) focusRequester.requestFocus()
    }
    TextFieldKeys { keys, isReadOnly ->
        OutlinedTextField(
            value = fieldValue,
            readOnly = isReadOnly,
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
            keyboardActions = KeyboardActions(
                onSearch = {
                    // A remote control continues with the results.
                    if (!keyFocus.isShown || !focusManager.moveFocus(FocusDirection.Down)) focusManager.clearFocus()
                },
            ),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.onBackground,
                unfocusedBorderColor = Color.Transparent,
                unfocusedContainerColor = Color(0xFF1F222A),
                focusedLabelColor = SecondaryLabelColor,
                unfocusedLabelColor = SecondaryLabelColor,
            ),
            modifier = modifier.keepsFocus(isFirst = true).focusRequester(focusRequester).then(keys),
        )
    }
}

@Composable
private fun SearchResults(
    state: SearchScreenModel.State.Loaded,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMenuClick: (MediaCardModel) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
    onAlbumClick: (metadataId: MetadataId) -> Unit,
    onAudiobookClick: (bookId: MetadataId) -> Unit,
    onArtistClick: (metadataId: MetadataId) -> Unit,
    onPlayTrackClick: (MusicTrack) -> Unit,
    onBookClick: (metadataId: MetadataId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
) {
    // Without the key, new results above the visible ones stay out of sight.
    val people = state.results.people
    val titles = state.sections.flatMap { section -> section.cards.map(MediaCardModel::metadataId) }
    val collections = state.results.collections
    val music = state.results.music
    val audiobooks = state.results.audiobooks
    val books = state.results.books
    val gridState = key(titles, people, collections, music, audiobooks, books) { rememberLazyGridState() }
    LaunchedEffect(gridState, scrollToTopRequests) {
        scrollToTopRequests.collect { launch { gridState.animateScrollToItem(0) } }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        state.sections.forEach { section ->
            sectionTitle(section.title)
            items(section.cards, key = { it.metadataId.value }) { card ->
                ResultRow(
                    card = card,
                    onClick = { onMediaClick(card.metadataId) },
                    onPlayClick = card.mediaLinkId?.let { { onPlayMediaClick(it) } },
                    onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                )
            }
        }
        if (collections.isNotEmpty()) {
            sectionTitle("Collections")
            items(collections, key = { "collection/${it.id}" }) { collection ->
                CollectionResult(collection, onClick = { onCollectionClick(collection.id) })
            }
        }
        musicResults(music, onAlbumClick, onArtistClick, onPlayTrackClick)
        if (audiobooks.isNotEmpty()) {
            sectionTitle("Audiobooks")
            items(audiobooks, key = { it.id.value }) { book ->
                MusicRow(
                    title = book.title,
                    subtitle = listOfNotNull(book.authorNames.ifEmpty { null }, book.seriesLabel).joinToString(" · "),
                    coverId = book.coverId,
                    clickLabel = "Open audiobook",
                ) { onAudiobookClick(book.id) }
            }
        }
        if (books.isNotEmpty()) {
            sectionTitle("Books")
            items(books, key = { it.id.value }) {
                val subtitle = listOfNotNull(it.author, it.seriesLabel).joinToString(" · ")
                MusicRow(it.title, subtitle, it.coverId, "Open book") { onBookClick(it.id) }
            }
        }
        if (people.isNotEmpty()) {
            sectionTitle("People")
            items(people, key = { it.id.value }) { person ->
                PersonRow(person, onClick = { onPersonClick(person.id) })
            }
        }
    }
}

private fun LazyGridScope.sectionTitle(title: String) {
    item(key = title, span = { GridItemSpan(maxLineSpan) }) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .semantics { heading() },
        )
    }
}

private fun LazyGridScope.musicResults(
    music: MusicResults,
    onAlbumClick: (metadataId: MetadataId) -> Unit,
    onArtistClick: (metadataId: MetadataId) -> Unit,
    onPlayTrackClick: (MusicTrack) -> Unit,
) {
    if (music.artists.isNotEmpty()) {
        sectionTitle("Artists")
        items(music.artists, key = { it.id.value }) {
            MusicRow(it.name, albumCountLabel(it.albumCount), it.coverId, "Open artist") { onArtistClick(it.id) }
        }
    }
    if (music.albums.isNotEmpty()) {
        sectionTitle("Albums")
        items(music.albums, key = { it.id.value }) {
            MusicRow(it.title, listOfNotNull(it.artist, it.year).joinToString(" · "), it.coverId, "Open album") { onAlbumClick(it.id) }
        }
    }
    if (music.tracks.isNotEmpty()) {
        sectionTitle("Tracks")
        items(music.tracks, key = { it.id.value }) {
            MusicRow(it.title, "${it.artist} · ${it.album}", it.coverId, "Play", isPlayable = true) { onPlayTrackClick(it) }
        }
    }
}

@Composable
private fun MusicRow(
    title: String,
    subtitle: String,
    coverId: MetadataId?,
    clickLabel: String,
    isPlayable: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .playsWithKey(onClick.takeIf { isPlayable })
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val imageProvider = LocalImageProvider.current
        MediaImage(
            urls = remember(coverId) { listOfNotNull(coverId?.let { imageProvider.url("poster", it, 300) }) },
            title = "",
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CollectionResult(
    collection: MediaCollection,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open collection", role = Role.Button, onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CollectionPosters(collection.posterIds, Modifier.width(107.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(collection.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(collection.sizeLabel, style = MaterialTheme.typography.bodyMedium, color = SecondaryLabelColor, maxLines = 1)
        }
    }
}

@Composable
private fun PersonRow(
    person: Person,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Show titles", role = Role.Button, onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonImage(person, size = 56.dp)
        Text(
            text = person.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ResultRow(
    card: MediaCardModel,
    onClick: () -> Unit,
    onPlayClick: (() -> Unit)?,
    onMenuClick: (() -> Unit)?,
) {
    val isEpisode = card.showId != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusInside()
            .playsWithKey(onPlayClick)
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClickLabel = "Open details",
                role = Role.Button,
                onLongClickLabel = "More options",
                onLongClick = onMenuClick,
                onClick = onClick,
            ).semantics { card.state?.description?.let { stateDescription = it } }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .height(if (isEpisode) 60.dp else 84.dp)
                .aspectRatio(if (isEpisode) 16f / 9f else 2f / 3f)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            val imageProvider = LocalImageProvider.current
            MediaImage(
                urls = remember(card.metadataId, card.showId) {
                    listOfNotNull(
                        imageProvider.url("poster", card.metadataId, 300),
                        card.showId?.let { imageProvider.url("backdrop", it, 300) },
                    )
                },
                title = "",
                modifier = Modifier.fillMaxSize(),
            )
            WatchedOverlay(card.state)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = card.subtitle.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onPlayClick != null) {
            IconButton(onClick = onPlayClick) {
                Icon(
                    Icons.Default.PlayCircle,
                    contentDescription = "Play ${card.title}",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        if (onMenuClick != null) MenuButton(card.title, onMenuClick)
    }
}
