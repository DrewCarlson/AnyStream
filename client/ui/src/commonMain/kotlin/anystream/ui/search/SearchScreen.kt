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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.MusicTrack
import anystream.presentation.media.MediaCardModel
import anystream.presentation.releases.NewTitle
import anystream.presentation.search.SearchResult
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonList
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.UpdatingBar
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.bottomInset
import anystream.ui.util.composePlatform
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsVertically
import kotlinx.coroutines.flow.Flow

private const val SEARCH_LABEL = "Search your library"

/** For those who can request what isn't there. */
private const val SEARCH_ALL_LABEL = "Search movies and more"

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
    onNewTitleClick: (NewTitle) -> Unit = {},
) {
    val field = remember { SearchFieldState(model.query) }

    fun changeQuery(value: TextFieldValue) {
        field.value = value
        model.onQueryChanged(value.text)
    }

    fun clearQuery() {
        changeQuery(TextFieldValue())
        field.focusRequester.requestFocus()
    }

    fun <T> remembered(open: (T) -> Unit): (T) -> Unit =
        {
            model.onSearchUsed()
            open(it)
        }

    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    val currentOnOpen by rememberUpdatedState(
        remembered<SearchResult> { result ->
            when (result) {
                is SearchResult.Title -> onMediaClick(result.card.metadataId)
                is SearchResult.Collection -> onCollectionClick(result.collection.id)
                is SearchResult.Artist -> onArtistClick(result.artist.id)
                is SearchResult.Album -> onAlbumClick(result.album.id)
                is SearchResult.Track -> onPlayTrackClick(result.track)
                is SearchResult.AudiobookTitle -> onAudiobookClick(result.book.id)
                is SearchResult.BookTitle -> onBookClick(result.book.id)
                is SearchResult.PersonName -> onPersonClick(result.person.id)
            }
        },
    )
    val currentOnPlay by rememberUpdatedState(remembered(onPlayMediaClick))
    val currentOnNewTitle by rememberUpdatedState(remembered(onNewTitleClick))
    // Always the same ones, so the results aren't composed again for every letter that is typed.
    val actions = remember { ResultActions({ currentOnOpen(it) }, { currentOnPlay(it) }, { menuCard = it }, { currentOnNewTitle(it) }) }

    LaunchedEffect(scrollToTopRequests) {
        // The tab was selected again.
        scrollToTopRequests.collect { if (field.value.text.isEmpty()) field.focusRequester.requestFocus() }
    }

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
    Column(modifier.fillMaxSize()) {
        SearchField(
            state = field,
            onValueChange = ::changeQuery,
            onClear = ::clearQuery,
            onDone = model.onSearchUsed,
            label = if (model.findsNewTitles) SEARCH_ALL_LABEL else SEARCH_LABEL,
            modifier = Modifier
                .padding(start = screenMargin, top = Space.s, end = screenEndMargin, bottom = Space.xs)
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
        )
        // The first search shows where the results will be instead.
        UpdatingBar(isUpdating = model.isSearching && model.state is State.Loaded, label = "Updating results")

        val isStill = prefersReducedMotion()
        AnimatedContent(
            targetState = model.state,
            transitionSpec = {
                val transition = if (isStill) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit())
                }
                transition using null
            },
            contentKey = { it::class },
            modifier = Modifier.fillMaxSize(),
        ) { state ->
            when (state) {
                State.Idle -> SearchStart(model, onRecentClick = { changeQuery(TextFieldValue(it, TextRange(it.length))) })

                State.Loading -> Skeleton { SkeletonList(MIN_ROW_WIDTH, pictureWidth = 56.dp, aspectRatio = POSTER_ASPECT_RATIO) }

                is State.Loaded -> Box(Modifier.fillMaxSize()) {
                    SearchResults(state, actions, scrollToTopRequests, newTitles = model.newTitles)
                    MessageBar(
                        message = model.message,
                        onDismiss = model.onMessageShown,
                        modifier = Modifier.align(Alignment.BottomCenter).bottomInset(),
                    )
                }

                is State.NoResults -> if (model.hasNoResults) {
                    EmptyState(
                        message = "No results for \"${state.query}\".",
                        icon = Icons.Rounded.SearchOff,
                        actionLabel = "Clear search",
                        onAction = ::clearQuery,
                    )
                } else {
                    model.newTitles?.let { NewTitles(it, actions, scrollToTopRequests) }
                }

                is State.LoadingFailed -> ErrorState("Couldn't search your library.", state.onRetry)
            }
        }
    }
}

/** What is typed. The model follows a little later, which would lose what is typed in between. */
@Stable
private class SearchFieldState(
    query: String,
) {
    var value by mutableStateOf(TextFieldValue(query, TextRange(query.length)))
    val focusRequester = FocusRequester()
}

@Composable
private fun SearchField(
    state: SearchFieldState,
    onValueChange: (TextFieldValue) -> Unit,
    onClear: () -> Unit,
    onDone: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(Unit) {
        // The keyboard of a phone would cover the genres, or the results when coming back to them.
        val hasKeys = keyFocus.isShown || composePlatform == ComposePlatform.DESKTOP
        if (hasKeys && state.value.text.isEmpty()) state.focusRequester.requestFocus()
    }
    TextFieldKeys { keys, isReadOnly ->
        OutlinedTextField(
            value = state.value,
            readOnly = isReadOnly,
            onValueChange = onValueChange,
            placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (state.value.text.isNotEmpty()) {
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
                .focusRequester(state.focusRequester)
                .then(keys)
                // The placeholder is gone when something is typed.
                .semantics { contentDescription = label },
        )
    }
}

/** What was found before, and genres to look around without a name. */
@Composable
private fun SearchStart(
    model: SearchScreenModel,
    onRecentClick: (query: String) -> Unit,
) {
    val librariesWithGenres = model.libraries.filter { it.genres.isNotEmpty() }
    if (model.recentSearches.isEmpty() && librariesWithGenres.isEmpty()) {
        EmptyState("Find titles, music, books and people.", Icons.Rounded.Search)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .scrollsVertically()
            .padding(start = screenMargin, end = screenEndMargin, bottom = Space.l)
            .bottomInset(),
    ) {
        if (model.recentSearches.isNotEmpty()) {
            ChipGroup("Recent searches") {
                model.recentSearches.forEach { query ->
                    key(query) {
                        ChoiceChip(
                            label = query,
                            isSelected = false,
                            onClick = { onRecentClick(query) },
                            modifier = Modifier.keepsFocus(),
                            icon = Icons.Rounded.History,
                        )
                    }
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
        val isOnlyLibrary = model.libraries.size == 1
        librariesWithGenres.forEach { (library, genres) ->
            key(library.id.value) {
                ChipGroup(if (isOnlyLibrary) "Genres" else "${library.name} by genre") {
                    genres.forEach { genre ->
                        key(genre.id.value) {
                            ChoiceChip(
                                label = genre.name,
                                isSelected = false,
                                onClick = { model.onGenreClicked(library.id, genre.id) },
                                modifier = Modifier.keepsFocus(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipGroup(
    title: String,
    chips: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = Space.m, bottom = Space.xxs).semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) { chips() }
    }
}
