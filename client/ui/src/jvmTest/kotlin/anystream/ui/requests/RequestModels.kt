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
package anystream.ui.requests

import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Refusal
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.FoundRelease
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.RequestToReview
import anystream.presentation.media.toDetails
import anystream.presentation.policies.ReleaseScoreModel
import anystream.presentation.policies.ReleaseScorePartModel
import anystream.presentation.releases.EmptyReleases
import anystream.presentation.releases.EpisodeChoiceModel
import anystream.presentation.releases.NewTitle
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseFileChoiceModel
import anystream.presentation.releases.ReleaseLink
import anystream.presentation.releases.ReleaseListModel
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.releases.ReleaseOrder
import anystream.presentation.releases.ReleaseSort
import anystream.presentation.releases.ReleaseSorting
import anystream.presentation.releases.SearchStatus
import anystream.presentation.releases.VersionChoice
import anystream.presentation.requests.ApproveAllModel
import anystream.presentation.requests.AskModel
import anystream.presentation.requests.DenialModel
import anystream.presentation.requests.NewSeason
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestChoice
import anystream.presentation.requests.RequestFormModel
import anystream.presentation.requests.RequestItem
import anystream.presentation.requests.RequestReleasesModel
import anystream.presentation.requests.RequestReviewModel
import anystream.presentation.requests.RequestRow
import anystream.presentation.requests.RequestedSeasonModel
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.TitleProgress
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.requests.TitleStep
import anystream.presentation.requests.status
import anystream.ui.movie
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val asked = Clock.System.now() - 1.days
private val anna = UserPublic(UserId("anna"), "anna", "Anna")
private val ben = UserPublic(UserId("ben"), "ben", "Ben")

internal fun request(
    id: Int,
    title: String,
    progress: RequestProgress,
    kind: MediaKind = MediaKind.MOVIE,
    season: Int? = null,
    fraction: Float? = null,
    due: Int = 0,
    here: Int = 0,
    answer: String? = null,
) = MediaRequest(
    id = id,
    remoteId = "tmdb:$id",
    mediaKind = kind,
    title = title,
    year = 2021,
    season = season,
    progress = progress,
    fraction = fraction,
    secondsLeft = fraction?.let { 720 },
    dueCount = due,
    hereCount = here,
    answer = answer,
    createdAt = asked,
)

internal val dune = request(1, "Dune", RequestProgress.DOWNLOADING, fraction = .43f)
internal val bear = request(2, "The Bear", RequestProgress.NOT_FOUND_YET, MediaKind.TV, season = 5, due = 10, here = 9)
private val denied =
    request(3, "A Rather Long Title for a Movie That Nobody Knows", RequestProgress.DENIED, answer = "Too long for our disk")

internal val ownRequests = RequestsScreenModel(
    requests = listOf(
        RequestItem(dune, dune.status(), isNew = true, onWithdraw = {}),
        RequestItem(bear, bear.status(), onWithdraw = {}),
        RequestItem(denied, denied.status(), onRequestAgain = {}),
    ),
)

private val openButtons = listOf(RequestAction.APPROVE, RequestAction.CHOOSE_RELEASE, RequestAction.DENY)

internal fun openRow(
    request: MediaRequest,
    requesters: List<UserPublic> = listOf(anna),
    onAction: (RequestAction) -> Unit = {},
) = RequestRow(
    item = RequestToReview(setOf(request.id), request, requesters = requesters),
    buttons = openButtons,
    menu = listOf(RequestAction.OPTIONS),
    onAction = onAction,
)

internal val requestsToReview = RequestsToReviewModel(
    requests = listOf(
        openRow(request(1, "Dune", RequestProgress.WAITING_FOR_APPROVAL)),
        openRow(request(2, "The Bear", RequestProgress.WAITING_FOR_APPROVAL, MediaKind.TV), listOf(anna, ben, ben))
            .copy(issue = "12 releases found, none suitable. Most are too large.", earlier = "Denied on March 3: Too long"),
        openRow(request(3, "Alien", RequestProgress.WAITING_FOR_APPROVAL)).copy(isBusy = true),
        openRow(dune.copyWith(id = 4)).copy(
            status = dune.status(),
            buttons = listOf(RequestAction.SHOW_DOWNLOAD),
            menu = listOf(RequestAction.STOP_LOOKING),
        ),
    ),
    approveAll = ApproveAllModel(12, "3 of them were deleted earlier."),
    waiting = ApproveAllModel(12, "3 of them were deleted earlier."),
)

private fun MediaRequest.copyWith(id: Int) = request(id, title, checkNotNull(progress), mediaKind, season, fraction)

internal val review = RequestReviewModel(
    item = openRow(bear, listOf(anna, ben, ben)).item,
    summary = "10 episodes · about 32 GB · 41 GB free",
    hasLittleSpace = true,
    library = VersionChoice(listOf("Shows", "Kids").map { LibraryId(it) to it }, LibraryId("Shows")) {},
    notes = listOf("4 deleted episodes come back", "Ben can't use this library. His request stays open."),
    canApprove = true,
)

internal val denial = DenialModel("Deny \"Dune\"?", "Anna will see it.")

