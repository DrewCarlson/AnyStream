/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.ui.podcast

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.PODCAST_URL_LENGTH_MAX
import anystream.models.api.PodcastEpisode
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.music.MusicState
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.presentation.podcast.SubscribeModel
import anystream.presentation.podcast.details
import anystream.presentation.podcast.subtitle
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PosterCard
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.navigationBarHeight
import anystream.ui.login.OutlineTextField
import anystream.ui.music.Cover
import anystream.ui.music.CoverGrid
import anystream.ui.music.CoverHeader
import anystream.ui.music.EmptyCover
import anystream.ui.music.LoadingCovers
import anystream.ui.music.MusicDetails
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus

/** @param playingId the episode or book in the player. */
@Composable
internal fun PodcastsScreen(
    model: PodcastsScreenModel,
    playingId: MetadataId?,
    onPodcastClick: (MetadataId) -> Unit,
    onEpisodeClick: (MetadataId) -> Unit,
    onPlay: (episodeId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = (model.state as? MusicState.Loaded)?.content
    ReloadAfterPlaying(content?.nextEpisodes.orEmpty().any { it.id == playingId }, model.onPlayed)
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader("Podcasts", onBackClick) {
                if (!content?.podcasts.isNullOrEmpty()) {
                    RoundIconButton(Icons.Rounded.Add, "Add podcast", onClick = model.subscribing.onOpen, isFilled = false)
                }
            }
            when (val state = model.state) {
                MusicState.Loading -> LoadingCovers()
                MusicState.NotFound -> EmptyState("This server has to be updated before you can use podcasts.", Icons.Rounded.Podcasts)
                is MusicState.LoadingFailed -> ErrorState("Couldn't load your podcasts.", state.onRetry)
                is MusicState.Loaded -> PodcastGrid(state.content, model.subscribing.onOpen, onPodcastClick, onEpisodeClick, onPlay)
            }
        }
        MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
    if (model.subscribing.isOpen) SubscribeDialog(model.subscribing)
}

@Composable
private fun PodcastGrid(
    content: PodcastsResponse,
    onSubscribeClick: () -> Unit,
    onPodcastClick: (MetadataId) -> Unit,
    onEpisodeClick: (MetadataId) -> Unit,
    onPlay: (episodeId: MetadataId) -> Unit,
) {
    if (content.podcasts.isEmpty()) {
        EmptyState(
            message = "Add a podcast with the address of its RSS feed.",
            icon = Icons.Rounded.Podcasts,
            actionLabel = "Add podcast",
            onAction = onSubscribeClick,
        )
        return
    }
    CoverGrid {
        itemsIndexed(content.podcasts, key = { _, podcast -> podcast.id.value }) { index, podcast ->
            PosterCard(
                title = podcast.title,
                mediaId = podcast.id,
                onClick = { onPodcastClick(podcast.id) },
                onPlayClick = null,
                onClickLabel = "Open podcast",
                aspectRatio = 1f,
                width = Dp.Unspecified,
                isFirst = index == 0,
                subtitle = podcast.subtitle,
                modifier = Modifier.animateItem(),
            )
        }
        if (content.nextEpisodes.isNotEmpty()) {
            item(key = "next", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = "Next episodes",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = Space.m).semantics { heading() },
                )
            }
            items(content.nextEpisodes, key = { it.id.value }, span = { GridItemSpan(maxLineSpan) }) { episode ->
                EpisodeRow(episode, showsPodcast = true, onClick = { onEpisodeClick(episode.id) }, onPlay = { onPlay(episode.id) })
            }
        }
    }
}

