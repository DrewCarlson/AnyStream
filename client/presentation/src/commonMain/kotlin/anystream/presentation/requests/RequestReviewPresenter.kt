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
package anystream.presentation.requests

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.QualityProfileId
import anystream.models.WantedState
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.QualityProfileInfo
import anystream.models.api.RequestReview
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsResult
import anystream.models.api.WantedStatus
import anystream.presentation.core.Presenter
import anystream.presentation.downloads.formatBytes
import anystream.presentation.releases.VersionChoice
import anystream.presentation.server.availabilityText
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

internal const val APPROVAL_FAILED = "Couldn't approve the request. Try again."

data class RequestReviewProps(
    val item: RequestToReview,
    val onClose: () -> Unit,
    /** At least one request of it was approved, the result has the others. */
    val onApproved: (RequestsResult) -> Unit,
    val onChooseRelease: (LibraryId?, QualityProfileId?) -> Unit,
    /** Somebody else was faster, so the list of requests is outdated. */
    val onOutdated: () -> Unit = {},
)

/** What the approval of a request means, with a choice of the library and the quality. */
@SingleIn(AppScope::class)
@Inject
class RequestReviewPresenter(
    private val client: AnyStreamClient,
) : Presenter<RequestReviewProps, RequestReviewModel> {
    @Composable
    override fun model(props: RequestReviewProps): RequestReviewModel {
        val scope = rememberCoroutineScope()
        val item = props.item
        var review by remember { mutableStateOf<RequestReview?>(null) }
        var usualLibraryId by remember { mutableStateOf<LibraryId?>(null) }
        var libraryId by remember { mutableStateOf<LibraryId?>(null) }
        var profileId by remember { mutableStateOf<QualityProfileId?>(null) }
        var loads by remember { mutableIntStateOf(0) }
        var isLoading by remember { mutableStateOf(true) }
        var hasFailed by remember { mutableStateOf(false) }
        var isBusy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(libraryId, profileId, loads) {
            isLoading = true
            hasFailed = false
            error = null
            try {
                val loaded = client.requests.getReview(item.request.id, libraryId, profileId)
                if (review == null) usualLibraryId = loaded.libraryId
                review = loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.reviewExplanation("Couldn't load what this request needs.")
                hasFailed = true
                if (e.isAlreadyDecided) props.onOutdated()
            }
            isLoading = false
        }
        val loaded = review
        val canChooseQuality = loaded?.canChooseQuality == true
        val profiles by produceState(emptyList<QualityProfileInfo>(), canChooseQuality) {
            if (canChooseQuality) value = attempt { client.acquisitions.getQualityProfiles() }.orEmpty()
        }
        val shownLibraryId = libraryId ?: loaded?.libraryId
        val shownProfileId = profileId ?: loaded?.qualityProfileId
        val request = (loaded?.request ?: item).request
        val canSomebodyUseIt = loaded?.canBeUsed(shownLibraryId) == true
        val isReleasedLater = loaded != null && loaded.missingCount == 0 && (loaded.upcomingCount > 0 || request.availableAt != null)

        fun approve() {
            if (isBusy) return
            isBusy = true
            error = null
            scope.startToFinish {
                try {
                    val result = client.requests.approve(ApproveRequestsBody(item.ids, libraryId, profileId))
                    if (item.ids.any { it !in result.failures }) {
                        props.onApproved(result)
                    } else {
                        error = result.failures.values
                            .first()
                            .reviewText(item.requesters, APPROVAL_FAILED)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.reviewExplanation(APPROVAL_FAILED)
                    if (e.isAlreadyDecided) props.onOutdated()
                } finally {
                    isBusy = false
                }
            }
        }
        return RequestReviewModel(
            item = item,
            summary = loaded?.summary,
            hasLittleSpace = loaded?.hasLittleSpace == true,
            release = if (isReleasedLater) {
                WantedStatus(WantedState.NOT_RELEASED, availableAt = request.availableAt).availabilityText(kind = request.mediaKind)
            } else {
                null
            },
            library = shownLibraryId?.let { shown ->
                VersionChoice(loaded?.libraries.orEmpty().map { it.library.id to it.library.name }, shown) { libraryId = it }
            },
            quality = shownProfileId?.takeIf { canChooseQuality && profiles.isNotEmpty() }?.let { shown ->
                VersionChoice(profiles.map { it.id to it.name }, shown) { profileId = it }
            },
            notes = loaded?.notes(shownLibraryId, isUsualLibrary = shownLibraryId == usualLibraryId).orEmpty(),
            confirmLabel = if (isReleasedLater) "Download when available" else "Find automatically",
            canApprove = canSomebodyUseIt && !isLoading && !hasFailed && !isBusy,
            isBusy = isBusy,
            error = error,
            isLoading = isLoading,
            onRetry = if (hasFailed) ({ loads += 1 }) else null,
            onApprove = ::approve,
            onChooseRelease = { props.onChooseRelease(libraryId, profileId) },
            onClose = props.onClose,
        )
    }
}

/** Whether at least one of those who asked can use the library. */
private fun RequestReview.canBeUsed(libraryId: LibraryId?): Boolean {
    val without = libraries
        .find { it.library.id == libraryId }
        ?.withoutAccess
        .orEmpty()
        .map { it.id }
    return request.requesters.isEmpty() || request.requesters.any { it.id !in without }
}

private val RequestReview.hasLittleSpace: Boolean get() = freeBytes?.let { missingBytes > 0 && it < missingBytes } == true

private val RequestReview.summary: String?
    get() = listOfNotNull(
        when {
            request.request.mediaKind == MediaKind.MOVIE -> null
            missingCount > 0 -> episodes(missingCount)
            upcomingCount > 0 -> notAired(upcomingCount)
            else -> null
        },
        missingBytes.takeIf { it > 0 }?.let { "about ${formatBytes(it)}" },
        freeBytes?.let { "${formatBytes(it)} free" },
    ).joinToString(" · ").replaceFirstChar(Char::uppercase).ifEmpty { null }

private fun RequestReview.notes(
    libraryId: LibraryId?,
    isUsualLibrary: Boolean,
): List<String> {
    val library = libraries.find { it.library.id == libraryId }
    val isMovie = request.request.mediaKind == MediaKind.MOVIE
    return listOfNotNull(
        // The server takes the library where the title is.
        library?.takeIf { isUsualLibrary && request.request.hereCount > 0 }?.let { "Already in ${it.library.name}" },
        "Monitored already".takeIf { request.status?.isMonitored == true },
        if (isMovie && goneCount > 0) "The deleted movie comes back" else deletedText(goneCount),
        library?.withoutAccess?.takeIf { it.isNotEmpty() }?.let { users ->
            val stays = if (users.size == 1) "That request stays open." else "Those requests stay open."
            "${users.names()} can't use this library. $stays"
        },
    )
}

/** Not only because of a request. */
private val WantedStatus.isMonitored: Boolean
    get() = !isRequested && state != null && state != WantedState.NOT_MONITORED && state != WantedState.MANAGED_ELSEWHERE
