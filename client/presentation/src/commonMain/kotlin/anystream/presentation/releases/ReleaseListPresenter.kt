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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.client.api.RequestsException
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FoundRelease
import anystream.models.api.PresentFileInfo
import anystream.models.api.RefusedRelease
import anystream.models.api.SearchReleasesBody
import anystream.presentation.core.Presenter
import anystream.presentation.requests.ALREADY_DECIDED
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.text
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class ReleaseListProps(
    /** Of the server. Null as long as it isn't decided. */
    val target: AcquisitionTarget?,
    val onAdded: (AcquisitionInfo) -> Unit,
    /** The requests that a release is chosen for. */
    val requestIds: Set<Int> = emptySet(),
    /** Somebody has decided about all of them in the meantime. */
    val onAlreadyDecided: () -> Unit = {},
)

class ReleaseListModel(
    val status: SearchStatus,
    /** What counts for all of them. */
    val notices: List<String>,
    /** Null when there is nothing to sort. */
    val sorting: ReleaseSorting?,
    val suitable: List<ReleaseModel>,
    val unsuitable: List<ReleaseModel>,
    /** In place of releases, once the search is over. */
    val empty: EmptyReleases?,
    /** Why the last download wasn't added. */
    val error: String?,
    /** The server has to know the library first. */
    val needsLibrary: Boolean,
    val onSearchAgain: () -> Unit,
    /**
     * @param episodeOrder of [ReleaseModel.episodeChoices], when there are any.
     * @param replacesKept see [ReleaseModel.keptFiles].
     */
    val onDownload: (ReleaseModel, episodeOrder: String?, replacesKept: Boolean) -> Unit,
) {
    /** The first one that suits, as long as they are sorted by that. */
    val best: ReleaseModel? = suitable.firstOrNull().takeIf { sorting == null || sorting.order.sort == ReleaseSort.BEST }

    fun find(id: String): ReleaseModel? = (suitable + unsuitable).find { it.id == id }
}

class EmptyReleases(
    val title: String,
    val text: String?,
    val isFailure: Boolean = false,
    /** Whether a site has to be turned on first. */
    val needsSites: Boolean = false,
)

/** The releases for a movie, show, season or episode. */
@SingleIn(AppScope::class)
@Inject
class ReleaseListPresenter(
    private val client: AnyStreamClient,
) : Presenter<ReleaseListProps, ReleaseListModel> {
    @Composable
    override fun model(props: ReleaseListProps): ReleaseListModel {
        val search = remember { ReleaseSearch() }
        val downloads = rememberReleaseDownloads(client, props.onAdded, props.onAlreadyDecided)
        LaunchedEffect(props.target) {
            downloads.error = null
            downloads.forgetRefused()
            props.target?.let { search.start(SearchReleasesBody(target = it)) }
        }
        search.Run(client)
        var order by remember { mutableStateOf(ReleaseOrder(ReleaseSort.BEST)) }
        val info = search.info
        val hasChoices = info?.releases.orEmpty().any { it.episodeChoices.isNotEmpty() }
        val showId = info?.target?.metadataId.takeIf { hasChoices }
        val orderNames by produceState(emptyMap<String, String>(), showId) {
            if (showId != null) value = client.findOrderNames(showId)
        }
        val found = info?.releases.orEmpty()
        val releases = found.sortedBy(order).map { downloads.toModel(it, orderNames, info?.files) }
        val problem = (search.failure as? AcquisitionsException)?.problem
        return ReleaseListModel(
            status = search.toStatus(),
            notices = info?.findNotices().orEmpty(),
            sorting = sortingOf(found, order, hasBest = true) { order = it }.takeIf { found.size > 1 },
            suitable = releases.filter { it.isSuitable },
            unsuitable = releases.filterNot { it.isSuitable }.sortedBy { it.distance },
            empty = search.toEmpty().takeIf { releases.isEmpty() },
            error = downloads.error,
            needsLibrary = problem == AcquisitionProblem.LIBRARY_REQUIRED,
            onSearchAgain = {
                downloads.error = null
                downloads.forgetRefused()
                search.repeat()
            },
            onDownload = { model, episodeOrder, replacesKept ->
                if (info != null) {
                    val target = info.target ?: props.target
                    downloads.add(info.id, model.release.toBody(info.files, target, episodeOrder, props.requestIds, replacesKept))
                }
            },
        )
    }
}

