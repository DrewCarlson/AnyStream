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
import anystream.components.COLLECTION_ICON
import anystream.components.ContextMenuItem
import anystream.components.IconButton
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.MediaShelfSkeleton
import anystream.components.OverflowMenu
import anystream.components.WatchedButton
import anystream.components.goBack
import anystream.components.together.PlayOffer
import anystream.components.together.togetherAction
import anystream.models.*
import anystream.models.api.EpisodeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.playerMediaLinkId
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.STANDARD_EDITION
import anystream.presentation.model.MenuOptionIcon
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.requests.acquisition
import anystream.presentation.server.goesOn
import anystream.presentation.server.text
import anystream.screens.PLAYLIST_ICON
import anystream.screens.settings.fileAddress
import anystream.startOver
import anystream.state.LocalMediaImageVersions
import anystream.util.clockTimeAfter
import anystream.util.findAppLink
import anystream.util.formatted
import anystream.util.parseMoment
import anystream.util.shareLink
import anystream.util.toAddressQuery
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import js.uri.encodeURIComponent
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun MediaHero(
    details: MediaDetails,
    model: MediaScreenModel.Loaded,
    play: PlayModel?,
    watchState: UserMediaState?,
    status: TitleStatusModel,
    downloads: TitleDownloads,
    onWatchedChange: (Boolean) -> Unit,
    onSelectFile: (MediaLinkId) -> Unit,
) {
    val personalRating = model.personalRating
    var isRating by remember { mutableStateOf(false) }
    if (isRating && personalRating != null) RatingDialog(details.title, personalRating, model.onRate, onClose = { isRating = false })
    val badges = model.details.files
        .find { it.id == play?.mediaLinkId }
        ?.badges
        .orEmpty()
    // From a link to a moment of it.
    val moment = remember(details.item.mediaId) { parseMoment(window.location.search) }
        ?.takeIf { it < (details.runtime ?: Duration.INFINITE) }
    val requestMenu = rememberRequestMenu(status)
    val isVideo = details.response is MovieResponse || details.response is EpisodeResponse
    Section({ classes("as-media-hero", "is-title") }) {
        MediaBackButton()
        Div({ classes("as-media-hero-content") }) {
            Div({ classes("as-media-poster") }) { MediaArtwork(details.posterId, "poster", "", 600) }
            Div({ classes("as-media-heading") }) {
                if (details.response is EpisodeResponse || details.response is SeasonResponse) {
                    LinkedText("/media/${details.rootId}", attrs = { classes("as-media-parent") }) { Text(details.item.contentTitle) }
                }
                H1 { Text(details.title) }
                (details.response as? EpisodeResponse)?.let { EpisodePlace(it) }
                Div({ classes("as-media-meta") }) {
                    details.facts.forEach { Span { Text(it) } }
                    details.rating?.takeIf(String::isNotBlank)?.let {
                        Span {
                            Span({ classes("visually-hidden") }) { Text("Rated ") }
                            Text(it)
                        }
                    }
                    if (badges.isNotEmpty()) Span { Span({ classes("as-media-badges") }) { badges.forEach { Span { Text(it) } } } }
                    if (isVideo && play != null && play.remaining == null) details.runtime?.let { Span { EndTime(it) } }
                }
                if (details.item.genres.isNotEmpty()) {
                    Div({ classes("as-media-genres") }) { details.item.genres.forEach { GenreLink(it, details) } }
                }
                if (details.ratings.isNotEmpty() || personalRating?.value != null) MediaRatings(details, personalRating?.value)
                MediaSummary(details)
                play?.let { ResumeLine(it) }
                val acquisition = details.response.acquisition
                val wanted = downloads.shownWanted(acquisition, canPlay = play != null)
                TitleStatusLine(status, canPlay = play != null, isExplained = wanted.isNotEmpty())
                val download = downloads.main?.takeIf { play == null && (acquisition?.text() == null || !acquisition.goesOn) }
                WantedLines(wanted, download?.action, downloads.onWantedAction)
                Div({ classes("as-media-actions") }) {
                    val linked = moment?.takeIf { isVideo }
                    if (play != null) {
                        Button({
                            classes("as-media-play")
                            type(ButtonType.Button)
                            onClick {
                                if (linked == null) playerMediaLinkId.value = play.mediaLinkId else startOver(play.mediaLinkId, linked)
                            }
                        }) {
                            MediaIcon("play-fill")
                            Text(if (linked == null) play.label else "Play from ${linked.formatted()}")
                        }
                    }
                    if (play == null && status.isPlayExpected) ExpectedPlayButton()
                    status.ask?.takeIf { it.isMain && download == null }?.let { AskButton(it) }
                    if (download != null) {
                        Button({
                            classes("as-media-play")
                            type(ButtonType.Button)
                            if (!download.isEnabled) disabled()
                            onClick { download.onClick() }
                        }) {
                            MediaIcon(download.icon)
                            Text(download.label)
                        }
                    }
                    model.isInWatchlist?.let { isInWatchlist ->
                        IconButton(
                            icon = if (isInWatchlist) "bi-bookmark-fill" else "bi-bookmark",
                            label = if (isInWatchlist) "Remove from watchlist" else "Add to watchlist",
                            isActive = isInWatchlist,
                        ) { model.onSetInWatchlist(!isInWatchlist) }
                    }
                    WatchedButton(watchState, onWatchedChange = onWatchedChange)
                    if (personalRating != null) {
                        val value = personalRating.value
                        IconButton(
                            icon = if (value == null) "bi-star" else "bi-star-fill",
                            label = if (value == null) "Rate" else "Change your rating, $value of ${PersonalRating.MAX}",
                            isActive = value != null,
                        ) { isRating = true }
                    }
                    details.extras.trailerId?.let { TrailerLink(it) }
                    MoreMenu(details, model, play, linked != null, requestMenu + downloads.menuItems(shown = download))
                }
                val files = details.response.mediaLinks.filter { it.canPlay() }
                if (isVideo && play != null && files.size > 1) VersionSelect(details, files, play.mediaLinkId, onSelectFile)
            }
        }
    }
}

