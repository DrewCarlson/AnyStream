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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.PosterCard
import anystream.components.PosterGridSkeleton
import anystream.components.PosterImage
import anystream.components.ToastLevel
import anystream.components.rememberContextMenuState
import anystream.models.MetadataId
import anystream.models.api.PODCAST_URL_LENGTH_MAX
import anystream.models.api.PodcastEpisode
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.music.LocalMusicPlayer
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.music.MusicState
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.presentation.podcast.SubscribeModel
import anystream.presentation.podcast.details
import anystream.presentation.podcast.playedShare
import anystream.presentation.podcast.subtitle
import anystream.routing.Routes
import anystream.screens.settings.sections.saveFile
import app.softwork.routingcompose.Router
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLInputElement
import org.w3c.fetch.Response
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag

internal const val PODCAST_ICON = "bi-broadcast"
private const val TITLE = "Podcasts"

/** How many episodes are added to the list at once. */
private const val PAGE_SIZE = 50

@Composable
internal fun PodcastsScreen(model: PodcastsScreenModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        model.message?.let {
            toaster.show(it)
            model.onMessageShown()
        }
    }
    when (val state = model.state) {
        MusicState.Loading -> {
            ListPage(TITLE, hasBackButton = true) { Loading { PosterGridSkeleton(isSquare = true) } }
        }

        MusicState.NotFound -> {
            ListPage(TITLE, hasBackButton = true) {
                EmptyState(PODCAST_ICON, "Podcasts aren't available", "Update your server to use podcasts.")
            }
        }

        is MusicState.LoadingFailed -> {
            ListPageError(TITLE, "Couldn't load your podcasts", hasBackButton = true, state.onRetry)
        }

        is MusicState.Loaded -> {
            PodcastsPage(model, state.content)
        }
    }
    if (model.subscribing.isOpen) SubscribeDialog(model.subscribing)
}

@Composable
private fun PodcastsPage(
    model: PodcastsScreenModel,
    content: PodcastsResponse,
) {
    val menu = rememberContextMenuState()
    val podcasts = content.podcasts
    ReloadEpisodes(content.nextEpisodes, model.onPlayed)
    ListPage(
        title = TITLE,
        count = podcasts.size.toString().takeIf { podcasts.isNotEmpty() },
        hasBackButton = true,
        actions = {
            if (podcasts.isNotEmpty()) NewButton("Add podcast", onClick = model.subscribing.onOpen)
            FeedListMenu(canExport = podcasts.isNotEmpty(), model.onImport)
        },
    ) {
        if (podcasts.isEmpty()) {
            EmptyState(
                icon = PODCAST_ICON,
                title = "No podcasts yet",
                body = "Add a podcast by its RSS feed, or import your list from another app in the menu.",
                action = EmptyAction("Add podcast", icon = "bi-plus-lg", onClick = model.subscribing.onOpen),
            )
        } else {
            Div({ classes("as-poster-grid") }) {
                podcasts.forEach { podcast ->
                    key(podcast.id.value) {
                        PosterCard(
                            title = podcast.title,
                            url = "/${Routes.Podcast(podcast.id).path}",
                            images = listOfNotNull(podcast.coverId?.let(::CardImage)),
                            menu = menu,
                            subtitle = podcast.subtitle.ifEmpty { "\u00A0" },
                            isSquare = true,
                            icon = PODCAST_ICON,
                        )
                    }
                }
            }
            if (content.nextEpisodes.isNotEmpty()) {
                H2({ classes("as-media-section-title") }) { Text("Next episodes") }
                Ul({ classes("list-unstyled") }) {
                    content.nextEpisodes.forEach { key(it.id.value) { EpisodeRow(it, showsPodcast = true) } }
                }
            }
        }
    }
    menu.Render()
}

/** Exchanges the podcasts with other apps. */
@Composable
private fun FeedListMenu(
    canExport: Boolean,
    onImport: (opml: String) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf<HTMLInputElement?>(null) }
    Input(InputType.File) {
        classes("d-none")
        attr("accept", ".opml,.xml,text/xml,text/x-opml")
        attr("aria-label", "OPML file")
        ref {
            input = it
            onDispose { input = null }
        }
        onChange { event ->
            event.target.files
                ?.item(0)
                ?.let { file -> scope.launch { onImport(Response(file).text().await()) } }
            // The same file can be chosen again.
            event.target.value = ""
        }
    }
    val import = ContextMenuItem.action("Import OPML file", icon = "bi-upload") { input?.click() }
    val export = ContextMenuItem.action("Export OPML file", icon = "bi-download") {
        scope.launch {
            try {
                saveFile(Blob(arrayOf(client.podcasts.export()), BlobPropertyBag("text/xml")), "podcasts.opml")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't export your podcasts", ToastLevel.Error, "Check your connection and try again.")
            }
        }
    }
    OverflowMenu(listOf(listOfNotNull(import, export.takeIf { canExport })))
}

@Composable
private fun SubscribeDialog(model: SubscribeModel) {
    var url by remember { mutableStateOf("") }
    Dialog("Add podcast", model.onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                model.onSubmit(url)
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("RSS feed address")
                TextInput(url) {
                    classes("form-control")
                    maxLength(PODCAST_URL_LENGTH_MAX)
                    placeholder("https://example.com/feed.xml")
                    attr("inputmode", "url")
                    attr("autocapitalize", "off")
                    onInput { url = it.value }
                }
            }
            model.problem?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(model.onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (url.isBlank() || model.isWorking) disabled()
                }) { Text(if (model.isWorking) "Adding…" else "Add") }
            }
        }
    }
}

