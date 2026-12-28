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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.SectionHeader
import anystream.components.activity.BiIcon
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaDetails
import anystream.components.media.MediaHeroSkeleton
import anystream.components.media.MediaIcon
import anystream.components.media.MediaRatings
import anystream.components.media.MediaSummary
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.MovieResponse
import anystream.presentation.releases.NewTitle
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.releases.NewTitlesPresenter
import anystream.presentation.releases.NewTitlesProps
import anystream.presentation.releases.VersionForm
import anystream.screens.settings.sections.Loaded
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import io.ktor.http.encodeURLPathPart
import js.uri.encodeURIComponent
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Article
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The page of a title that the server doesn't have yet. */
internal fun newTitleAddress(remoteId: String): String = "/title/${remoteId.encodeURLPathPart()}"

/** Whether the user may add titles. */
@Composable
internal fun canAddTitles(): Boolean {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    return Permission.check(Permission.ManageTorrents, permissions.orEmpty())
}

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
    return remember(client) { NewTitlesPresenter(client) }.model(NewTitlesProps(query, foundIds))
}

@Composable
internal fun NewTitles(model: NewTitlesModel) {
    val titles = model.titles.orEmpty()
    if (titles.isEmpty() && !model.isSearching && model.failure == null) return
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
    Div({ classes("as-poster-grid") }) { titles.forEach { key(it.remoteId) { NewTitleCard(it) } } }
}

@Composable
private fun NewTitleCard(title: NewTitle) {
    val url = title.metadataId?.let { "/media/$it" } ?: newTitleAddress(title.remoteId)
    val details = listOfNotNull(if (title.kind == MediaKind.MOVIE) "Movie" else "Show", title.year?.toString()).joinToString(" · ")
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

@Composable
fun NewTitleScreen(remoteId: String) {
    val client = LocalAnyStreamClient.current
    if (!canAddTitles()) {
        EmptyState("bi-lock", "You can't add titles", "Ask a server administrator for access.")
        return
    }
    key(remoteId) {
        val page = remember { Loaded { client.acquisitions.getTitlePage(remoteId) } }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) { page.load() }
        val response = page.value
        when {
            response != null -> NewTitlePage(remoteId, remember(response) { MediaDetails(response) })
            page.hasFailed -> ErrorState("Couldn't load this title") { scope.launch { page.load() } }
            else -> MediaHeroSkeleton()
        }
    }
}

@Composable
private fun NewTitlePage(
    remoteId: String,
    details: MediaDetails,
) {
    val router = Router.current
    val storedId = details.item.mediaId.takeIf { it.value != remoteId }
    if (storedId != null) {
        LaunchedEffect(storedId) { router.navigate("/media/$storedId", replace = true) }
        return
    }
    val toaster = LocalToaster.current
    var isAdding by remember { mutableStateOf(false) }
    val extras = details.extras
    var isBackdropMissing by remember { mutableStateOf(false) }
    Div({ classes("as-media-page") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            extras.backdropUrl?.takeIf { !isBackdropMissing }?.let { RemoteImage(it) { isBackdropMissing = true } }
        }
        Section({ classes("as-media-hero", "is-title") }) {
            MediaBackButton()
            Div({ classes("as-media-hero-content") }) {
                Div({ classes("as-media-poster") }) { HeroPoster(extras.posterUrl) }
                Div({ classes("as-media-heading") }) {
                    H1 { Text(details.title) }
                    Div({ classes("as-media-meta") }) {
                        details.facts.forEach { Span { Text(it) } }
                        details.rating?.takeIf(String::isNotBlank)?.let { Span { Text(it) } }
                    }
                    if (details.item.genres.isNotEmpty()) {
                        Div({ classes("as-media-genres") }) { details.item.genres.forEach { Span { Text(it.name) } } }
                    }
                    if (details.ratings.isNotEmpty()) MediaRatings(details, personalRating = null)
                    MediaSummary(details)
                    P({ classes("as-media-availability") }) { Text("Not in your library") }
                    Div({ classes("as-media-actions") }) {
                        Button({
                            classes("as-media-play")
                            type(ButtonType.Button)
                            onClick { isAdding = true }
                        }) {
                            MediaIcon("plus-lg")
                            Text("Add to library")
                        }
                        extras.trailerId?.let { id ->
                            A("https://www.youtube.com/watch?v=${encodeURIComponent(id)}", {
                                classes("as-iconbtn")
                                attr("target", "_blank")
                                attr("rel", "noopener noreferrer")
                                tooltip("Watch the trailer on YouTube")
                            }) { MediaIcon("film") }
                        }
                    }
                }
            }
        }
    }
    if (isAdding) {
        VersionDialog(
            heading = "Add ${details.title}",
            confirmLabel = "Add to library",
            form = VersionForm.NewTitle(if (details.response is MovieResponse) MediaKind.MOVIE else MediaKind.TV, remoteId),
            // A movie has its own choice whether something is downloaded.
            hint = "Nothing is downloaded yet. You can choose a release on the next page.".takeUnless { details.response is MovieResponse },
            onNotSearched = { toaster.show(it) },
            onSaved = { router.navigate("/media/${it.metadataId}", replace = true) },
            onClose = { isAdding = false },
        )
    }
}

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