@Composable
internal fun TrailerLink(id: String) {
    A("https://www.youtube.com/watch?v=${encodeURIComponent(id)}", {
        classes("as-iconbtn")
        attr("target", "_blank")
        attr("rel", "noopener noreferrer")
        tooltip("Watch the trailer on YouTube")
    }) { MediaIcon("film") }
}

/** In place of [MediaHero]. */
@Composable
internal fun MediaHeroSkeleton() {
    Div({
        classes("as-media-page")
        attr("role", "status")
        attr("aria-label", "Loading title")
    }) {
        Section({ classes("as-media-hero", "is-title") }) {
            MediaBackButton()
            Div({ classes("as-media-hero-content") }) {
                Div({ classes("as-media-poster", "as-shimmer") })
                Div({ classes("as-media-heading", "as-media-heading-loading") }) { repeat(4) { Div({ classes("as-skeleton-line") }) } }
            }
        }
        MediaShelfSkeleton()
    }
}

/** The season and number of an episode, and what else is in its file. */
@Composable
private fun EpisodePlace(response: EpisodeResponse) {
    val episode = response.episode
    P({ classes("as-media-subtitle") }) {
        LinkedText("/media/${episode.seasonId}") {
            Text(if (episode.seasonNumber == 0) "Specials" else "Season ${episode.seasonNumber}")
        }
        Text(" · Episode ${episode.number}")
    }
    val others = response.otherFileEpisodes
    if (others.isEmpty()) return
    P({ classes("as-media-subtitle") }) {
        Text("In the same file: ")
        others.forEachIndexed { index, other ->
            if (index > 0) Text(", ")
            LinkedText("/media/${other.id}") { Text("Episode ${other.number} · ${other.name}") }
        }
    }
}

@Composable
private fun ResumeLine(play: PlayModel) {
    val progress = play.progress ?: return
    val remaining = play.remaining ?: return
    Div({ classes("as-media-resume") }) {
        Progress({
            attr("max", "1")
            attr("value", progress.toString())
            attr("aria-label", "Playback progress")
        })
        Span { Text("${remaining.asFriendlyString().ifBlank { "Less than a minute" }} left") }
        Span { EndTime(remaining) }
    }
}

