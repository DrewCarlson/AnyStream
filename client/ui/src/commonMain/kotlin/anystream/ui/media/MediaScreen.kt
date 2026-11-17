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

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.*
import anystream.models.api.*
import anystream.presentation.media.MediaScreenModel
import anystream.ui.components.BackButton
import anystream.ui.components.PosterCard
import anystream.ui.components.StatusScreen
import anystream.ui.util.LocalImageProvider
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter

/** From this width on, the actions and the summary move next to the poster. */
private val WideLayoutWidth = 720.dp

/** Keeps lines readable and the play button close to its episode on large windows. */
internal fun Modifier.contentWidth(): Modifier = widthIn(max = 1200.dp).fillMaxWidth()

internal val SecondaryTextColor = Color(0xB3FFFFFF)

@Composable
fun MediaScreen(
    model: MediaScreenModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (model) {
        is MediaScreenModel.Loaded -> {
            val mediaItem = remember(model.response) { model.response.asMediaItem() }
            // A new title must not inherit the scroll position of the previous one, an update keeps it.
            key(mediaItem.mediaId) {
                MediaDetails(
                    model = model,
                    mediaItem = mediaItem,
                    onPlayClick = onPlayClick,
                    onMetadataClick = onMetadataClick,
                    onBackClick = onBackClick,
                    modifier = modifier,
                )
            }
        }

        MediaScreenModel.Loading -> {
            MediaStatusScreen(onBackClick = onBackClick, modifier = modifier)
        }

        is MediaScreenModel.LoadingFailed -> {
            MediaStatusScreen(
                onBackClick = onBackClick,
                modifier = modifier,
                message = "Couldn't load this title.",
                onRetry = model.onRetry,
            )
        }
    }
}

@Composable
private fun MediaStatusScreen(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    Box(modifier = modifier) {
        StatusScreen(message = message, onRetry = onRetry)
        BackButton(
            onClick = onBackClick,
            modifier = Modifier.padding(WindowInsets.statusBars.asPaddingValues()),
        )
    }
}

@Composable
private fun MediaDetails(
    model: MediaScreenModel.Loaded,
    mediaItem: MediaItem,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val response = model.response
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(WindowInsets.statusBars)
            .navigationBarsPadding(),
    ) {
        val isWide = maxWidth >= WideLayoutWidth
        val contentModifier = Modifier.contentWidth()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "header") {
                MediaHeader(
                    mediaItem = mediaItem,
                    play = model.play,
                    isWide = isWide,
                    onPlayClick = onPlayClick,
                    onMetadataClick = onMetadataClick,
                )
            }

            if (!isWide) {
                item(key = "summary") { MediaSummary(mediaItem, contentModifier.padding(horizontal = 16.dp)) }
            }

            if (response is TvShowResponse) {
                item(key = "seasons") {
                    if (model.seasons.isEmpty()) {
                        SectionTitle("No seasons available", contentModifier)
                    } else {
                        SeasonRow(model.seasons, onMetadataClick, contentModifier)
                    }
                }
            }

            if (response is SeasonResponse) {
                item(key = "episodes") {
                    SectionTitle(
                        text = when (val count = model.episodes.size) {
                            0 -> "No episodes available"
                            1 -> "1 Episode"
                            else -> "$count Episodes"
                        },
                        modifier = contentModifier,
                    )
                }
                items(model.episodes, key = { it.episode.id.value }) { item ->
                    EpisodeRow(
                        item = item,
                        isWide = isWide,
                        onClick = { onMetadataClick(item.episode.id) },
                        onPlayClick = onPlayClick,
                        modifier = contentModifier,
                    )
                }
            }

            if (model.previousEpisode != null || model.nextEpisode != null) {
                item(key = "neighbors") {
                    EpisodeNeighbors(
                        previous = model.previousEpisode,
                        next = model.nextEpisode,
                        onEpisodeClick = { onMetadataClick(it.id) },
                        modifier = contentModifier,
                    )
                }
            }

            if (response !is SeasonResponse && response.cast.isNotEmpty()) {
                item(key = "cast") {
                    Box(contentModifier) { CastAndCrewView(response.cast) }
                }
            }
        }

        BackButton(
            onClick = onBackClick,
            modifier = Modifier
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(4.dp)
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f), CircleShape),
        )
    }
}

private fun MediaLookupResponse.asMediaItem(): MediaItem =
    when (this) {
        is MovieResponse -> toMediaItem()
        is TvShowResponse -> toMediaItem()
        is SeasonResponse -> toMediaItem()
        is EpisodeResponse -> toMediaItem()
    }

@Composable
private fun SeasonRow(
    seasons: List<TvSeason>,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        BaseRow(
            title = if (seasons.size == 1) "1 Season" else "${seasons.size} Seasons",
            items = seasons,
        ) { season ->
            PosterCard(
                title = season.name,
                mediaId = season.id,
                onClick = { onMetadataClick(season.id) },
                onPlayClick = null,
            )
        }
    }
}

@Composable
private fun SectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        modifier = modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun CastAndCrewView(credits: List<CastCredit>) {
    val size = 140.dp
    if (credits.isNotEmpty()) {
        val imageUrlBuilder = LocalImageProvider.current

        BaseRow(
            title = "Cast & Crew",
            items = credits,
        ) { credit ->
            Column(
                modifier = Modifier.width(size),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val painter = rememberAsyncImagePainter(
                    model = imageUrlBuilder.url("people", credit.person.id),
                    contentScale = ContentScale.Crop,
                )
                val state by painter.state.collectAsState()
                when (state) {
                    is AsyncImagePainter.State.Success -> {
                        Image(
                            painter = painter,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(size)
                                .clip(CircleShape),
                        )
                    }

                    AsyncImagePainter.State.Empty,
                    is AsyncImagePainter.State.Error,
                    is AsyncImagePainter.State.Loading,
                    -> {
                        Box(
                            modifier = Modifier
                                .size(size)
                                .clip(CircleShape)
                                .background(Color.DarkGray),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = buildString {
                                    val nameParts = credit.person.name.split(" ")
                                    append(nameParts.first().first().uppercase())
                                    if (nameParts.size > 1) {
                                        append(nameParts.last().first().uppercase())
                                    }
                                },
                                style = MaterialTheme.typography.headlineLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }

                Spacer(Modifier.size(8.dp))
                Text(
                    text = credit.person.name,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = credit.character,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun <T> BaseRow(
    title: String,
    items: List<T>,
    buildItem: @Composable (T) -> Unit,
) {
    Column {
        SectionTitle(title)
        Spacer(modifier = Modifier.height(6.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.width(4.dp)) }
            items(items) {
                buildItem(it)
            }
            item { Spacer(Modifier.width(4.dp)) }
        }
    }
}

@Composable
internal fun ExpandableText(overview: String) {
    var isExpanded by remember { mutableStateOf(false) }

    Text(
        text = overview,
        modifier = Modifier
            .padding(vertical = 12.dp)
            .clickable { isExpanded = !isExpanded }
            .animateContentSize(tween(150)),
        style = MaterialTheme.typography.bodyLarge,
        maxLines = if (isExpanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
    )
}
