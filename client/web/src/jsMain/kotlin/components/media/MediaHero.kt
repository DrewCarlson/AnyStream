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
package anystream.components.media

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.ContextMenuItem
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.rememberContextMenuState
import anystream.components.together.PlayOffer
import anystream.components.together.TogetherButton
import anystream.models.*
import anystream.models.api.EpisodeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.playerMediaLinkId
import anystream.presentation.media.PlayModel
import anystream.presentation.media.STANDARD_EDITION
import anystream.presentation.model.MenuOptionModel
import anystream.presentation.newepisodes.FollowModel
import anystream.startOver
import anystream.state.LocalMediaImageVersions
import anystream.util.clockTimeAfter
import anystream.util.findAppLink
import anystream.util.shareLink
import anystream.util.toAddressQuery
import app.softwork.routingcompose.Router
import js.uri.encodeURIComponent
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun MediaHero(
    details: MediaDetails,
    play: PlayModel?,
    onSelectFile: (MediaLinkId) -> Unit,
    isWatched: Boolean,
    onWatchedChange: (Boolean) -> Unit,
    isInWatchlist: Boolean?,
    onWatchlistChange: (Boolean) -> Unit,
    onAddToPlaylist: () -> Unit,
    personalRating: PersonalRating?,
    onRate: (Int?) -> Unit,
    onAddToCollection: (() -> Unit)?,
    follow: FollowModel?,
    onReportProblem: () -> Unit,
    options: List<MenuOptionModel>,
    onEditDetails: () -> Unit,
    onEditArtwork: () -> Unit,
    shareUrl: String?,
    onFiles: () -> Unit,
) {
    val toaster = LocalToaster.current
    var isRating by remember { mutableStateOf(false) }
    if (isRating && personalRating != null) RatingDialog(details.title, personalRating, onRate, onClose = { isRating = false })
    val streams = details.response.streamEncodings[play?.mediaLinkId].orEmpty()
    val isVideo = details.response is MovieResponse || details.response is EpisodeResponse
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-media-hero-content") }) {
            Div({ classes("as-media-poster") }) { MediaArtwork(details.posterId, "poster", details.title, 600) }
            Div({ classes("as-media-heading") }) {
                Div({ classes("as-media-badges") }) {
                    Span({ classes("as-media-kind") }) { Text(details.label) }
                    streams.video()?.quality()?.let { Span { Text(it) } }
                    details.rating?.takeIf(String::isNotBlank)?.let { Span({ attr("aria-label", "Rated $it") }) { Text(it) } }
                }
                if (details.response is EpisodeResponse || details.response is SeasonResponse) {
                    LinkedText("/media/${details.rootId}", attrs = { classes("as-media-parent") }) { Text(details.item.contentTitle) }
                }
                H1 { Text(details.title) }
                details.originalTitle?.let { P({ classes("as-media-original-title") }) { Text("Original title: $it") } }
                (details.response as? EpisodeResponse)?.let { response ->
                    val episode = response.episode
                    P({ classes("as-media-subtitle") }) {
                        LinkedText("/media/${episode.seasonId}") {
                            Text(if (episode.seasonNumber == 0) "Specials" else "Season ${episode.seasonNumber}")
                        }
                        Text(" · Episode ${episode.number}")
                    }
                    val others = response.otherFileEpisodes
                    if (others.isNotEmpty()) {
                        P({ classes("as-media-subtitle") }) {
                            Text("In the same file: ")
                            others.forEachIndexed { index, other ->
                                if (index > 0) Text(", ")
                                LinkedText("/media/${other.id}") { Text("Episode ${other.number} - ${other.name}") }
                            }
                        }
                    }
                }
                Div({ classes("as-media-meta") }) {
                    details.facts.forEach { Span { Text(it) } }
                    if (isVideo && play != null && play.remaining == null) details.runtime?.let { Span { EndTime(it) } }
                }
                if (details.item.genres.isNotEmpty()) {
                    Div({ classes("as-media-genres") }) { details.item.genres.forEach { GenreLink(it, details) } }
                }
                if (details.ratings.isNotEmpty() || personalRating?.value != null) MediaRatings(details, personalRating?.value)
                Div({ classes("as-media-actions") }) {
                    Button({
                        classes("as-media-play")
                        if (play == null) disabled()
                        onClick { playerMediaLinkId.value = play?.mediaLinkId }
                    }) {
                        MediaIcon("play-fill")
                        Text(play?.label ?: "Unavailable")
                    }
                    if (play?.progress != null) {
                        MediaAction("Start over", "arrow-counterclockwise") { startOver(play.mediaLinkId) }
                    }
                    MediaAction(
                        label = if (isWatched) "Watched" else "Mark watched",
                        icon = if (isWatched) "check-circle-fill" else "check-circle",
                        description = if (isWatched) "Watched, mark as unwatched" else null,
                        isActive = isWatched,
                    ) { onWatchedChange(!isWatched) }
                    if (isInWatchlist != null) {
                        MediaAction(
                            label = if (isInWatchlist) "In watchlist" else "Add to watchlist",
                            icon = if (isInWatchlist) "bookmark-fill" else "bookmark",
                            description = if (isInWatchlist) "In watchlist, remove from watchlist" else null,
                            isActive = isInWatchlist,
                        ) { onWatchlistChange(!isInWatchlist) }
                    }
                    if (personalRating != null) {
                        val value = personalRating.value
                        MediaAction(
                            label = if (value == null) "Rate" else "Rated $value",
                            icon = if (value == null) "star" else "star-fill",
                            description = value?.let { "My rating is $it of ${PersonalRating.MAX}, change it" },
                            isActive = value != null,
                        ) { isRating = true }
                    }
                    if (follow != null) {
                        val isFollowing = follow.isFollowing
                        MediaAction(
                            label = if (isFollowing) "Following" else "Follow",
                            icon = if (isFollowing) "bell-fill" else "bell",
                            description = if (isFollowing) "Following, stop following" else "Follow to see new episodes",
                            isActive = isFollowing,
                        ) { follow.onSetFollowing(!isFollowing) }
                    }
                    MediaAction("Add to playlist", "plus-lg", onClick = onAddToPlaylist)
                    onAddToCollection?.let { MediaAction("Add to collection", "collection-play", onClick = it) }
                    details.extras.trailerId?.let { id ->
                        A("https://www.youtube.com/watch?v=${encodeURIComponent(id)}", {
                            classes("as-media-action")
                            attr("target", "_blank")
                            attr("rel", "noopener noreferrer")
                            attr("aria-label", "Trailer, opens YouTube in a new tab")
                        }) {
                            MediaIcon("film")
                            Span { Text("Trailer") }
                        }
                    }
                    play?.let {
                        TogetherButton(PlayOffer(it.mediaLinkId)) { _, onClick ->
                            MediaAction("Play on or with", "display", onClick = onClick)
                        }
                    }
                    shareUrl?.let { url -> MediaAction("Share", "share") { shareLink(details.title, url, toaster) } }
                    MediaAction("Report a problem", "flag", onClick = onReportProblem)
                    findAppLink("/media/${details.item.mediaId}${window.location.search}")?.let { link ->
                        A(link, { classes("as-media-action", "as-app-link") }) {
                            MediaIcon("phone")
                            Span { Text("Open in the app") }
                        }
                    }
                    if (options.isNotEmpty()) MediaMenu(details, play, options, onEditDetails, onEditArtwork, onFiles)
                }
                val remaining = play?.remaining
                if (play?.progress != null && remaining != null) {
                    Div({ classes("as-media-resume") }) {
                        Progress({
                            attr("max", "1")
                            attr("value", play.progress.toString())
                            attr("aria-label", "Playback progress")
                        })
                        Span { Text("${remaining.asFriendlyString().ifBlank { "Less than a minute" }} left") }
                        Span { EndTime(remaining) }
                    }
                }
                if (play == null) P({ classes("as-media-availability") }) { Text("No playable file available in your library.") }
                val files = details.response.mediaLinks.filter { it.canPlay() }
                if (isVideo && play != null && files.size > 1) {
                    Label(null, { classes("as-media-version") }) {
                        Span { Text("Version") }
                        Select({ onChange { onSelectFile(MediaLinkId(it.value!!)) } }) {
                            val editions = files.groupBy(MediaLink::edition)
                            editions.forEach { (edition, versions) ->
                                val choices = @Composable {
                                    versions.forEach { file ->
                                        Option(file.id.value, { if (file.id == play.mediaLinkId) selected() }) {
                                            val version = file.describeVersion(details.response.streamEncodings[file.id].orEmpty())
                                            Text(listOfNotNull(edition, version).joinToString(" · "))
                                        }
                                    }
                                }
                                if (editions.size > 1) OptGroup(edition ?: STANDARD_EDITION) { choices() } else choices()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MediaBackButton() {
    val router = Router.current
    Button({
        classes("as-media-back")
        attr("aria-label", "Back")
        onClick { if (window.history.length > 1) window.history.back() else router.navigate("/home") }
    }) { MediaIcon("chevron-left") }
}

@Composable
private fun MediaAction(
    label: String,
    icon: String,
    description: String? = null,
    isActive: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-media-action")
        if (isActive) classes("is-active")
        description?.let { attr("aria-label", it) }
        onClick { onClick() }
    }) {
        MediaIcon(icon)
        Span { Text(label) }
    }
}

@Composable
private fun MediaMenu(
    details: MediaDetails,
    play: PlayModel?,
    options: List<MenuOptionModel>,
    onEditDetails: () -> Unit,
    onEditArtwork: () -> Unit,
    onFiles: () -> Unit,
) {
    val router = Router.current
    val menu = rememberContextMenuState()
    var anchor by remember { mutableStateOf<HTMLElement?>(null) }
    Button({
        classes("as-media-action")
        attr("aria-label", "More options")
        attr("aria-haspopup", "menu")
        attr("aria-expanded", menu.isOpen.toString())
        ref {
            anchor = it
            onDispose { anchor = null }
        }
        onClick {
            anchor?.let { element ->
                menu.openFrom(
                    element,
                    listOf(
                        ContextMenuItem.action("Edit details", icon = "bi-pencil", onClick = onEditDetails),
                        ContextMenuItem.action("Change artwork", icon = "bi-image", onClick = onEditArtwork),
                    ) + options.map { option ->
                        if (option.label == "Fix Match") {
                            ContextMenuItem.action("Fix match", icon = "bi-search", onClick = {
                                if (details.response is MovieResponse || details.response is EpisodeResponse) {
                                    play?.let { router.navigate("/settings/library/items/${it.mediaLinkId}") } ?: onFiles()
                                } else {
                                    onFiles()
                                }
                            })
                        } else {
                            ContextMenuItem.action(option.label, onClick = option.onClick)
                        }
                    },
                )
            }
        }
    }) {
        MediaIcon("three-dots")
        Span { Text("More") }
    }
    menu.Render()
}

/** When [duration] is over if it starts now. */
@Composable
private fun EndTime(duration: Duration) {
    val time by produceState(clockTimeAfter(duration), duration) {
        while (true) {
            value = clockTimeAfter(duration)
            delay(10.seconds)
        }
    }
    Text("Ends at $time")
}

/** Leads to the titles of the library with the same genre. */
@Composable
internal fun GenreLink(
    genre: Genre,
    details: MediaDetails,
) {
    val libraries by LocalAnyStreamClient.current.library.libraries
        .collectAsState()
    val kind = if (details.item.mediaType == MediaType.MOVIE) MediaKind.MOVIE else MediaKind.TV
    // Older servers don't send it.
    val libraryId = details.libraryId ?: libraries.firstOrNull { it.mediaKind == kind }?.id
    if (libraryId == null) {
        Span { Text(genre.name) }
    } else {
        LinkedText("/library/$libraryId${LibraryQuery(genre = genre.id).toAddressQuery()}") { Text(genre.name) }
    }
}

@Composable
private fun MediaRatings(
    details: MediaDetails,
    personalRating: Int?,
) {
    Ul({
        classes("as-media-ratings")
        attr("aria-label", "Ratings")
    }) {
        if (personalRating != null) {
            Li {
                Span({ classes("as-media-muted") }) { Text("My rating") }
                B { Text("$personalRating/${PersonalRating.MAX}") }
            }
        }
        details.ratings.forEach { rating ->
            Li({ rating.votes?.let { title("$it votes") } }) {
                val content = @Composable {
                    Span({ classes("as-media-muted") }) { Text(rating.sourceName) }
                    B { Text(rating.text()) }
                }
                val url = details.ratingUrl(rating)
                if (url == null) {
                    content()
                } else {
                    A(url, {
                        attr("target", "_blank")
                        attr("rel", "noopener noreferrer")
                    }) { content() }
                }
            }
        }
    }
}

@Composable
internal fun MediaIcon(name: String) {
    I({
        classes("bi", "bi-$name")
        attr("aria-hidden", "true")
    })
}

@Composable
internal fun MediaArtwork(
    id: MetadataId,
    type: String,
    description: String,
    width: Int,
) {
    val client = LocalAnyStreamClient.current
    val version = LocalMediaImageVersions.current.version(id, ImageType.fromLegacyString(type) ?: ImageType.POSTER)
    val url = client.images.buildImageUrl(type, id, width) + "&t=$version"
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) {
        Div({
            classes("as-media-artwork-fallback")
            attr("role", "img")
            attr("aria-label", description.ifBlank { "No artwork" })
        }) {
            if (type != "backdrop") MediaIcon("film")
        }
    } else {
        // The handler belongs to one address.
        key(url) {
            Img(url, description) {
                if (type != "backdrop") attr("loading", "lazy")
                ref { element ->
                    element.onerror = { _, _, _, _, _ ->
                        failed = true
                        null
                    }
                    onDispose { element.onerror = null }
                }
            }
        }
    }
}
