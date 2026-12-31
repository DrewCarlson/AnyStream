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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.client.api.ReleaseFileChoiceException
import anystream.models.DownloadProtocol
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FoundRelease
import anystream.models.api.PresentFileInfo
import anystream.models.api.RELEASE_SEARCH_LENGTH_MAX
import anystream.models.api.RefusedRelease
import anystream.models.api.ReleaseFileChoice
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvider
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Clock

/** What is left of the results. Null shows everything. */
data class ReleaseFilter(
    val text: String = "",
    val quality: String? = null,
    val siteId: ReleaseProviderId? = null,
    val protocol: DownloadProtocol? = null,
) {
    val isActive: Boolean get() = this != ReleaseFilter()
}

/** What was entered and found, kept while something else is shown. */
@Stable
class ManualSearchSession {
    internal var text by mutableStateOf("")
    internal var category by mutableStateOf<SearchCategory?>(null)

    /** Those that aren't searched, so that new ones are. */
    internal var excluded by mutableStateOf(emptySet<ReleaseProviderId>())
    internal var filter by mutableStateOf(ReleaseFilter())

    /** Null for the usual one. */
    internal var order by mutableStateOf<ReleaseOrder?>(null)

    /** The releases that were downloaded from here. */
    internal var added by mutableStateOf(emptySet<String>())
    internal var fileChoice by mutableStateOf<ReleaseFileChoiceModel?>(null)
    internal val search = ReleaseSearch()

    /** Waits for the person, and is cancelled when no file is chosen. */
    internal suspend fun chooseFile(
        release: ReleaseModel,
        choice: ReleaseFileChoice,
    ): String {
        val chosen = CompletableDeferred<String?>()
        val question = choice.toModel(release.name, release.links, { chosen.complete(it) }) { chosen.complete(null) }
        fileChoice = question
        try {
            return chosen.await() ?: throw CancellationException("No file was chosen")
        } finally {
            if (fileChoice === question) fileChoice = null
        }
    }
}

data class ManualSearchProps(
    val session: ManualSearchSession,
)

class ManualSearchModel(
    val text: String,
    val onTextChange: (String) -> Unit,
    val category: SearchCategory?,
    /** That at least one of the sites has. */
    val categories: List<SearchCategory>,
    val onCategoryChange: (SearchCategory?) -> Unit,
    /** Null while loading. */
    val sites: List<ManualSearchSite>?,
    val haveSitesFailed: Boolean,
    val onRetrySites: () -> Unit,
    val canSearch: Boolean,
    val onSearch: () -> Unit,
    /** Null before the first search. */
    val results: ManualSearchResults?,
    /**
     * Fails with an [AcquisitionsException] that has [AcquisitionProblem.RELEASE_REFUSED] when something speaks against the release
     * for its target, or when it would replace a file that the server keeps by itself. Waits while [fileChoice] is shown, and ends
     * with a [CancellationException] when that is dismissed.
     *
     * @param target what the release is for, null for a download without a title.
     * @param replacedFiles what the person was shown and wants to replace.
     * @param confirmed that failure, once the person has seen it and wants the release anyway.
     */
    val download: suspend (
        ReleaseModel,
        target: AcquisitionTarget?,
        replacedFiles: List<PresentFileInfo>,
        confirmed: RefusedModel?,
    ) -> AcquisitionInfo,
    /** Asked by [download], in front of everything else. */
    val fileChoice: ReleaseFileChoiceModel? = null,
)

/** Why the server doesn't download a release for a title without a question. */
class RefusedModel internal constructor(
    private val refused: RefusedRelease?,
) {
    /** Null for older servers. */
    val release: ReleaseModel? = refused?.release?.toModel(files = refused.files)
    val action: ReleaseAction? = if (release == null) ReleaseAction.DOWNLOAD_ANYWAY else release.action

    internal fun toBody(
        releaseId: String,
        target: AcquisitionTarget?,
        replacedFiles: List<PresentFileInfo>,
    ): DownloadReleaseBody {
        val body = refused?.release?.toBody(refused.files, target) ?: DownloadReleaseBody(releaseId, ignoresRefusals = true)
        // What the question said about a file is newer.
        val files = (body.replacedFiles + replacedFiles).distinctBy { it.id }
        return DownloadReleaseBody(releaseId, body.target ?: target, body.ignoresRefusals, replacedFiles = files)
    }
}

/** Null when it has failed for another reason. */
fun AcquisitionsException.toRefusedModel(): RefusedModel? = RefusedModel(refused).takeIf { problem == AcquisitionProblem.RELEASE_REFUSED }

class ManualSearchSite(
    val id: ReleaseProviderId,
    val name: String,
    val isChosen: Boolean,
    /** Whether it isn't asked for a while after a problem. */
    val isPaused: Boolean,
    val onChange: (Boolean) -> Unit,
)

class ManualSearchResults(
    /** What was searched. */
    val text: String,
    val status: SearchStatus,
    /** Sorted, and only those that match the filter. */
    val releases: List<ReleaseModel>,
    val totalCount: Int,
    val empty: EmptyReleases?,
    val sorting: ReleaseSorting,
    val filter: ReleaseFilter,
    val onFilterChange: (ReleaseFilter) -> Unit,
    /** To choose from, empty when there is no choice. */
    val qualities: List<String>,
    val sites: List<Pair<ReleaseProviderId, String>>,
    val protocols: List<DownloadProtocol>,
)