internal fun release(
    id: String,
    quality: String = "1080p WEB-DL",
    reasons: List<String> = emptyList(),
    choices: List<EpisodeChoiceModel> = emptyList(),
    replacedFiles: List<String> = emptyList(),
    keptFiles: List<String> = emptyList(),
    refusals: List<Refusal> = emptyList(),
) = ReleaseModel(
    id = id,
    name = "The.Bear.S05.$id.1080p.WEB-DL.H264-GROUP",
    quality = quality,
    part = "Season 5",
    keptFiles = keptFiles,
    replacedFiles = replacedFiles,
    details = listOf("12.4 GB", "87 seeders", "English", "Example"),
    reasons = reasons,
    action = when {
        reasons.isNotEmpty() -> ReleaseAction.DOWNLOAD_ANYWAY
        replacedFiles.isNotEmpty() -> ReleaseAction.REPLACE
        else -> ReleaseAction.DOWNLOAD
    },
    note = "Replaces 2 files",
    warning = null,
    episodeChoices = choices,
    facts = listOf("Size" to "12.4 GB", "Published" to "2 days ago"),
    links = listOf(ReleaseLink("Example", "https://example.org/1")),
    release = FoundRelease(id, id, DownloadProtocol.TORRENT, emptyList(), refusals = refusals),
)

internal fun releaseList(
    best: ReleaseModel? = release("a", "2160p WEB-DL HDR"),
    others: List<ReleaseModel> = listOf(release("b"), release("c", "720p HDTV")),
    unsuitable: List<ReleaseModel> = listOf(release("d", "480p DVD", listOf("The quality isn't wanted", "Too few seeders"))),
    empty: EmptyReleases? = null,
    notices: List<String> = emptyList(),
    order: ReleaseOrder = ReleaseOrder(ReleaseSort.BEST),
    fileChoice: ReleaseFileChoiceModel? = null,
    noneBetterText: String? = null,
    onSort: (ReleaseOrder) -> Unit = {},
    onDownload: (ReleaseModel, String?, Boolean) -> Unit = { _, _, _ -> },
) = ReleaseListModel(
    status = SearchStatus(false, "3 of 4 sites finished", listOf("Other: The site can't be reached")),
    notices = notices,
    sorting = ReleaseSorting(
        order = order,
        options = listOf(ReleaseSort.BEST to "Best match", ReleaseSort.QUALITY to "Quality", ReleaseSort.SIZE to "Size"),
        onChange = onSort,
    ),
    suitable = listOfNotNull(best) + others,
    unsuitable = unsuitable,
    empty = empty,
    error = null,
    needsLibrary = false,
    onSearchAgain = {},
    onDownload = onDownload,
    fileChoice = fileChoice,
    noneBetterText = noneBetterText,
)

/** How a server with policies tells about the same releases. */
internal val scoredReleases: ReleaseListModel
    get() {
        fun scored(
            id: String,
            group: String,
            percent: String,
            explanation: String? = null,
        ) = release(id).let {
            ReleaseModel(
                id = it.id,
                name = it.name,
                quality = it.quality,
                part = it.part,
                details = it.details,
                reasons = it.reasons,
                action = it.action,
                note = it.note,
                warning = null,
                episodeChoices = emptyList(),
                facts = it.facts,
                links = it.links,
                release = it.release,
                group = group,
                labels = listOf("1080p WEB-DL", "French", "H.264", "5.1", "12.4 GB", "87 seeders"),
                sites = "Site of $group",
                score = ReleaseScoreModel(
                    percentText = percent,
                    refused = null,
                    parts = listOf(
                        ReleaseScorePartModel("language", "Language", "French", "30 of 30", 1f),
                        ReleaseScorePartModel("size", "Size", "12.4 GB", "8 of 10", 0.8f),
                    ),
                ),
                explanation = explanation,
            )
        }
        return releaseList(
            best = scored("a", "FOX", "93%", "FOX wins because it has French sound."),
            others = listOf(scored("b", "LYNX", "61%")),
        )
    }

internal val requestedSeasons = (1..3).map {
    RequestedSeasonModel(it, "Season $it", if (it == 1) "added" else "10 missing", isSelected = it == 2)
}

internal val releases = RequestReleasesModel(
    heading = "Releases for The Bear",
    releases = releaseList(),
    seasons = requestedSeasons,
    onFindRest = {},
    hasAdded = true,
)

internal val form = RequestFormModel(
    heading = "Request The Bear",
    choices = listOf(
        RequestChoice(RequestScope.LATEST_SEASON, "Latest season", "Season 5 · 10 episodes", "3 haven't aired yet", isSelected = true),
        RequestChoice(RequestScope.ALL_EPISODES, "All episodes", "5 seasons · 48 episodes · new ones too"),
    ),
    confirmLabel = "Request",
    canSend = true,
)

internal val ask = AskModel("Request", "Request episodes", isMain = true)

internal val newTitle = MovieResponse(movie("new")).let { response ->
    NewTitleScreenModel.Loaded(
        response = response,
        details = response.toDetails().copy(trailerUrl = "https://example.org/trailer"),
        genres = listOf("Science fiction", "Adventure"),
        status = TitleStatusModel(text = "Not in your library", ask = ask),
        seasons = (1..5).map { NewSeason(it, "Season $it", "${2020 + it} · 10 episodes") },
    )
}

internal val downloading = TitleStatusModel(
    text = "Downloading · 43% · 12 min left",
    progress = TitleProgress(TitleStep.DOWNLOADING, "Downloading", .43f, facts = "12 min left"),
    isPlayExpected = true,
    request = dune,
    onWithdraw = {},
)

internal val newTitles = NewTitlesModel(
    titles = listOf(
        NewTitle(MediaKind.MOVIE, "Dune", 2021, null, "tmdb:movie:1", null),
        NewTitle(MediaKind.TV, "Dune: Prophecy", 2024, null, "tmdb:tv:2", null, status = "Waiting for approval"),
    ),
    isSearching = false,
    failure = null,
    onRetry = {},
)

internal val waiting = PlayWhenReadyModel(
    title = "Dune: Prophecy",
    progress = TitleProgress(
        TitleStep.DOWNLOADING,
        "Downloading",
        .43f,
        facts = "Season 2 · Episodes 3–5 · 12 min left",
        note = "2 of 10 episodes are here",
    ),
)
