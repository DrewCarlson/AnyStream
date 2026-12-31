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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.media.EpisodeModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.model.MenuOptionIcon
import anystream.presentation.model.MenuOptionModel
import anystream.presentation.policies.SeasonGroupsModel
import anystream.ui.collection.CollectionPicker
import anystream.ui.components.BackButton
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.SectionHeader
import anystream.ui.manage.ManagementSheets
import anystream.ui.playlist.PlaylistPicker
import anystream.ui.policies.EpisodeGroupLine
import anystream.ui.policies.SeasonGroupCard
import anystream.ui.policies.TitlePolicies
import anystream.ui.policies.TitlePolicyFrame
import anystream.ui.policies.episodeLines
import anystream.ui.prepared.PreparedVersions
import anystream.ui.problem.ProblemDialog
import anystream.ui.requests.RequestDialogs
import anystream.ui.subtitles.SubtitleFinderSheet
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.hasWideDetails
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.rememberLinkSharing
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize
import kotlinx.coroutines.launch
import kotlin.time.Duration

/** Keeps lines readable and the play button close to its episode on large windows. */
internal fun Modifier.contentWidth(): Modifier = widthIn(max = 1200.dp).fillMaxWidth()

internal val SecondaryTextColor = colors.onSurfaceVariant

internal val CardColor = colors.surfaceContainerHighest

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
    onSceneClick: (mediaLinkId: MediaLinkId, start: Duration) -> Unit = { _, _ -> },
    onRequestsClick: () -> Unit = {},
    onPlayWhenReady: () -> Unit = {},
    policies: TitlePolicies = TitlePolicies(),
) {
    // What was open before is there at once.
    val hadSkeleton = remember { model !is MediaScreenModel.Loaded }
    when (model) {
        is MediaScreenModel.Loaded -> {
            // A new title must not inherit the scroll position of the previous one, an update keeps it.
            key(model.details.mediaId) {
                MediaDetails(
                    loaded = model,
                    onPlayClick = onPlayClick,
                    onMetadataClick = onMetadataClick,
                    onPersonClick = onPersonClick,
                    onCollectionClick = onCollectionClick,
                    onBackClick = onBackClick,
                    onShowDevices = onShowDevices,
                    onSceneClick = onSceneClick,
                    onRequestsClick = onRequestsClick,
                    onPlayWhenReady = onPlayWhenReady,
                    policies = policies,
                    modifier = modifier.fadesIn(hadSkeleton),
                )
            }
        }

        MediaScreenModel.Loading -> {
            MediaStatus(onBackClick, modifier) { MediaSkeleton() }
        }

        MediaScreenModel.NotFound -> {
            MediaStatus(onBackClick, modifier) {
                EmptyState(
                    message = "This title was removed or isn't shared with you.",
                    icon = Icons.Rounded.SearchOff,
                    actionLabel = "Go back",
                    onAction = onBackClick,
                )
            }
        }

        is MediaScreenModel.LoadingFailed -> {
            MediaStatus(onBackClick, modifier) { ErrorState("Couldn't load this title.", model.onRetry) }
        }
    }
}

@Composable
internal fun MediaStatus(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier) {
        content()
        BackButton(
            onClick = onBackClick,
            modifier = Modifier.padding(WindowInsets.statusBars.asPaddingValues()).padding(Space.xxs),
        )
    }
}

