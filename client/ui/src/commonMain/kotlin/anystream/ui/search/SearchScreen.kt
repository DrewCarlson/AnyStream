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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.MusicTrack
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.collection.sizeLabel
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.description
import anystream.presentation.music.albumCountLabel
import anystream.presentation.search.SearchResultType
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MediaImage
import anystream.ui.components.MediaMenu
import anystream.ui.components.MenuButton
import anystream.ui.components.MessageBar
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.PersonImage
import anystream.ui.components.PosterCover
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonList
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.UpdatingBar
import anystream.ui.components.WatchedOverlay
import anystream.ui.components.gridPadding
import anystream.ui.components.icon
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val SEARCH_LABEL = "Search your library"

/** Leaves room for a picture, two lines and two buttons. */
private val MIN_ROW_WIDTH = 340.dp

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
    onLibraryClick: (libraryId: LibraryId) -> Unit = {},
) {
    // The model follows a little later, which would lose what is typed in between.
    var fieldValue by remember { mutableStateOf(TextFieldValue(model.query, TextRange(model.query.length))) }
    val field = remember { FocusRequester() }

    fun changeQuery(value: TextFieldValue) {
        fieldValue = value
        model.onQueryChanged(value.text)
    }

    fun clearQuery() {
        changeQuery(TextFieldValue())
        field.requestFocus()
    }

    fun <T> remembered(open: (T) -> Unit): (T) -> Unit =
        {
            model.onSearchUsed()
            open(it)
        }

    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(menuCard) {
        // The keyboard would cover the menu.
        if (menuCard != null) focusManager.clearFocus()
    }
    MediaMenu(
        card = menuCard,
        onDismiss = { menuCard = null },
        onPlayClick = remembered(onPlayMediaClick),
        onMetadataClick = remembered(onMediaClick),
        onChange = model.onChange,
    )
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SearchField(
            value = fieldValue,
            onValueChange = ::changeQuery,
            onClear = ::clearQuery,
            onDone = model.onSearchUsed,
            focusRequester = field,
            modifier = Modifier
                .padding(start = screenMargin, top = Space.s, end = screenEndMargin, bottom = Space.xs)
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
        )
        // The first search shows where the results will be instead.
        UpdatingBar(isUpdating = model.isSearching && model.state is State.Loaded, label = "Updating results")

        when (val state = model.state) {
            State.Idle -> SearchStart(
                model = model,
                onRecentClick = { changeQuery(TextFieldValue(it, TextRange(it.length))) },
                onLibraryClick = onLibraryClick,
            )

            State.Loading -> Skeleton { SkeletonList(MIN_ROW_WIDTH, pictureWidth = 56.dp, aspectRatio = POSTER_ASPECT_RATIO) }

            is State.Loaded -> Box {
                SearchResults(
                    state = state,
                    onMediaClick = remembered(onMediaClick),
                    onPlayMediaClick = remembered(onPlayMediaClick),
                    onMenuClick = { menuCard = it },
                    onPersonClick = remembered(onPersonClick),
                    onCollectionClick = remembered(onCollectionClick),
                    onAlbumClick = remembered(onAlbumClick),
                    onAudiobookClick = remembered(onAudiobookClick),
                    onArtistClick = remembered(onArtistClick),
                    onPlayTrackClick = remembered(onPlayTrackClick),
                    onBookClick = remembered(onBookClick),
                    scrollToTopRequests = scrollToTopRequests,
                )
                MessageBar(
                    message = model.message,
                    onDismiss = model.onMessageShown,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            is State.NoResults -> EmptyState(
                message = "Nothing found for \"${state.query}\".",
                icon = Icons.Rounded.SearchOff,
                actionLabel = "Clear search",
                onAction = ::clearQuery,
            )

            is State.LoadingFailed -> ErrorState("Couldn't search your library.", state.onRetry)
        }
    }
}

@Composable
private fun SearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onClear: () -> Unit,
    onDone: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(Unit) {
        // When coming back to results the keyboard would only cover them.
        if (value.text.isEmpty()) focusRequester.requestFocus()
    }
    TextFieldKeys { keys, isReadOnly ->
        OutlinedTextField(
            value = value,
            readOnly = isReadOnly,
            onValueChange = onValueChange,
            placeholder = { Text(SEARCH_LABEL, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (value.text.isNotEmpty()) {
                    IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, contentDescription = "Clear search") }
                }
            },
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search,
            ),
            keyboardActions = KeyboardActions(
                onSearch = {
                    onDone()
                    // A remote control continues with the results.
                    if (!keyFocus.isShown || !focusManager.moveFocus(FocusDirection.Down)) focusManager.clearFocus()
                },
            ),
            singleLine = true,
            shape = Corners.medium,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.onBackground,
                unfocusedBorderColor = Color.Transparent,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = modifier
                .keepsFocus(isFirst = true)
                .focusRequester(focusRequester)
                .then(keys)
                // The placeholder is gone when something is typed.
                .semantics { contentDescription = SEARCH_LABEL },
        )
    }
}