/** Searches the sites for any text. */
@SingleIn(AppScope::class)
@Inject
class ManualSearchPresenter(
    private val client: AnyStreamClient,
) : Presenter<ManualSearchProps, ManualSearchModel> {
    @Composable
    override fun model(props: ManualSearchProps): ManualSearchModel {
        val session = props.session
        val search = session.search
        var sites by remember { mutableStateOf<List<SearchableProvider>?>(null) }
        var hasFailed by remember { mutableStateOf(false) }
        var loads by remember { mutableIntStateOf(0) }
        LaunchedEffect(loads) {
            hasFailed = false
            try {
                sites = client.acquisitions.getSearchableProviders().filter { it.hasTextSearch }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
        }
        search.Run(client)

        val all = sites.orEmpty()
        val canSearch = session.text.isNotBlank() && all.any { it.id !in session.excluded }
        val now = Clock.System.now()
        return ManualSearchModel(
            text = session.text,
            onTextChange = { session.text = it.take(RELEASE_SEARCH_LENGTH_MAX) },
            category = session.category,
            categories = SearchCategory.entries.filter { category -> all.any { category.name in it.categories } },
            onCategoryChange = { session.category = it },
            sites = sites?.map { site ->
                ManualSearchSite(
                    id = site.id,
                    name = site.name,
                    isChosen = site.id !in session.excluded,
                    isPaused = site.pausedUntil?.let { it > now } == true,
                    onChange = { isOn -> session.excluded = if (isOn) session.excluded - site.id else session.excluded + site.id },
                )
            },
            haveSitesFailed = hasFailed,
            onRetrySites = { loads += 1 },
            canSearch = canSearch,
            onSearch = {
                // Enter can follow the last letter so quickly that this model doesn't know it.
                val entered = session.text.trim()
                val asked = all.filter { it.id !in session.excluded }
                if (entered.isNotEmpty() && asked.isNotEmpty()) {
                    session.filter = ReleaseFilter()
                    val ids = if (asked.size == all.size) emptySet() else asked.map { it.id }.toSet()
                    search.start(SearchReleasesBody(text = entered, category = session.category, providerIds = ids))
                }
            },
            results = search.request?.let { results(session, it.body.text.orEmpty()) },
            download = { release, target, replacedFiles, confirmed ->
                val id = search.info?.id ?: throw AcquisitionsException(AcquisitionProblem.SEARCH_NOT_FOUND)
                val body = confirmed?.toBody(release.id, target, replacedFiles)
                    ?: DownloadReleaseBody(release.id, target, replacedFiles = replacedFiles)
                val acquisition = try {
                    client.acquisitions.downloadRelease(id, body)
                } catch (e: ReleaseFileChoiceException) {
                    client.acquisitions.downloadRelease(id, body.withFile(session.chooseFile(release, e.choice)))
                }
                session.added += release.id
                acquisition
            },
            fileChoice = session.fileChoice,
        )
    }

    private fun results(
        session: ManualSearchSession,
        text: String,
    ): ManualSearchResults {
        val search = session.search
        val releases = search.info?.releases.orEmpty()
        val filter = session.filter
        // Nobody knows the best one without a title.
        val order = session.order ?: ReleaseOrder(if (releases.hasPopularity) ReleaseSort.SEEDERS else ReleaseSort.AGE)
        val shown = releases.filter { it.matches(filter) }.sortedBy(order)
        val locations = releases.flatMap { it.locations }.distinctBy { it.providerId }
        return ManualSearchResults(
            text = text,
            status = search.toStatus(),
            releases = shown.map { it.toModel(isAdded = it.id in session.added) },
            totalCount = releases.size,
            empty = search.toEmpty().takeIf { releases.isEmpty() },
            sorting = sortingOf(releases, order, hasBest = false) { session.order = it },
            filter = filter,
            onFilterChange = { session.filter = it },
            qualities = releases
                .map { it.resolution }
                .distinct()
                .sortedByDescending { it.removeSuffix("p").toIntOrNull() ?: 0 }
                .takeIf { it.size > 1 }
                .orEmpty(),
            sites = locations.map { it.providerId to it.providerName }.takeIf { it.size > 1 }.orEmpty(),
            protocols = releases
                .mapNotNull { it.protocol }
                .distinct()
                .takeIf { it.size > 1 }
                .orEmpty(),
        )
    }
}

/** Of [ReleaseFilter.quality] for releases that don't say it. */
const val OTHER_QUALITY = "Other"

private val FoundRelease.resolution: String
    get() = quality?.substringBefore(' ')?.takeIf { it.endsWith('p') } ?: OTHER_QUALITY

private fun FoundRelease.matches(filter: ReleaseFilter): Boolean {
    val words = filter.text.split(' ').filter { it.isNotEmpty() }
    return words.all { title.contains(it, ignoreCase = true) } &&
        (filter.quality == null || resolution == filter.quality) &&
        (filter.siteId == null || locations.any { it.providerId == filter.siteId }) &&
        (filter.protocol == null || protocol == filter.protocol)
}
