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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AcquisitionsException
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
import anystream.models.api.PresentFileInfo
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import kotlinx.coroutines.CancellationException

/** A movie or show that a download can be for. */
class DownloadTitle(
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

private val PROBLEMS_OF_NEW_TITLES = setOf(AcquisitionProblem.LIBRARY_REQUIRED, AcquisitionProblem.TITLE_NOT_FOUND)

/** What a download is for, as it's chosen in a dialog. */
@Stable
class DownloadTargetState(
    title: DownloadTitle?,
) {
    var title by mutableStateOf(title)
        private set

    /** Null for the whole show. */
    var seasonId by mutableStateOf<MetadataId?>(null)
    var episodeId by mutableStateOf<MetadataId?>(null)
    var libraryId by mutableStateOf<LibraryId?>(null)
    var versionId by mutableStateOf<WantedVersionId?>(null)

    /** What the download could replace. Null until it's known, and as long as nobody has asked with [loadFiles]. */
    var files by mutableStateOf<List<PresentFileInfo>?>(null)
        private set
    var isLoadingFiles by mutableStateOf(false)
        private set
    var haveFilesFailed by mutableStateOf(false)
        private set
    private var asksForFiles = false
    private var releaseTitle: String? = null
    private var replaceChoice by mutableStateOf<Boolean?>(null)

    /** Whether the person wants the [files] to be replaced. Those that the server hasn't added stay unless somebody says so. */
    var replacesFiles: Boolean
        get() = files?.let { files -> files.isNotEmpty() && (replaceChoice ?: files.none { it.isOwn }) } == true
        set(value) {
            replaceChoice = value
        }

    /** For the server, exactly as they were shown. */
    val replacedFiles: List<PresentFileInfo> get() = files.orEmpty().takeIf { replacesFiles }.orEmpty()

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

    /** Has to be shown before the download is added. @param releaseTitle its name, if it's known. */
    suspend fun loadFiles(
        client: AnyStreamClient,
        releaseTitle: String?,
    ) {
        val id = title?.metadataId
        asksForFiles = true
        this.releaseTitle = releaseTitle
        haveFilesFailed = false
        if (id == null) {
            files = emptyList()
            isLoadingFiles = false
            return
        }
        isLoadingFiles = true
        val before = files
        files = null
        try {
            val present = client.acquisitions.getPresentFiles(targetOf(id, keepsOthers = false), releaseTitle)
            if (present != before) replaceChoice = null
            files = present
            isLoadingFiles = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Then nothing of it is there.
            val isNew = (e as? AcquisitionsException)?.problem in PROBLEMS_OF_NEW_TITLES
            replaceChoice = null
            files = if (isNew) emptyList() else null
            haveFilesFailed = !isNew
            isLoadingFiles = false
        }
    }

    suspend fun reloadFiles(client: AnyStreamClient) = loadFiles(client, releaseTitle)

    fun choose(title: DownloadTitle?) {
        movesFocus = true
        this.title = title
        wanted = title?.wanted
        libraryId = null
        seasonId = null
        episodeId = null
        versionId = null
        replaceChoice = null
        files = null
        haveFilesFailed = false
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
        // What nobody was shown stays.
        val keepsOthers = asksForFiles && !replacesFiles && files?.isEmpty() != true
        return targetOf(metadataId, keepsOthers)
    }

    private fun targetOf(
        id: MetadataId,
        keepsOthers: Boolean,
    ) = AcquisitionTarget(
        metadataId = episodeId ?: seasonId ?: id,
        libraryId = library?.id.takeIf { choosesLibrary || needsLibrary },
        versionId = versionId ?: versions.firstOrNull()?.id.takeIf { choosesVersion },
        keepsOthers = keepsOthers,
    )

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

/** The parts of a show that a download can be for, empty until they are loaded. The whole show is always possible. */
class ShowParts(
    val seasons: List<TvSeason>,
    /** Of the chosen season. */
    val episodes: List<Episode>,
)

@Composable
fun rememberShowParts(
    client: AnyStreamClient,
    showId: MetadataId,
    seasonId: MetadataId?,
): ShowParts {
    var seasons by remember(showId) { mutableStateOf<List<TvSeason>>(emptyList()) }
    var episodes by remember(seasonId) { mutableStateOf<List<Episode>>(emptyList()) }
    LaunchedEffect(showId) {
        try {
            seasons = (client.library.lookupMedia(showId) as? TvShowResponse)?.seasons.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The whole show is still possible.
        }
    }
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
    return ShowParts(seasons, episodes)
}