@Composable
private fun SubscribeDialog(model: SubscribeModel) {
    var value by remember { mutableStateOf(TextFieldValue()) }
    val canSubmit = value.text.isNotBlank() && !model.isWorking

    fun submit() {
        if (canSubmit) model.onSubmit(value.text)
    }
    AlertDialog(
        onDismissRequest = model.onClose,
        modifier = Modifier.arrowKeys(),
        title = { Text("Add podcast") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlineTextField(
                    textFieldValue = value,
                    onValueChange = { if (it.text.length <= PODCAST_URL_LENGTH_MAX) value = it },
                    leadingIcon = null,
                    label = "Address of the RSS feed",
                    isError = model.problem != null,
                    readOnly = false,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.takesFocus(),
                )
                model.problem?.let {
                    Text(
                        text = it,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = canSubmit) { Text(if (model.isWorking) "Adding…" else "Add") }
        },
        dismissButton = { TextButton(onClick = model.onClose) { Text("Cancel") } },
    )
}

/** @param playingId the episode or book in the player. */
@Composable
internal fun PodcastScreen(
    model: PodcastScreenModel,
    playingId: MetadataId?,
    onEpisodeClick: (MetadataId) -> Unit,
    onPlay: (episodeId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) = Box(modifier) {
    MusicDetails(model.state, "podcast", onBackClick) { content ->
        ReloadAfterPlaying(content.episodes.any { it.id == playingId }, model.onPlayed)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "podcast") { PodcastHeader(content, model.onUnsubscribe) }
            itemsIndexed(content.episodes, key = { _, episode -> episode.id.value }) { index, episode ->
                EpisodeRow(
                    episode = episode,
                    showsPodcast = false,
                    onClick = { onEpisodeClick(episode.id) },
                    onPlay = { onPlay(episode.id) },
                    isFirst = index == 0,
                    // The player would store its own position again.
                    onPlayedChange = { isPlayed: Boolean -> model.onPlayedChange(episode.id, isPlayed) }.takeIf { episode.id != playingId },
                )
            }
        }
    }
    MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
}

@Composable
private fun PodcastHeader(
    content: PodcastResponse,
    onUnsubscribe: () -> Unit,
) {
    val podcast = content.podcast
    var isLeaving by rememberSaveable { mutableStateOf(false) }
    CoverHeader(podcast.coverId, podcast.title, emptyIcon = Icons.Rounded.Podcasts) { textAlign ->
        podcast.author?.let { Text(it, style = MaterialTheme.typography.titleMedium, textAlign = textAlign) }
        content.description?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = textAlign,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(vertical = Space.xs),
            )
        }
        when {
            content.hasFailed -> "The server couldn't load this podcast lately, so new episodes can be missing."
            content.episodes.isEmpty() -> "Episodes appear here as soon as the server has loaded the podcast."
            else -> null
        }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = textAlign) }
        OverflowMenu(listOf(MenuGroup(MenuAction("Unsubscribe", Icons.Rounded.Delete, isDestructive = true) { isLeaving = true })))
    }
    if (isLeaving) {
        AlertDialog(
            onDismissRequest = { isLeaving = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Unsubscribe from ${podcast.title}?") },
            text = { Text("What you have played is forgotten.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isLeaving = false
                        onUnsubscribe()
                    },
                ) { Text("Unsubscribe", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { isLeaving = false }, modifier = Modifier.takesFocus()) { Text("Cancel") } },
        )
    }
}

/** @param onPlayedChange null when it can't be changed here. */
@Composable
private fun EpisodeRow(
    episode: PodcastEpisode,
    showsPodcast: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    isFirst: Boolean = false,
    onPlayedChange: ((isPlayed: Boolean) -> Unit)? = null,
) {
    Row(
        modifier = Modifier.listWidth().padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .keepsFocus(isFirst)
                .clip(Corners.small)
                .clickable(onClickLabel = "Open episode", role = Role.Button, onClick = onClick)
                .padding(Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showsPodcast) {
                val coverId = episode.podcast.coverId
                if (coverId == null) {
                    EmptyCover(Icons.Rounded.Podcasts, Modifier.size(56.dp))
                } else {
                    Cover(coverId, Modifier.size(56.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (showsPodcast) "${episode.podcast.title} · ${episode.details}" else episode.details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (episode.isNew) {
                Text("New", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        RoundIconButton(Icons.Rounded.PlayArrow, "Play ${episode.title}", onPlay, isFilled = false)
        if (onPlayedChange != null) {
            val played = MenuAction("Mark as played", Icons.Rounded.Check) { onPlayedChange(true) }
            val notPlayed = MenuAction("Mark as not played", Icons.Rounded.Replay) { onPlayedChange(false) }
            val progress = episode.progress
            OverflowMenu(
                groups = listOf(
                    MenuGroup(
                        played.takeIf { progress?.isFinished != true },
                        notPlayed.takeIf { progress != null },
                    ),
                ),
                label = "More for ${episode.title}",
                isFilled = false,
            )
        }
    }
}
