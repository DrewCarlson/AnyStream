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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.RequestsException
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RequestProblem
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestedSeason
import anystream.presentation.core.Presenter
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.releases.ReleaseListProps
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

private const val NO_TARGET = "Couldn't find out what to search for."

data class RequestReleasesProps(
    val ids: Set<Int>,
    val title: String,
    /** Null for the usual ones. */
    val libraryId: LibraryId? = null,
    val qualityProfileId: QualityProfileId? = null,
    /** Closes the list. */
    val onClose: () -> Unit,
    /** What to say when the list has closed by itself, or null when there is nothing to add. */
    val onFinished: (message: String?) -> Unit = { onClose() },
    /** Somebody else was faster, so the list of requests is outdated. */
    val onOutdated: () -> Unit = {},
    /** Gets why a download wasn't added when the list is closed already. */
    val onLateProblem: (String) -> Unit = {},
    /** Opens the settings of the file names. */
    val onSetUpFileNames: (() -> Unit)? = null,
)

/**
 * The releases for a request, for those who manage downloads. It's only approved once something was chosen, and the list stays
 * open as long as something is missing.
 */
@SingleIn(AppScope::class)
@Inject
class RequestReleasesPresenter(
    private val client: AnyStreamClient,
    private val releaseListPresenter: ReleaseListPresenter,
) : Presenter<RequestReleasesProps, RequestReleasesModel> {
    @Composable
    override fun model(props: RequestReleasesProps): RequestReleasesModel {
        val scope = rememberCoroutineScope()
        var target by remember { mutableStateOf<RequestTarget?>(null) }
        var targetSeason by remember { mutableStateOf<Int?>(null) }
        // The server takes the first season with something missing until one is chosen.
        var chosenSeason by remember { mutableStateOf<Int?>(null) }
        var loads by remember { mutableIntStateOf(0) }
        var addedCount by remember { mutableIntStateOf(0) }
        var failure by remember { mutableStateOf<String?>(null) }
        var needsFileNames by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var isBusy by remember { mutableStateOf(false) }

        LaunchedEffect(props.ids, chosenSeason, props.libraryId, props.qualityProfileId, loads) {
            failure = null
            val hadAdded = addedCount
            val isAgain = target != null && chosenSeason == targetSeason
            try {
                val loaded = client.requests.getTarget(
                    RequestTargetBody(props.ids, chosenSeason, props.libraryId, props.qualityProfileId),
                )
                target = loaded
                targetSeason = chosenSeason ?: loaded.seasons.firstMissing()?.number
                if (hadAdded > 0 && loaded.seasons.none { it.isOpen }) props.onFinished(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The releases that are shown are still right.
                if (hadAdded > 0 && isAgain) return@LaunchedEffect
                failure = e.reviewExplanation(NO_TARGET)
                needsFileNames = e.needsFileNames
                if (e.isAlreadyDecided) props.onOutdated()
            }
        }

        val seasons = target?.seasons.orEmpty()
        val season = chosenSeason ?: targetSeason
        // Nothing of another season can be downloaded by mistake.
        val loaded = target?.takeIf { season == targetSeason }
        val releases = releaseListPresenter.model(
            ReleaseListProps(
                target = loaded?.target,
                requestIds = props.ids,
                onAlreadyDecided = props.onOutdated,
                onLateProblem = props.onLateProblem,
                onAdded = {
                    addedCount += 1
                    if (seasons.isEmpty()) {
                        props.onFinished(DOWNLOAD_ADDED)
                    } else {
                        // Its releases stay until another one is chosen.
                        chosenSeason = season
                        loads += 1
                    }
                },
            ),
        )

        /** Whether the server looks for the rest already, so that there is nothing to approve. */
        suspend fun isLookedFor(): Boolean = attempt { client.requests.getReview(props.ids.first()) }?.request?.isGranted == true

        fun findRest() {
            if (isBusy) return
            isBusy = true
            error = null
            scope.startToFinish {
                try {
                    val body = ApproveRequestsBody(props.ids, props.libraryId, props.qualityProfileId)
                    val problems = client.requests.approve(body).failures
                    if (props.ids.any { it !in problems } ||
                        (problems.values.all { it == RequestProblem.ALREADY_DECIDED } && isLookedFor())
                    ) {
                        props.onFinished(LOOKING_FOR_REST)
                    } else {
                        error = problems.values.first().reviewText(emptyList(), REST_FAILED)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.reviewExplanation(REST_FAILED)
                    if (e.isAlreadyDecided) props.onOutdated()
                } finally {
                    isBusy = false
                }
            }
        }

        return RequestReleasesModel(
            heading = "Releases for ${props.title}",
            releases = releases.takeIf { loaded != null },
            seasons = if (seasons.size < 2) emptyList() else seasons.map { it.toModel(isSelected = it.number == season) },
            onSelectSeason = { chosenSeason = it },
            failure = failure,
            onRetry = { loads += 1 },
            onSetUpFileNames = props.onSetUpFileNames
                ?.takeIf { failure != null && needsFileNames && client.user.hasPermission(Permission.ConfigureSystem) }
                ?.let { open ->
                    {
                        props.onClose()
                        open()
                    }
                },
            error = error,
            isBusy = isBusy,
            onFindRest = ::findRest.takeIf { addedCount > 0 && seasons.any { it.isOpen } },
            hasAdded = addedCount > 0,
            onClose = props.onClose,
        )
    }
}

internal const val DOWNLOAD_ADDED = "Download added. The request is approved as soon as it starts."
internal const val LOOKING_FOR_REST = "The server looks for the rest."
internal const val REST_FAILED = "Couldn't look for the rest. Try again."

internal val Throwable.isAlreadyDecided: Boolean get() = (this as? RequestsException)?.problem == RequestProblem.ALREADY_DECIDED

/** Whether something of it can still be chosen or comes later. */
private val RequestedSeason.isOpen: Boolean get() = missingCount > 0 || upcomingCount > 0

/** What the server searches when nothing is chosen. */
private fun List<RequestedSeason>.firstMissing(): RequestedSeason? = firstOrNull { it.missingCount > 0 } ?: firstOrNull()

private fun RequestedSeason.toModel(isSelected: Boolean) =
    RequestedSeasonModel(
        number = number,
        label = "Season $number",
        text = when {
            missingCount > 0 -> "$missingCount missing"
            loadingCount > 0 -> "added"
            hereCount > 0 -> "in your library"
            else -> "not aired yet"
        },
        isSelected = isSelected,
    )