/** What was found before, and ways to look around without a name. */
@Composable
private fun SearchStart(
    model: SearchScreenModel,
    onRecentClick: (query: String) -> Unit,
    onLibraryClick: (libraryId: LibraryId) -> Unit,
) {
    if (model.recentSearches.isEmpty() && model.libraries.isEmpty()) {
        EmptyState("Find movies, shows, episodes, music, books and people in your library.", Icons.Rounded.Search)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        contentPadding = gridPadding(),
    ) {
        if (model.recentSearches.isNotEmpty()) {
            sectionTitle("Recent searches", inset = 0.dp)
            chips(key = "recent") {
                model.recentSearches.forEach { query ->
                    ChoiceChip(query, isSelected = false, onClick = { onRecentClick(query) }, icon = Icons.Rounded.History)
                }
                ChoiceChip(
                    label = "Clear",
                    isSelected = false,
                    onClick = model.onClearRecentSearches,
                    icon = Icons.Rounded.Close,
                    description = "Clear recent searches",
                )
            }
        }
        if (model.libraries.isNotEmpty()) {
            sectionTitle("Browse", inset = 0.dp)
            items(model.libraries, key = { "library/${it.library.id.value}" }) { (library) ->
                LibraryTile(library, onClick = { onLibraryClick(library.id) })
            }
        }
        model.libraries.filter { it.genres.isNotEmpty() }.forEach { (library, genres) ->
            sectionTitle("${library.name} by genre", inset = 0.dp, key = "title/${library.id.value}")
            chips(key = "genres/${library.id.value}") {
                genres.forEach { genre ->
                    ChoiceChip(genre.name, isSelected = false, onClick = { model.onGenreClicked(library.id, genre.id) })
                }
            }
        }
    }
}

private fun LazyGridScope.chips(
    key: String,
    content: @Composable () -> Unit,
) = item(key = key, span = { GridItemSpan(maxLineSpan) }) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) { content() }
}