@Composable
private fun MediaDetails(
    loaded: MediaScreenModel.Loaded,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
    onBackClick: () -> Unit,
    onShowDevices: ((mediaLinkId: MediaLinkId) -> Unit)?,
    onSceneClick: (mediaLinkId: MediaLinkId, start: Duration) -> Unit,
    onRequestsClick: () -> Unit,
    onPlayWhenReady: () -> Unit,
    policies: TitlePolicies,
    modifier: Modifier = Modifier,
) {
    var isPolicyOpen by rememberSaveable { mutableStateOf(false) }
    val policyOption = MenuOptionModel("Download policy", MenuOptionIcon.VERSIONS) { isPolicyOpen = true }
    val model = if (policies.title == null) loaded else loaded.copy(menuOptions = loaded.menuOptions + policyOption)
    policies.title?.takeIf { isPolicyOpen }?.let { TitlePolicyFrame(it, onClose = { isPolicyOpen = false }) }
    val details = model.details
    val snackbarState = remember { SnackbarHostState() }
    LaunchedEffect(model.feedback) {
        val feedback = model.feedback ?: return@LaunchedEffect
        snackbarState.showSnackbar(listOfNotNull(feedback.title, feedback.detail).joinToString("\n"))
        model.onFeedbackShown()
    }
    policies.season?.feedback?.let { feedback ->
        LaunchedEffect(feedback.message) {
            feedback.message?.let {
                snackbarState.showSnackbar(it)
                feedback.onShown()
            }
        }
    }
    model.status?.let { RequestDialogs(it, model.releases, snackbarState) }
    val scope = rememberCoroutineScope()
    val onTrailerClick = rememberTrailerOpener(snackbarState)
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
    model.episodeOrders?.let { EpisodeOrdersSheet(it) }
    model.problemForm?.let { ProblemDialog(it) }
    ManagementSheets(model.management)
    Box(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(WindowInsets.statusBars),
    ) {
        // The actions and the summary are next to the poster, and less important facts next to the other sections.
        val isWide = hasWideDetails
        val hasSideColumn = windowSize == WindowSize.LARGE && details.information.isNotEmpty()
        val contentModifier = Modifier.contentWidth()
        val isTelevision = LocalKeyFocus.current.isTelevision
        val hasMotion = !prefersReducedMotion()
        val list = remember { FocusRequester() }
        val listState = rememberLazyListState()
        val actions = remember(onMetadataClick, onPlayClick, model.onSetWatched) {
            EpisodeActions(onMetadataClick, onPlayClick, model.onSetWatched)
        }
        val seasonEpisodes = model.seasonEpisodes
        if (seasonEpisodes != null) LaunchedEffect(Unit) { seasonEpisodes.onShown() }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().focusRequester(list).scrollsToEnds(listState),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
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
                    onRequestsClick = onRequestsClick,
                    onPlayWhenReady = onPlayWhenReady,
                    scrollOffset = { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 0 },
                )
            }

            if (!isWide && details.hasSummary) {
                item(key = "summary") {
                    MediaSummary(
                        details = details,
                        modifier = contentModifier.padding(start = screenMargin, end = screenEndMargin),
                        isShort = seasonEpisodes != null,
                    )
                }
            }

            val upNextId = model.play?.mediaLinkId
            val groups = policies.season?.episodeLines().orEmpty()
            if (seasonEpisodes != null) {
                item(key = "season") {
                    SeasonHeader(seasonEpisodes, model.seasons, model.userStates, model.onSetWatched, onMetadataClick, contentModifier)
                }
                groupItems(policies.season, contentModifier)
                val episodes = seasonEpisodes.episodes
                when {
                    episodes != null -> {
                        val seasonId = seasonEpisodes.season.id
                        episodeItems(seasonId, episodes, upNextId, isWide, isTelevision, hasMotion, actions, contentModifier, groups)
                    }

                    seasonEpisodes.hasFailed -> {
                        item(key = "failed season") { ErrorState("Couldn't load the episodes.", seasonEpisodes.onRetry) }
                    }

                    else -> {
                        item(key = "loading season") { EpisodesSkeleton(isWide, contentModifier) }
                    }
                }
            } else if (model.response is TvShowResponse && model.seasons.isEmpty()) {
                item(key = "no seasons") { EmptyState("No seasons in your library yet.", Icons.Rounded.VideoLibrary) }
            }

            if (model.response is SeasonResponse) {
                if (model.episodes.isNotEmpty()) {
                    item(key = "season") { SectionHeader(episodesLabel(model.episodes), contentModifier) }
                }
                groupItems(policies.season, contentModifier)
                episodeItems(details.mediaId, model.episodes, upNextId, isWide, isTelevision, hasMotion, actions, contentModifier, groups)
            }

            val sections = sections(model, onPlayClick, onMetadataClick, onPersonClick, onCollectionClick, onSceneClick)
            if (hasSideColumn && sections.isNotEmpty()) {
                item(key = "columns") {
                    Row(contentModifier) {
                        SectionColumn(sections, Modifier.weight(1f))
                        InformationSection(details.information, Modifier.width(360.dp))
                    }
                }
            } else {
                items(sections, key = { it.key }, contentType = { it.key }) { Box(contentModifier) { it.content() } }
                if (details.information.isNotEmpty()) {
                    item(key = "information") { InformationSection(details.information, contentModifier) }
                }
            }
        }

        // A title below its parents starts further down.
        val titleTop = headerTop + if (details.showId == null) 0.dp else Space.l
        TitleBar(
            title = details.name,
            isCollapsed = listState.isScrolledPast(titleTop),
            content = list,
            onBackClick = onBackClick,
            topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
        )
        SnackbarHost(snackbarState, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
}

