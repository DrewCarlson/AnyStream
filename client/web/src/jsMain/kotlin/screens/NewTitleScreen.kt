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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.SectionHeader
import anystream.components.activity.BiIcon
import anystream.components.media.AskButton
import anystream.components.media.ExpectedPlayButton
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaDetails
import anystream.components.media.MediaHeroSkeleton
import anystream.components.media.MediaIcon
import anystream.components.media.MediaPageError
import anystream.components.media.MediaRatings
import anystream.components.media.MediaSummary
import anystream.components.media.TitleStatusLine
import anystream.components.media.TrailerLink
import anystream.components.media.rememberRequestMenu
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.TvShowResponse
import anystream.presentation.releases.NewTitle
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.releases.NewTitlesPresenter
import anystream.presentation.releases.NewTitlesProps
import anystream.presentation.releases.NewTitlesSession
import anystream.presentation.releases.NewTitlesSource
import anystream.presentation.releases.VersionForm
import anystream.presentation.requests.NewSeason
import anystream.presentation.requests.NewTitleScreenModel
import anystream.routing.address
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Article
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** Whether the user may add titles. */
@Composable
internal fun canAddTitles(): Boolean {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    return Permission.check(Permission.ManageTorrents, permissions.orEmpty())
}

/** Who may add titles sees all of them, everybody else what they can request. */
private val newTitlesSource: NewTitlesSource
    @Composable get() = if (canAddTitles()) NewTitlesSource.METADATA_PROVIDER else NewTitlesSource.REQUESTS

/** Kept while other pages are open, as going back leads to the same results. */
private var lastSession: Pair<AnyStreamClient, NewTitlesSession>? = null

private fun sessionOf(client: AnyStreamClient): NewTitlesSession =
    lastSession?.takeIf { it.first === client }?.second ?: NewTitlesSession().also { lastSession = client to it }

/**
 * What the metadata provider finds, below the results of the libraries.
 *
 * @param query null as long as those are loading.
 */
@Composable
internal fun rememberNewTitles(
    query: String?,
    foundIds: Set<MetadataId>,
): NewTitlesModel {
    val client = LocalAnyStreamClient.current
    val session = remember(client) { sessionOf(client) }
    return remember(client) { NewTitlesPresenter(client) }.model(NewTitlesProps(query, foundIds, newTitlesSource, session))
}

@Composable
internal fun NewTitles(model: NewTitlesModel) {
    if (model.isEmpty) return
    SectionHeader("Not in your library")
    model.failure?.let { ErrorBar(it, model.onRetry) }
    if (model.isSearching) {
        Div({
            classes("as-release-progress")
            attr("role", "status")
        }) {
            Span({ classes("spinner-border", "spinner-border-sm") })
            Text("Searching…")
        }
    }
    Div({ classes("as-poster-grid") }) { model.titles.orEmpty().forEach { key(it.remoteId) { NewTitleCard(it) } } }
}

@Composable
private fun NewTitleCard(title: NewTitle) {
    val url = title.route.address
    val kind = if (title.kind == MediaKind.MOVIE) "Movie" else "Show"
    val details = title.status ?: listOfNotNull(kind, title.year?.toString()).joinToString(" · ")
    Article({ classes("as-poster-card") }) {
        Div({ classes("as-poster") }) {
            CardLink(url, {
                classes("as-poster-link")
                attr("aria-label", "${title.title}, $details")
            }) { RemotePoster(title.posterUrl, title.title) }
        }
        Div({ classes("as-poster-caption") }) {
            CardLink(url, {
                classes("as-poster-title")
                attr("title", title.title)
                attr("tabindex", "-1")
            }) { Text(title.title) }
            Div({ classes("as-poster-subtitle") }) { Text(details) }
        }
    }
}

@Composable
private fun RemotePoster(
    url: String?,
    title: String,
) {
    var isMissing by remember(url) { mutableStateOf(false) }
    if (url == null || isMissing) {
        Div({
            classes("as-poster-fallback")
            attr("aria-hidden", "true")
        }) {
            BiIcon("bi-film")
            Span { Text(title) }
        }
    } else {
        RemoteImage(url, "as-poster-image", "loaded") { isMissing = true }
    }
}

@Composable
private fun RemoteImage(
    url: String,
    vararg classes: String,
    onMissing: () -> Unit,
) {
    key(url) {
        Img(url, "") {
            classes(*classes)
            attr("loading", "lazy")
            // Nobody there has to know where the server is.
            attr("referrerpolicy", "no-referrer")
            addEventListener("error") { onMissing() }
        }
    }
}