@Composable
private fun VersionSelect(
    details: MediaDetails,
    files: List<MediaLink>,
    selectedId: MediaLinkId,
    onSelect: (MediaLinkId) -> Unit,
) {
    Label(null, { classes("as-media-version") }) {
        Span { Text("Version") }
        Select({
            classes("form-select")
            onChange { onSelect(MediaLinkId(it.value!!)) }
        }) {
            val editions = files.groupBy(MediaLink::edition)
            editions.forEach { (edition, versions) ->
                val choices = @Composable {
                    versions.forEach { file ->
                        Option(file.id.value, { if (file.id == selectedId) selected() }) {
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

@Composable
internal fun MediaBackButton() {
    val router = Router.current
    Button({
        classes("as-media-back")
        type(ButtonType.Button)
        attr("aria-label", "Back")
        onClick { goBack(router) }
    }) { MediaIcon("chevron-left") }
}

/** Everything that isn't done often: playing in another way, lists, sharing, and last what only managers can do. */
@Composable
private fun MoreMenu(
    details: MediaDetails,
    model: MediaScreenModel.Loaded,
    play: PlayModel?,
    /** The button of the page starts somewhere else than [play]. */
    hasOtherPlay: Boolean,
    downloads: List<ContextMenuItem>,
) {
    val router = Router.current
    val toaster = LocalToaster.current
    val onPlayTogether = play?.let { togetherAction(PlayOffer(it.mediaLinkId)) }
    val playing = listOfNotNull(
        play?.takeIf { hasOtherPlay }?.let {
            ContextMenuItem.action(it.label, icon = "bi-play") { playerMediaLinkId.value = it.mediaLinkId }
        },
        play?.takeIf { it.progress != null }?.let {
            ContextMenuItem.action("Start over", icon = "bi-arrow-counterclockwise") { startOver(it.mediaLinkId) }
        },
        model.onPlayRandomEpisode?.let { ContextMenuItem.action("Play a random episode", icon = "bi-dice-5", onClick = it) },
        model.onShuffle?.let { ContextMenuItem.action("Shuffle episodes", icon = "bi-shuffle", onClick = it) },
        onPlayTogether?.let { ContextMenuItem.action("Play on another device or together", icon = "bi-display", onClick = it) },
    )
    val lists = listOfNotNull(
        model.onMarkPreviousWatched?.let {
            ContextMenuItem.action("Mark earlier episodes as watched", icon = "bi-check-all", onClick = it)
        },
        ContextMenuItem.action("Add to playlist", icon = PLAYLIST_ICON, onClick = model.onAddToPlaylist),
        model.onAddToCollection?.let { ContextMenuItem.action("Add to collection", icon = COLLECTION_ICON, onClick = it) },
        model.follow?.let { follow ->
            ContextMenuItem.action(
                label = if (follow.isFollowing) "Stop following" else "Follow new episodes",
                icon = if (follow.isFollowing) "bi-bell-slash" else "bi-bell",
            ) { follow.onSetFollowing(!follow.isFollowing) }
        },
    )
    val sharing = listOfNotNull(
        model.shareUrl?.let { url -> ContextMenuItem.action("Share", icon = "bi-share") { shareLink(details.title, url, toaster) } },
        findAppLink("/media/${details.item.mediaId}${window.location.search}")?.takeIf { hasTouchScreen() }?.let {
            ContextMenuItem.link("Open in the app", it, icon = "bi-phone", opensNewTab = false)
        },
        ContextMenuItem.action("Report a problem", icon = "bi-flag", onClick = model.onReportProblem),
    )
    val managing = if (model.menuOptions.isEmpty()) {
        emptyList()
    } else {
        val file = play?.mediaLinkId?.takeIf { details.response is MovieResponse || details.response is EpisodeResponse }
        val title = ManagedTitle(details.item.mediaId, details.item.mediaType, details.title)
        model.management.menuItems(title) + listOfNotNull(
            file?.let { ContextMenuItem.action("Fix match", icon = "bi-search") { router.navigate(fileAddress(it.toString())) } },
        ) + model.menuOptions.map { ContextMenuItem.action(it.label, icon = it.icon?.bootstrapIcon, onClick = it.onClick) }
    }
    OverflowMenu(listOf(playing, lists, sharing, downloads, managing))
}

private val MenuOptionIcon.bootstrapIcon: String
    get() = when (this) {
        MenuOptionIcon.SUBTITLES -> "bi-badge-cc"
        MenuOptionIcon.REFRESH -> "bi-arrow-repeat"
        MenuOptionIcon.PREVIEW -> "bi-images"
        MenuOptionIcon.VERSIONS -> "bi-file-earmark-play"
        MenuOptionIcon.EPISODE_ORDER -> "bi-list-ol"
    }

/** Only phones and tablets have the app. */
private fun hasTouchScreen(): Boolean = window.matchMedia("(pointer: coarse)").matches

/** When [duration] is over if it starts now. */
@Composable
internal fun EndTime(duration: Duration) {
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
private fun GenreLink(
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
internal fun MediaRatings(
    details: MediaDetails,
    personalRating: Int?,
) {
    Ul({
        classes("as-media-ratings")
        attr("aria-label", "Ratings")
    }) {
        if (personalRating != null) {
            Li {
                Span({ classes("as-media-muted") }) { Text("Your rating") }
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
    val url = client.images.buildImageUrl(type, id, width) + if (version > 0L) "&t=$version" else ""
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
                if (type == "backdrop") attr("fetchpriority", "high") else attr("loading", "lazy")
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