@Composable
internal fun rememberTrailerOpener(messages: SnackbarHostState): (url: String) -> Unit {
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    return { url ->
        try {
            uriHandler.openUri(url)
        } catch (_: Exception) {
            scope.launch { messages.showSnackbar("Couldn't open the trailer") }
        }
    }
}

private class Section(
    val key: String,
    val content: @Composable () -> Unit,
)

@Composable
private fun SectionColumn(
    sections: List<Section>,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.m)) {
        sections.forEach { section -> key(section.key) { section.content() } }
    }
}

private fun sections(
    model: MediaScreenModel.Loaded,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPersonClick: (personId: TagId) -> Unit,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
    onSceneClick: (mediaLinkId: MediaLinkId, start: Duration) -> Unit,
): List<Section> {
    val details = model.details
    return buildList {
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
        if (details.people.isNotEmpty()) {
            add(Section("people") { PeopleRow(details.people, onPersonClick) })
        }
        model.scenes?.let { (mediaLinkId, scenes) ->
            add(Section("scenes") { SceneRow(scenes, onSceneClick = { onSceneClick(mediaLinkId, it.start) }) })
        }
        if (details.bonusFiles.isNotEmpty()) {
            add(Section("extras") { ExtrasRow(details.bonusFiles, onPlayClick) })
        }
        details.collection?.let { add(Section("collection") { TitleRow(it, model.userStates, onMetadataClick) }) }
        if (model.collections.isNotEmpty()) add(Section("collections") { CollectionRow(model.collections, onCollectionClick) })
        details.related?.let { add(Section("related") { TitleRow(it, model.userStates, onMetadataClick) }) }
    }
}

/** The release group of the season, for each version. */
private fun LazyListScope.groupItems(
    season: SeasonGroupsModel?,
    modifier: Modifier = Modifier,
) = items(season?.versions.orEmpty(), key = { "group ${it.versionId.value}" }, contentType = { "group" }) { version ->
    SeasonGroupCard(version, modifier.padding(start = screenMargin, end = screenEndMargin))
}

/**
 * The episodes of a season. On TVs they are next to each other and start at the one that is up next.
 *
 * @param hasMotion whether the episodes of another season fade in.
 */
private fun LazyListScope.episodeItems(
    seasonId: MetadataId,
    episodes: List<EpisodeModel>,
    upNextId: MediaLinkId?,
    isWide: Boolean,
    isTelevision: Boolean,
    hasMotion: Boolean,
    actions: EpisodeActions,
    modifier: Modifier = Modifier,
    groups: Map<MetadataId, List<EpisodeGroupLine>> = emptyMap(),
) {
    if (episodes.isEmpty()) {
        item(key = "no episodes") { EmptyState("No episodes in your library yet.", Icons.Rounded.VideoLibrary) }
    } else if (isTelevision) {
        item(key = "episodes ${seasonId.value}", contentType = "episodes") {
            val upNext = episodes.indexOfFirst { it.mediaLinkId != null && it.mediaLinkId == upNextId }
            SectionRow(
                title = null,
                items = episodes,
                key = { it.episode.id.value },
                modifier = modifier,
                state = rememberLazyListState(upNext.coerceAtLeast(0)),
            ) { EpisodeCard(it, actions, groups = groups[it.episode.id].orEmpty()) }
        }
    } else {
        items(episodes, key = { it.episode.id.value }, contentType = { "episode" }) { item ->
            val fade = if (hasMotion) {
                Modifier.animateItem(fadeInSpec = Motion.enter(), placementSpec = null, fadeOutSpec = Motion.exit())
            } else {
                Modifier
            }
            EpisodeRow(item, isWide, actions, fade.then(modifier), groups[item.episode.id].orEmpty())
        }
    }
}
