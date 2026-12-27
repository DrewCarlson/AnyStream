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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.AcquisitionsException
import anystream.components.CardImage
import anystream.components.DialogError
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.components.LinkedText
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.models.Episode
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.TvSeason
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AddWantedBody
import anystream.models.api.DownloadLibrary
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.server.acquisitionExplanation
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.milliseconds

private val SEARCH_DELAY = 400.milliseconds
private const val MAX_RESULTS = 12

/** A movie or show that a download can be for. */
internal class DownloadTitle(
    val kind: MediaKind,
    val name: String,
    /** Null when the server doesn't have it yet. It's then added by its [remoteId]. */
    val metadataId: MetadataId?,
    val remoteId: String? = null,
    val year: Int? = null,
    val posterUrl: String? = null,
    val hasFiles: Boolean = false,
    /** One with its files, if it's known. */
    val libraryId: LibraryId? = null,
    /** The movie or show, also for a season or an episode. */
    val rootId: MetadataId? = metadataId,
    val wanted: WantedTitleInfo? = null,
    /** Whether it's a season or an episode, so that there is nothing else to choose. */
    val isPart: Boolean = false,
) {
    val details: String get() = listOfNotNull(if (kind == MediaKind.MOVIE) "Movie" else "Show", year?.toString()).joinToString(" · ")
}