/** How far it is from what was searched. Sites also find things that only have a similar name, they are the least interesting. */
private val ReleaseModel.distance: Int
    get() {
        val reasons = release.refusals.map { it.reason }
        return when {
            RefusalReason.OTHER_TITLE in reasons || RefusalReason.OTHER_YEAR in reasons -> 2
            RefusalReason.OTHER_EPISODE in reasons -> 1
            else -> 0
        }
    }

/** Of the ways to count the episodes of a show. */
private suspend fun AnyStreamClient.findOrderNames(id: MetadataId): Map<String, String> =
    try {
        mediaEdit.findEpisodeOrders(id).options.associate { it.id to it.name }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        emptyMap()
    }

/** Null while there is still hope. */
internal fun ReleaseSearch.toEmpty(): EmptyReleases? {
    val info = info
    val failure = failure
    return when {
        failure != null -> {
            EmptyReleases("Couldn't search for releases", failure.acquisitionExplanation(), isFailure = true)
        }

        info == null || info.isRunning -> {
            null
        }

        info.hasNoSites -> {
            EmptyReleases("No sites are turned on", "Releases are searched on sites that you choose.", needsSites = true)
        }

        info.haveAllFailed -> {
            EmptyReleases("None of the sites could be searched", null, isFailure = true)
        }

        else -> {
            EmptyReleases("No releases found", "It may not be out yet, or have another name on the sites.")
        }
    }
}

/** Sends releases to the download clients, one after the other. */
internal class ReleaseDownloads(
    private val start: (suspend () -> Unit) -> Unit,
    private val client: AnyStreamClient,
    private val onAdded: (AcquisitionInfo) -> Unit,
    private val onAlreadyDecided: () -> Unit,
) {
    private var adding by mutableStateOf<String?>(null)
    private var added by mutableStateOf(emptySet<String>())

    /** Something has changed since the search, or only counts for the chosen episodes. The person has to see it. */
    private var refused by mutableStateOf(emptyMap<String, RefusedRelease>())
    var error by mutableStateOf<String?>(null)

    fun toModel(
        release: FoundRelease,
        orderNames: Map<String, String>,
        files: List<PresentFileInfo>?,
    ): ReleaseModel {
        val change = refused[release.id]
        val isAdding = release.id == adding
        return (change?.release ?: release).toModel(isAdding, release.id in added, orderNames, change?.files ?: files)
    }

    /** Of a new search. */
    fun forgetRefused() {
        refused = emptyMap()
    }

    fun add(
        searchId: ReleaseSearchId,
        body: DownloadReleaseBody,
    ) {
        if (adding != null) return
        adding = body.releaseId
        error = null
        start {
            try {
                val acquisition = client.acquisitions.downloadRelease(searchId, body)
                added += body.releaseId
                onAdded(acquisition)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val change = (e as? AcquisitionsException)?.refused
                if (change != null) refused += body.releaseId to change
                error = when {
                    change?.release?.canDownload == true -> "Something has changed since the search. Check the details of the release."
                    e is RequestsException -> ALREADY_DECIDED
                    else -> e.releaseExplanation()
                }
                if (e is RequestsException) onAlreadyDecided()
            } finally {
                adding = null
            }
        }
    }
}

@Composable
internal fun rememberReleaseDownloads(
    client: AnyStreamClient,
    onAdd: (AcquisitionInfo) -> Unit,
    onRefuse: () -> Unit = {},
): ReleaseDownloads {
    val scope = rememberCoroutineScope()
    val currentOnAdd by rememberUpdatedState(onAdd)
    val currentOnRefuse by rememberUpdatedState(onRefuse)
    return remember(client) {
        ReleaseDownloads({ scope.startToFinish(it) }, client, { currentOnAdd(it) }, { currentOnRefuse() })
    }
}

/** Why a release couldn't be downloaded. */
fun Throwable.releaseExplanation(): String {
    val error = this as? AcquisitionsException
    val site = error?.providerProblem?.takeIf { error.problem == AcquisitionProblem.RELEASE_NOT_LOADED } ?: return acquisitionExplanation()
    return "${site.text}. Try another release."
}
