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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.media.MediaDetailsModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.model.MenuOptionModel
import anystream.ui.collection.CollectionPicker
import anystream.ui.components.BackButton
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.playlist.PlaylistPicker
import anystream.ui.prepared.PreparedVersions
import anystream.ui.problem.ProblemDialog
import anystream.ui.subtitles.SubtitleFinderSheet
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.hasWideDetails
import anystream.ui.util.keepsFocus
import anystream.ui.util.rememberLinkSharing
import anystream.ui.util.screenEndMargin
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import kotlinx.coroutines.launch

/** Keeps lines readable and the play button close to its episode on large windows. */
internal fun Modifier.contentWidth(): Modifier = widthIn(max = 1200.dp).fillMaxWidth()

internal val SecondaryTextColor = Color(0xB3FFFFFF)

internal val CardColor = Color(0xFF35383F)

@Composable
fun MediaScreen(
    model: MediaScreenModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCollectionClick: (collectionId: CollectionId) -> Unit = {},
    onShowDevices: ((mediaLinkId: MediaLinkId) -> Unit)? = null,
) {
    when (model) {
        is MediaScreenModel.Loaded -> {
            // A new title must not inherit the scroll position of the previous one, an update keeps it.
            key(model.details.mediaId) {
                MediaDetails(
                    model = model,
                    onPlayClick = onPlayClick,
                    onMetadataClick = onMetadataClick,
                    onPersonClick = onPersonClick,
                    onCollectionClick = onCollectionClick,
                    onBackClick = onBackClick,
                    onShowDevices = onShowDevices,
                    modifier = modifier,
                )
            }
        }

        MediaScreenModel.Loading -> {
            MediaStatusScreen(onBackClick = onBackClick, modifier = modifier)
        }

        MediaScreenModel.NotFound -> {
            MediaStatusScreen(
                onBackClick = onBackClick,
                modifier = modifier,
                message = "This title was removed or isn't shared with you.",
            )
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
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
    onBackClick: () -> Unit,
    onShowDevices: ((mediaLinkId: MediaLinkId) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val details = model.details
    val snackbarState = remember { SnackbarHostState() }
    LaunchedEffect(model.feedback) {
        val feedback = model.feedback ?: return@LaunchedEffect
        snackbarState.showSnackbar(listOfNotNull(feedback.title, feedback.detail).joinToString("\n"))
        model.onFeedbackShown()
    }
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val onTrailerClick = { url: String ->
        try {
            uriHandler.openUri(url)
        } catch (_: Exception) {
            scope.launch { snackbarState.showSnackbar("Couldn't open the trailer") }
        }
        Unit
    }
    val sharing = rememberLinkSharing()
    val share = model.shareUrl?.let { url ->
        sharing?.run {
            ShareAction(label) {
                val message = try {
                    share(details.title, url)
                    confirmation
                } catch (_: Exception) {
                    "Couldn't share the link"
                }
                if (message != null) scope.launch { snackbarState.showSnackbar(message) }
            }
        }
    }

    model.playlistPicker?.let { PlaylistPicker(it) }
    model.collectionPicker?.let { CollectionPicker(it) }
    model.subtitleFinder?.let { SubtitleFinderSheet(it, model.onSubtitleFinderClosed) }
    model.preparedVersions?.let { PreparedVersions(it) }
    model.problemForm?.let { ProblemDialog(it) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(WindowInsets.statusBars),
    ) {
        // The actions and the summary are next to the poster, and less important facts next to the other sections.
        val isWide = hasWideDetails
        val hasSideColumn = windowSize == WindowSize.LARGE && (details.information.isNotEmpty() || details.files.isNotEmpty())
        val contentModifier = Modifier.contentWidth()
        val list = remember { FocusRequester() }
        LazyColumn(
            modifier = Modifier.fillMaxSize().focusRequester(list),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
        ) {
            item(key = "header") {
                MediaHeader(
                    model = model,
                    isWide = isWide,
                    onPlayClick = onPlayClick,
                    onTrailerClick = onTrailerClick,
                    share = share,
                    onShowDevices = model.play?.let { play -> onShowDevices?.let { { it(play.mediaLinkId) } } },
                    onMetadataClick = onMetadataClick,
                )
            }

            if (!isWide && details.hasSummary) {
                item(key = "summary") { MediaSummary(details, contentModifier.padding(start = 16.dp, end = screenEndMargin)) }
            }

            if (model.response is SeasonResponse) {
                episodes(model, isWide, onPlayClick, onMetadataClick, contentModifier)
            }

            val sections = sections(model, onPlayClick, onMetadataClick, onPersonClick, onCollectionClick)
            val sideSections = sideSections(details, onPlayClick)
            if (hasSideColumn) {
                item(key = "columns") {
                    Row(contentModifier) {
                        SectionColumn(sections, Modifier.weight(1f))
                        SectionColumn(sideSections, Modifier.width(360.dp))
                    }
                }
            } else {
                items(sections + sideSections, key = { it.key }) { Box(contentModifier) { it.content() } }
            }
        }

        val buttonModifier = Modifier
            .padding(WindowInsets.statusBars.asPaddingValues())
            .padding(if (LocalKeyFocus.current.isTelevision) TV_MARGIN else 4.dp)
            .focusProperties { down = list }
        val background = Modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f), CircleShape)
        BackButton(onClick = onBackClick, modifier = buttonModifier.then(background))
        OptionsMenu(
            model.menuOptions + MenuOptionModel("Report a problem", model.onReportProblem),
            Modifier
                .align(Alignment.TopEnd)
                .then(buttonModifier)
                .padding(end = screenEndMargin - 16.dp)
                .then(background),
        )
        SnackbarHost(snackbarState, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
}

private val MediaDetailsModel.hasSummary: Boolean
    get() = tagline != null || overview.isNotBlank() || credits.isNotEmpty()

private class Section(
    val key: String,
    val content: @Composable () -> Unit,
)

@Composable
private fun SectionColumn(
    sections: List<Section>,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        sections.forEach { section -> key(section.key) { section.content() } }
    }
}

private fun sections(
    model: MediaScreenModel.Loaded,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
): List<Section> {
    val details = model.details
    return buildList {
        if (model.response is TvShowResponse) {
            add(
                Section("seasons") {
                    if (model.seasons.isEmpty()) {
                        SectionTitle("No seasons available")
                    } else {
                        SeasonRow(model.seasons, model.userStates, onMetadataClick)
                    }
                },
            )
        }
        if (model.previousEpisode != null || model.nextEpisode != null) {
            add(
                Section("neighbors") {
                    EpisodeNeighbors(
                        previous = model.previousEpisode,
                        next = model.nextEpisode,
                        onEpisodeClick = { onMetadataClick(it.id) },
                    )
                },
            )
        }
        if (details.bonusFiles.isNotEmpty()) {
            add(Section("extras") { ExtrasRow(details.bonusFiles, onPlayClick) })
        }
        if (details.people.isNotEmpty()) {
            add(Section("people") { PeopleRow(details.people, onPersonClick) })
        }
        details.collection?.let { add(Section("collection") { TitleRow(it, model.userStates, onMetadataClick) }) }
        if (model.collections.isNotEmpty()) add(Section("collections") { CollectionRow(model.collections, onCollectionClick) })
        details.related?.let { add(Section("related") { TitleRow(it, model.userStates, onMetadataClick) }) }
    }
}

private fun sideSections(
    details: MediaDetailsModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
): List<Section> =
    buildList {
        if (details.information.isNotEmpty()) add(Section("information") { InformationSection(details.information) })
        if (details.files.isNotEmpty()) add(Section("files") { FilesSection(details.files, onPlayClick) })
    }

private fun LazyListScope.episodes(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    item(key = "episodes") {
        SectionTitle(
            text = when (val count = model.episodes.size) {
                0 -> "No episodes available"
                1 -> "1 Episode"
                else -> "$count Episodes"
            },
            modifier = modifier,
        )
    }
    items(model.episodes, key = { it.episode.id.value }) { item ->
        EpisodeRow(
            item = item,
            isWide = isWide,
            onClick = { onMetadataClick(item.episode.id) },
            onPlayClick = onPlayClick,
            onWatchedChange = model.onSetWatched?.let { onSetWatched -> { onSetWatched(item.episode.id, it) } },
            modifier = modifier,
        )
    }
}

@Composable
private fun OptionsMenu(
    options: List<MenuOptionModel>,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "More options")
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }, containerColor = CardColor) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        isOpen = false
                        option.onClick()
                    },
                    modifier = Modifier.takesFocus(index == 0),
                )
            }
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
            .widthIn(max = 800.dp)
            .keepsFocus()
            .clickable(onClickLabel = if (isExpanded) "Show less" else "Show more") { isExpanded = !isExpanded }
            .animateContentSize(tween(150)),
        style = MaterialTheme.typography.bodyLarge,
        maxLines = if (isExpanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
    )
}