/** What a download is for, as it's chosen in a dialog. */
internal class DownloadTargetState(
    title: DownloadTitle?,
) {
    var title by mutableStateOf(title)
        private set

    /** Null for the whole show. */
    var seasonId by mutableStateOf<MetadataId?>(null)
    var episodeId by mutableStateOf<MetadataId?>(null)
    var libraryId by mutableStateOf<LibraryId?>(null)
    var versionId by mutableStateOf<WantedVersionId?>(null)
    var keepsFiles by mutableStateOf(false)

    /** Null until they are loaded. */
    var libraries by mutableStateOf<List<DownloadLibrary>?>(null)
        private set
    private var hasFailed by mutableStateOf(false)
    private var wanted by mutableStateOf(title?.wanted)

    /** Whether the server couldn't tell the library itself. */
    var needsLibrary by mutableStateOf(false)
        private set

    /** Whether what had the focus is replaced by something else. */
    var movesFocus = false
        private set

    val choices: List<DownloadLibrary> get() = libraries.orEmpty().filter { it.mediaKind == title?.kind }
    val versions: List<WantedVersion> get() = wanted?.versions.orEmpty()

    /** To the server at least, which looks at the whole show. */
    private val isLibraryKnown: Boolean get() = title?.run { hasFiles || isPart } == true || versions.isNotEmpty()
    val choosesLibrary: Boolean get() = choices.size > 1 && (needsLibrary || !isLibraryKnown)
    val choosesVersion: Boolean get() = versions.size > 1
    val versionOptions: List<Pair<WantedVersionId?, String>>
        get() = versions.map { version ->
            version.id to (version.label ?: choices.find { it.id == version.libraryId }?.name ?: "Without a name")
        }

    /** Where it goes, null when only the server knows. */
    val library: DownloadLibrary?
        get() {
            val version = versions.find { it.id == versionId } ?: versions.singleOrNull()
            return when {
                choosesLibrary -> choices.find { it.id == libraryId } ?: choices.find { it.id == title?.libraryId } ?: choices.first()
                version != null -> choices.find { it.id == version.libraryId }
                else -> choices.singleOrNull()
            }
        }

    /** Only known once the libraries are. */
    val hasNoLibrary: Boolean get() = title != null && libraries != null && choices.isEmpty()

    /** Whether the user would have to choose one, but there is nothing to choose from. */
    val isMissingLibraries: Boolean get() = title != null && hasFailed && libraries == null && (needsLibrary || !isLibraryKnown)

    suspend fun loadLibraries(client: AnyStreamClient) {
        if (libraries != null) return
        hasFailed = false
        try {
            libraries = client.acquisitions.getLibraries()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            hasFailed = true
        }
    }

    /** The versions of the title, which its own page doesn't know. */
    suspend fun loadWanted(client: AnyStreamClient) {
        val id = title?.rootId ?: return
        if (wanted != null) return
        try {
            wanted = client.acquisitions.getWanted(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The server uses them anyway.
        }
    }

    fun choose(title: DownloadTitle?) {
        movesFocus = true
        this.title = title
        wanted = title?.wanted
        libraryId = null
        seasonId = null
        episodeId = null
        versionId = null
        keepsFiles = false
        needsLibrary = false
    }

    /**
     * Adds the title to the server when it isn't there, but not again after something else didn't work.
     *
     * @return null without a title.
     */
    suspend fun toTarget(client: AnyStreamClient): AcquisitionTarget? {
        val title = title ?: return null
        loadLibraries(client)
        val metadataId = title.metadataId ?: addTo(client, title)
        return AcquisitionTarget(
            metadataId = episodeId ?: seasonId ?: metadataId,
            libraryId = library?.id.takeIf { choosesLibrary || needsLibrary },
            versionId = versionId ?: versions.firstOrNull()?.id.takeIf { choosesVersion },
            keepsOthers = keepsFiles,
        )
    }

    private suspend fun addTo(
        client: AnyStreamClient,
        title: DownloadTitle,
    ): MetadataId {
        val library = library ?: throw AcquisitionsException(AcquisitionProblem.LIBRARY_REQUIRED, null)
        val remoteId = title.remoteId ?: throw AcquisitionsException(AcquisitionProblem.TITLE_NOT_FOUND, null)
        val wanted = client.acquisitions.addWanted(AddWantedBody(remoteId, WantedVersion(libraryId = library.id)))
        this.title = DownloadTitle(
            kind = title.kind,
            name = title.name,
            metadataId = wanted.metadataId,
            remoteId = remoteId,
            year = title.year,
            posterUrl = title.posterUrl,
            wanted = wanted,
        )
        this.wanted = wanted
        return wanted.metadataId
    }

    /** Shows what the server has to be told. */
    fun onFailure(cause: Throwable) {
        if ((cause as? AcquisitionsException)?.problem == AcquisitionProblem.LIBRARY_REQUIRED) needsLibrary = true
    }
}

/**
 * The title of a download, and what else has to be known about it. Shows nothing about libraries and versions as long
 * as there is only one.
 *
 * @param isFixed whether the title can't be changed, on its own page.
 * @param onChange when another title was chosen.
 */
@Composable
internal fun DownloadTargetFields(
    state: DownloadTargetState,
    isFixed: Boolean,
    isEnabled: Boolean,
    canConfigure: Boolean,
    onChange: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val title = state.title
    LaunchedEffect(state) { state.loadLibraries(client) }
    LaunchedEffect(state, title?.rootId) { state.loadWanted(client) }
    if (title == null) {
        TitlePicker(
            state.libraries
                .orEmpty()
                .map { it.mediaKind }
                .toSet(),
            isEnabled,
            state.movesFocus,
        ) {
            state.choose(it)
            onChange()
        }
        return
    }
    if (!isFixed) {
        Div({ classes("as-setting-row", "as-download") }) {
            DownloadTitlePoster(title)
            Div({ classes("as-setting-text") }) {
                Div({ classes("as-setting-label") }) { Text(title.name) }
                Div({ classes("as-setting-hint") }) { Text(title.details) }
            }
            IconButton(
                icon = "bi-x-lg",
                label = "Choose another title",
                isEnabled = isEnabled,
                attrs = { if (state.movesFocus) takeFocus() },
            ) {
                state.choose(null)
                onChange()
            }
        }
    }
    if (state.hasNoLibrary) {
        DialogError("There's no library for ${if (title.kind == MediaKind.MOVIE) "movies" else "shows"} yet.")
        return
    }
    if (state.isMissingLibraries) ErrorBar("Couldn't load your libraries.") { scope.launch { state.loadLibraries(client) } }
    val showId = title.metadataId
    if (title.kind == MediaKind.TV && showId != null && !title.isPart) {
        EpisodeFields(showId, state, "All episodes in the download", "All episodes in the download", isEnabled)
    }
    if (state.choosesLibrary) {
        DialogSelect(
            label = "Library",
            options = state.choices.map { it.id to it.name },
            selected = state.library?.id,
            isEnabled = isEnabled,
        ) { state.libraryId = it }
    }
    if (state.choosesVersion) {
        DialogSelect(
            label = "Version",
            options = state.versionOptions,
            selected = state.versionId ?: state.versions.first().id,
            isEnabled = isEnabled,
        ) { state.versionId = it }
    }
    if (title.hasFiles) {
        Label(null, { classes("as-dialog-check") }) {
            CheckboxInput(checked = state.keepsFiles) {
                classes("form-check-input")
                if (!isEnabled) disabled()
                onChange { state.keepsFiles = it.value }
            }
            Span {
                Text("Keep the current files")
                Span({ classes("as-setting-hint", "d-block") }) {
                    Text("Otherwise the new ones replace them, and they stay in the recycle bin for 7 days.")
                }
            }
        }
    }
    state.library?.takeIf { !it.isSetUp }?.let { library ->
        P({ classes("as-setting-hint", "mt-3", "mb-0") }) {
            Text("File names aren't set up for ${library.name} yet. The download waits until you set them up. ")
            if (canConfigure) LinkedText(DOWNLOAD_SETTINGS_PAGE, attrs = { classes("as-download-link") }) { Text("Set up file names") }
        }
    }
}

/** Which part of a show it is. All of it when nothing is chosen, since the files say which episodes they are. */
@Composable
internal fun EpisodeFields(
    showId: MetadataId,
    state: DownloadTargetState,
    allSeasons: String,
    allEpisodes: String,
    isEnabled: Boolean = true,
) {
    val client = LocalAnyStreamClient.current
    var seasons by remember(showId) { mutableStateOf<List<TvSeason>>(emptyList()) }
    var episodes by remember(state.seasonId) { mutableStateOf<List<Episode>>(emptyList()) }
    LaunchedEffect(showId) {
        try {
            seasons = (client.library.lookupMedia(showId) as? TvShowResponse)?.seasons.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The whole show is still possible.
        }
    }
    val seasonId = state.seasonId
    LaunchedEffect(seasonId) {
        if (seasonId == null) return@LaunchedEffect
        try {
            episodes = (client.library.lookupMedia(seasonId) as? SeasonResponse)?.episodes.orEmpty().sortedBy { it.number }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The same for the whole season.
        }
    }
    if (seasons.isEmpty()) return
    DialogSelect(
        label = "Season",
        options = listOf<Pair<MetadataId?, String>>(null to allSeasons) + seasons.map { it.id to it.name },
        selected = seasonId,
        isEnabled = isEnabled,
    ) {
        state.seasonId = it
        state.episodeId = null
    }
    if (seasonId != null && episodes.isNotEmpty()) {
        DialogSelect(
            label = "Episode",
            options = listOf<Pair<MetadataId?, String>>(null to allEpisodes) +
                episodes.map { it.id to "${it.number}. ${it.name}" },
            selected = state.episodeId,
            isEnabled = isEnabled,
        ) { state.episodeId = it }
    }
}

/** Searches while the user types, first what the server has and then everything that its metadata provider knows. */
@Composable
private fun TitlePicker(
    kinds: Set<MediaKind>,
    isEnabled: Boolean,
    takesFocus: Boolean,
    onChoose: (DownloadTitle) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<FoundTitles?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var isSearching by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    LaunchedEffect(query, kinds, attempt) {
        val text = query.trim()
        hasFailed = false
        isSearching = text.isNotEmpty()
        if (text.isEmpty()) {
            results = null
            return@LaunchedEffect
        }
        delay(SEARCH_DELAY)
        try {
            client.findTitles(text, kinds) { results = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            results = null
            hasFailed = true
        }
        isSearching = false
    }
    Label(null, { classes("as-dialog-field") }) {
        Text(
            when (kinds.singleOrNull()) {
                MediaKind.MOVIE -> "Movie"
                MediaKind.TV -> "Show"
                else -> "Movie or show"
            },
        )
        TextInput(query) {
            classes("form-control")
            placeholder("Search")
            attr("autocomplete", "off")
            if (!isEnabled) disabled()
            if (takesFocus) takeFocus()
            onInput { query = it.value }
            // It would send the form around it.
            onKeyDown { if (it.key == "Enter") it.preventDefault() }
        }
    }
    val shown = results?.titles
    Div({
        classes("as-title-results")
        attr("aria-live", "polite")
        attr("aria-busy", isSearching.toString())
    }) {
        when {
            hasFailed -> DialogError("Couldn't search. Check your connection and try again.")
            shown.isNullOrEmpty() -> if (!isSearching && shown != null) P({ classes("as-setting-hint", "m-0") }) { Text("Nothing found") }
            else -> shown.forEach { title -> key(title.kind, title.metadataId, title.remoteId) { TitleButton(title, isEnabled, onChoose) } }
        }
        if (isSearching) P({ classes("as-setting-hint", "m-0") }) { Text("Searching…") }
        results?.failure?.takeIf { !isSearching }?.let { ErrorBar("Only titles on this server are shown. $it") { attempt++ } }
    }
}

@Composable
private fun TitleButton(
    title: DownloadTitle,
    isEnabled: Boolean,
    onChoose: (DownloadTitle) -> Unit,
) {
    Button({
        classes("as-title-result")
        type(ButtonType.Button)
        if (!isEnabled) disabled()
        onClick { onChoose(title) }
    }) {
        DownloadTitlePoster(title)
        Span({ classes("as-title-result-text") }) {
            Span { Text(title.name) }
            Span({ classes("as-setting-hint") }) {
                Text(listOfNotNull(title.details, "In your library".takeIf { title.hasFiles }).joinToString(" · "))
            }
        }
    }
}

@Composable
private fun DownloadTitlePoster(title: DownloadTitle) {
    val id = title.metadataId
    val url = title.posterUrl
    var isMissing by remember(url) { mutableStateOf(false) }
    when {
        url != null && !isMissing -> {
            Span({ classes("as-download-poster") }) {
                Img(url, "") {
                    classes("as-poster-image", "loaded")
                    attr("loading", "lazy")
                    // Nobody there has to know where the server is.
                    attr("referrerpolicy", "no-referrer")
                    addEventListener("error") { isMissing = true }
                }
            }
        }

        id == null -> {
            Span({
                classes("as-download-poster")
                attr("aria-hidden", "true")
            }) { Span({ classes("as-poster-fallback") }) { BiIcon("bi-film") } }
        }

        else -> {
            DownloadPoster(id, title.name)
        }
    }
}

/** @param id null for a download without a title. */
@Composable
internal fun DownloadPoster(
    id: MetadataId?,
    title: String,
) {
    Span({
        classes("as-download-poster")
        attr("aria-hidden", "true")
    }) {
        if (id == null) {
            Span({ classes("as-poster-fallback") }) { BiIcon("bi-file-earmark-arrow-down") }
        } else {
            PosterImage(listOf(CardImage(id)), title, 120)
        }
    }
}

/** A select as wide as the dialog. */
@Composable
internal fun <T> DialogSelect(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean = true,
    isLabelShown: Boolean = true,
    onSelect: (T) -> Unit,
) {
    Label(null, { classes("as-dialog-field") }) {
        if (isLabelShown) Text(label)
        Select({
            classes("form-select")
            if (!isLabelShown) attr("aria-label", label)
            if (!isEnabled) disabled()
            onChange { event -> event.value?.toIntOrNull()?.let { onSelect(options[it].first) } }
        }) {
            options.forEachIndexed { index, (_, name) -> Option(index.toString()) { Text(name) } }
            // The browser ignores the selected attribute of an option once the user has chosen it.
            val selectedIndex = options.indexOfFirst { it.first == selected }
            DisposableEffect(selectedIndex, options) {
                scopeElement.selectedIndex = selectedIndex
                onDispose { }
            }
        }
    }
}

private class FoundTitles(
    val titles: List<DownloadTitle>,
    /** Why the metadata provider wasn't searched. */
    val failure: String?,
)

/**
 * Both kinds next to each other, those with files first. The server knows its own titles at once, while its metadata provider can
 * take seconds. Users who can't search the provider only get what they see.
 */
private suspend fun AnyStreamClient.findTitles(
    query: String,
    kinds: Set<MediaKind>,
    onFound: (FoundTitles) -> Unit,
) = coroutineScope {
    val searched = kinds.ifEmpty { setOf(MediaKind.MOVIE, MediaKind.TV) }
    val stored = async { runCatching { findStoredTitles(query, searched) } }
    val showing = launch {
        val titles = stored.await().getOrNull().orEmpty()
        if (titles.any { it.isNotEmpty() }) onFound(FoundTitles(titles.merge(), failure = null))
    }
    val found = try {
        // One that fails must not end the other search.
        supervisorScope { searched.map { kind -> async { acquisitions.lookUp(query, kind).map { it.toTitle() } } }.awaitAll() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Users with an age limit never can, so they aren't told each time.
        val isForbidden = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.Forbidden
        val titles = stored.await().getOrThrow().merge()
        showing.join()
        return@coroutineScope onFound(FoundTitles(titles, if (isForbidden) null else e.acquisitionExplanation()))
    }
    showing.cancel()
    // The provider doesn't find all of them, for example by a changed title.
    val ids = found.flatten().mapNotNull { it.metadataId }.toSet()
    val others = if (stored.isCompleted) stored.await().getOrNull().orEmpty() else emptyList()
    stored.cancel()
    onFound(FoundTitles((others.map { titles -> titles.filter { it.metadataId !in ids } } + found).merge(), failure = null))
}

private fun List<List<DownloadTitle>>.merge(): List<DownloadTitle> {
    val longest = maxOfOrNull { it.size } ?: 0
    return (0..<longest)
        .flatMap { index -> mapNotNull { it.getOrNull(index) } }
        .sortedByDescending { it.hasFiles }
        .take(MAX_RESULTS)
}

private fun WantedLookupResult.toTitle() =
    DownloadTitle(
        kind = mediaKind,
        name = title,
        metadataId = metadataId,
        remoteId = remoteId,
        year = year,
        posterUrl = posterUrl,
        hasFiles = hasFiles,
        wanted = wanted,
    )

private suspend fun AnyStreamClient.findStoredTitles(
    query: String,
    kinds: Set<MediaKind>,
): List<List<DownloadTitle>> {
    val response = library.search(query)
    val movies = response.movies.map { movie ->
        DownloadTitle(
            kind = MediaKind.MOVIE,
            name = movie.title,
            metadataId = movie.id,
            year = movie.releaseYear?.toIntOrNull(),
            hasFiles = response.mediaLink[movie.id] != null,
        )
    }
    val shows = response.tvShows.map { result ->
        val show = result.tvShow
        DownloadTitle(
            kind = MediaKind.TV,
            name = show.name,
            metadataId = show.id,
            year = show.releaseYear?.toIntOrNull(),
            hasFiles = true,
        )
    }
    return listOf(movies, shows).map { titles -> titles.filter { it.kind in kinds } }
}

/** When it appears, in place of something that had the focus. */
internal fun <T : HTMLElement> AttrsScope<T>.takeFocus() {
    ref {
        it.focus()
        onDispose { }
    }
}