@Composable
private fun LibraryTile(
    library: Library,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusHighlight()
            .clip(Corners.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(
                interactionSource = null,
                indication = ripple(focusRingShape = Corners.medium),
                onClickLabel = "Open library",
                role = Role.Button,
                onClick = onClick,
            ).heightIn(min = 64.dp)
            .padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(library.mediaKind.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(library.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchResults(
    state: State.Loaded,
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
    val results = state.results
    val music = results.music
    val titles = state.cards.mapValues { (_, cards) -> cards.map(MediaCardModel::metadataId) }
    // Without the key, new results above the visible ones stay out of sight.
    val gridState = key(state.types, titles, results.people, results.collections, music, results.audiobooks, results.books) {
        rememberLazyGridState()
    }
    LaunchedEffect(gridState, scrollToTopRequests) {
        scrollToTopRequests.collect { launch { gridState.animateScrollToItem(0) } }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(MIN_ROW_WIDTH),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        // The rows have room around them for the color of the pressed one.
        contentPadding = PaddingValues(
            start = screenMargin - Space.xs,
            top = Space.xxs,
            end = screenEndMargin - Space.xs,
            bottom = Space.xs,
        ),
    ) {
        state.types.forEach { type ->
            sectionTitle(type.title, inset = Space.xs)
            when (type) {
                SearchResultType.MOVIES, SearchResultType.SHOWS, SearchResultType.EPISODES -> {
                    items(state.cards.getValue(type), key = { it.metadataId.value }) { card ->
                        MediaRow(
                            card = card,
                            onClick = { onMediaClick(card.metadataId) },
                            onPlayClick = card.mediaLinkId?.let { { onPlayMediaClick(it) } },
                            onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                        )
                    }
                }

                SearchResultType.COLLECTIONS -> {
                    items(results.collections, key = { "collection/${it.id}" }) { collection ->
                        ResultRow(
                            title = collection.name,
                            subtitle = collection.sizeLabel,
                            clickLabel = "Open collection",
                            onClick = { onCollectionClick(collection.id) },
                        ) {
                            PosterCover(collection.posterIds, Modifier.width(107.dp))
                        }
                    }
                }

                SearchResultType.ARTISTS -> {
                    items(music.artists, key = { it.id.value }) { artist ->
                        ResultRow(artist.name, albumCountLabel(artist.albumCount), "Open artist", onClick = { onArtistClick(artist.id) }) {
                            ResultCover(artist.coverId)
                        }
                    }
                }

                SearchResultType.ALBUMS -> {
                    items(music.albums, key = { it.id.value }) { album ->
                        val subtitle = listOfNotNull(album.artist, album.year).joinToString(" · ")
                        ResultRow(album.title, subtitle, "Open album", onClick = { onAlbumClick(album.id) }) { ResultCover(album.coverId) }
                    }
                }

                SearchResultType.TRACKS -> {
                    items(music.tracks, key = { it.id.value }) { track ->
                        val play = { onPlayTrackClick(track) }
                        ResultRow(track.title, "${track.artist} · ${track.album}", "Play", play, Modifier.playsWithKey(play)) {
                            ResultCover(track.coverId)
                        }
                    }
                }

                SearchResultType.AUDIOBOOKS -> {
                    items(results.audiobooks, key = { it.id.value }) { book ->
                        val subtitle = listOfNotNull(book.authorNames.ifEmpty { null }, book.seriesLabel).joinToString(" · ")
                        ResultRow(book.title, subtitle, "Open audiobook", onClick = { onAudiobookClick(book.id) }) {
                            ResultCover(book.coverId)
                        }
                    }
                }

                SearchResultType.BOOKS -> {
                    items(results.books, key = { it.id.value }) { book ->
                        val subtitle = listOfNotNull(book.author, book.seriesLabel).joinToString(" · ")
                        ResultRow(book.title, subtitle, "Open book", onClick = { onBookClick(book.id) }) { ResultCover(book.coverId) }
                    }
                }

                SearchResultType.PEOPLE -> {
                    items(results.people, key = { it.id.value }) { person ->
                        ResultRow(person.name, null, "Show titles", onClick = { onPersonClick(person.id) }) {
                            PersonImage(person, size = 56.dp)
                        }
                    }
                }
            }
        }
    }
}

/** @param inset aligns it with the content of rows that have room around them. */
private fun LazyGridScope.sectionTitle(
    title: String,
    inset: Dp,
    key: String = title,
) = item(key = key, span = { GridItemSpan(maxLineSpan) }) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier
            .padding(start = inset, top = Space.m, end = inset, bottom = Space.xxs)
            .semantics { heading() },
    )
}

@Composable
private fun ResultRow(
    title: String,
    subtitle: String?,
    clickLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    picture: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .then(modifier)
            .clip(Corners.small)
            .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        picture()
        ResultText(title, subtitle, Modifier.weight(1f))
    }
}

@Composable
private fun ResultText(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ResultCover(coverId: MetadataId?) {
    val images = LocalImageProvider.current
    MediaImage(
        urls = remember(coverId) { listOfNotNull(coverId?.let { images.url("poster", it, 300) }) },
        title = "",
        modifier = Modifier.size(56.dp).clip(Corners.small),
    )
}

@Composable
private fun MediaRow(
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
            .clip(Corners.small)
            .combinedClickable(
                onClickLabel = "Open details",
                role = Role.Button,
                onLongClickLabel = "More options",
                onLongClick = onMenuClick,
                onClick = onClick,
            ).semantics { card.state?.description?.let { stateDescription = it } }
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .height(if (isEpisode) 60.dp else 84.dp)
                .aspectRatio(if (isEpisode) 16f / 9f else POSTER_ASPECT_RATIO)
                .clip(Corners.small),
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
        ResultText(card.title, card.subtitle, Modifier.weight(1f))
        if (onPlayClick != null) {
            IconButton(onClick = onPlayClick) {
                Icon(
                    Icons.Rounded.PlayCircle,
                    contentDescription = "Play ${card.title}",
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        if (onMenuClick != null) MenuButton(card.title, onMenuClick)
    }
}