@Composable
internal fun PodcastScreen(model: PodcastScreenModel) {
    PlaylistMessage(model.message, model.onMessageShown)
    when (val state = model.state) {
        MusicState.Loading -> {
            ListPage("Podcast", hasBackButton = true) { Loading { ListRowsSkeleton(hasPicture = false) } }
        }

        MusicState.NotFound -> {
            val router = Router.current
            EmptyState(
                icon = PODCAST_ICON,
                title = "You aren't subscribed to this podcast",
                action = EmptyAction("Show all podcasts") { router.navigate("/${Routes.Podcasts.path}") },
            )
        }

        is MusicState.LoadingFailed -> {
            ListPageError("Podcast", "Couldn't load this podcast", hasBackButton = true, state.onRetry)
        }

        is MusicState.Loaded -> {
            PodcastPage(model, state.content)
        }
    }
}

@Composable
private fun PodcastPage(
    model: PodcastScreenModel,
    content: PodcastResponse,
) {
    val podcast = content.podcast
    val siteUrl = content.siteUrl
    var isLeaving by remember { mutableStateOf(false) }
    var shownCount by remember { mutableIntStateOf(PAGE_SIZE) }
    ReloadEpisodes(content.episodes, model.onPlayed)
    Div({ classes("as-list-page") }) {
        ListHeader(
            title = podcast.title,
            details = podcast.author.orEmpty(),
            posterIds = listOfNotNull(podcast.coverId),
            icon = PODCAST_ICON,
            description = content.description,
        ) {
            OverflowMenu(
                listOf(
                    listOfNotNull(
                        siteUrl?.let { url ->
                            ContextMenuItem.action("Open website", icon = "bi-box-arrow-up-right") {
                                window.open(url, "_blank", "noopener,noreferrer")
                            }
                        },
                    ),
                    listOf(ContextMenuItem.action("Unsubscribe", icon = "bi-trash", danger = true) { isLeaving = true }),
                ),
            )
        }
        Div({ classes("as-list-body") }) {
            if (content.hasFailed) {
                P({
                    classes("as-media-muted")
                    attr("role", "status")
                }) { Text("The server couldn't update this podcast, so new episodes may be missing.") }
            }
            if (content.episodes.isEmpty()) {
                EmptyState(PODCAST_ICON, "No episodes yet", "Episodes appear here once the server loads this podcast.")
            } else {
                Ul({ classes("list-unstyled") }) {
                    content.episodes.take(shownCount).forEach { episode ->
                        key(episode.id.value) { EpisodeRow(episode, showsPodcast = false, model.onPlayedChange) }
                    }
                }
                if (content.episodes.size > shownCount) {
                    Button({
                        classes("as-btn-secondary", "as-list-more")
                        type(ButtonType.Button)
                        onClick { shownCount += PAGE_SIZE }
                    }) { Text("Show more") }
                }
            }
        }
    }
    if (isLeaving) {
        Dialog("Unsubscribe from ${podcast.title}?", onClose = { isLeaving = false }) {
            P { Text("Your progress in its episodes will be deleted.") }
            Div({ classes("as-dialog-actions") }) {
                CancelButton { isLeaving = false }
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    onClick {
                        isLeaving = false
                        model.onUnsubscribe()
                    }
                }) { Text("Unsubscribe") }
            }
        }
    }
}

/** Shows the new position of an episode after the player has left it. */
@Composable
private fun ReloadEpisodes(
    episodes: List<PodcastEpisode>,
    onPlayed: () -> Unit,
) {
    val playing = LocalMusicPlayer.current.book
        ?.book
        ?.id
    ReloadAfterPlaying(episodes.any { it.id == playing }, onPlayed)
}

/** @param onPlayedChange null when it can't be changed here. */
@Composable
private fun EpisodeRow(
    episode: PodcastEpisode,
    showsPodcast: Boolean,
    onPlayedChange: ((episodeId: MetadataId, isPlayed: Boolean) -> Unit)? = null,
) {
    val player = LocalMusicPlayer.current
    val router = Router.current
    val url = "/${Routes.Audiobook(episode.id).path}"
    val isPlayed = episode.progress?.isFinished == true
    Li({ classes("as-list-row") }) {
        if (showsPodcast) {
            CardLink(url, {
                classes("as-list-picture", "is-square")
                // The title next to it has the same target.
                attr("tabindex", "-1")
                attr("aria-hidden", "true")
            }) { PosterImage(listOfNotNull(episode.podcast.coverId?.let(::CardImage)), "", 240, PODCAST_ICON) }
        }
        Div({ classes("as-list-text") }) {
            H3 { CardLink(url, {}) { Text(episode.title) } }
            if (showsPodcast) P { Text(episode.podcast.title) }
            P { Text(episode.details) }
            episode.playedShare?.let { ReadingProgressBar(it, "${(it * 100).toInt()}% played") }
        }
        if (episode.isNew) Span({ classes("as-list-tag", "is-new") }) { Text("New") }
        Div({ classes("as-list-row-actions") }) {
            // The player would store its own position again.
            if (onPlayedChange != null && player.book?.book?.id != episode.id) {
                FinishedButton(isPlayed, "Mark as played", "Mark as unplayed") { onPlayedChange(episode.id, it) }
            }
            IconButton("bi-play-fill", "Play ${episode.title}") {
                player.continueBook(episode.id, onFailure = { router.navigate(url) })
            }
        }
    }
}