/**
 * A movie or show that the server doesn't have.
 *
 * @param remoteId of the metadata provider
 */
@Composable
fun NewTitleScreen(
    remoteId: String,
    model: NewTitleScreenModel,
) {
    when (model) {
        NewTitleScreenModel.Loading -> MediaHeroSkeleton()
        is NewTitleScreenModel.NotFound -> MediaPageError(model.message, message = null, onRetry = null)
        is NewTitleScreenModel.LoadingFailed -> MediaPageError(model.message, "Check your connection and try again.", model.onRetry)
        is NewTitleScreenModel.Loaded -> key(remoteId) { NewTitlePage(remoteId, model) }
    }
}

@Composable
private fun NewTitlePage(
    remoteId: String,
    model: NewTitleScreenModel.Loaded,
) {
    val router = Router.current
    val toaster = LocalToaster.current
    val status = model.status
    val details = remember(model.response) { MediaDetails(model.response) }
    val canAdd = canAddTitles()
    var isAdding by remember { mutableStateOf(false) }
    val menu = rememberRequestMenu(status)
    var isBackdropMissing by remember(model.backdropUrl) { mutableStateOf(false) }
    Div({ classes("as-media-page") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            model.backdropUrl?.takeIf { !isBackdropMissing }?.let { RemoteImage(it) { isBackdropMissing = true } }
        }
        Section({ classes("as-media-hero", "is-title") }) {
            MediaBackButton()
            Div({ classes("as-media-hero-content") }) {
                Div({ classes("as-media-poster") }) { HeroPoster(model.posterUrl) }
                Div({ classes("as-media-heading") }) {
                    H1 { Text(details.title) }
                    Div({ classes("as-media-meta") }) {
                        details.facts.forEach { Span { Text(it) } }
                        details.rating?.takeIf(String::isNotBlank)?.let { Span { Text(it) } }
                    }
                    if (model.genres.isNotEmpty()) {
                        Div({ classes("as-media-genres") }) { model.genres.forEach { Span { Text(it) } } }
                    }
                    if (details.ratings.isNotEmpty()) MediaRatings(details, personalRating = null)
                    MediaSummary(details)
                    TitleStatusLine(status, canPlay = false)
                    Div({ classes("as-media-actions") }) {
                        when {
                            canAdd -> {
                                Button({
                                    classes("as-media-play")
                                    type(ButtonType.Button)
                                    onClick { isAdding = true }
                                }) {
                                    MediaIcon("plus-lg")
                                    Text("Add to library")
                                }
                            }

                            status.isPlayExpected -> {
                                ExpectedPlayButton()
                            }

                            else -> {
                                status.ask?.takeIf { it.isMain }?.let { AskButton(it) }
                            }
                        }
                        details.extras.trailerId?.let { TrailerLink(it) }
                        OverflowMenu(listOf(menu))
                    }
                }
            }
        }
        if (model.seasons.isNotEmpty()) NewSeasons(model.seasons)
    }
    if (isAdding) {
        val show = model.response as? TvShowResponse
        VersionDialog(
            heading = "Add ${details.title}",
            confirmLabel = "Add to library",
            form = VersionForm.NewTitle(if (show == null) MediaKind.MOVIE else MediaKind.TV, remoteId, show?.seasons.orEmpty()),
            onNotSearched = { toaster.show(it) },
            onSaved = { router.navigate("/media/${it.metadataId}", replace = true) },
            onClose = { isAdding = false },
        )
    }
}

@Composable
private fun NewSeasons(seasons: List<NewSeason>) {
    Section({
        classes("as-media-section")
        attr("aria-labelledby", SEASONS_TITLE)
    }) {
        H2({
            classes("as-media-section-title")
            id(SEASONS_TITLE)
        }) { Text("Seasons") }
        Ul({ classes("as-new-seasons") }) {
            seasons.forEach { season ->
                key(season.number) {
                    Li {
                        Span { Text(season.name) }
                        season.details?.let { Span({ classes("as-media-muted") }) { Text(it) } }
                    }
                }
            }
        }
    }
}

private const val SEASONS_TITLE = "new-seasons-title"

@Composable
private fun HeroPoster(url: String?) {
    var isMissing by remember(url) { mutableStateOf(false) }
    if (url == null || isMissing) {
        Div({
            classes("as-media-artwork-fallback")
            attr("role", "img")
            attr("aria-label", "No artwork")
        }) { MediaIcon("film") }
    } else {
        RemoteImage(url) { isMissing = true }
    }
}
