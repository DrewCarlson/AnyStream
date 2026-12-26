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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.ReleaseName
import anystream.media.file.foldersBelow
import anystream.media.file.normalizedTitle
import anystream.media.file.titleFile
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.nfo.MAX_NFO_BYTES
import anystream.metadata.nfo.Nfo
import anystream.metadata.nfo.NfoKind
import anystream.metadata.nfo.isUnchangedNfo
import anystream.metadata.nfo.parseNfo
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.RemoteId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes

internal const val MOVIE_NFO = "movie.nfo"
internal const val SHOW_NFO = "tvshow.nfo"
internal const val SEASON_NFO = "season.nfo"

private const val MAX_REMEMBERED_SHOWS = 100

/** By their names in lower case. */
internal fun nfoFilesIn(folder: Path): Map<String, Path> =
    try {
        folder
            .listDirectoryEntries()
            .filter { it.extension.equals("nfo", ignoreCase = true) && it.isRegularFile() }
            .associateBy { it.name.lowercase() }
    } catch (_: IOException) {
        emptyMap()
    }

/** What the NFO file for this movie or episode is called in lower case. Folders of discs only have a [MOVIE_NFO] next to them. */
internal val Path.nfoName: String? get() = if (isDirectory()) null else "${nameWithoutExtension.lowercase()}.nfo"

/**
 * @property isOwn whether AnyStream wrote the file, which has nothing to say about a title then.
 * @property nfo null when there is nothing in the file that can be used.
 */
internal class NfoContent(
    val isOwn: Boolean,
    val nfo: Nfo?,
)

/** @throws IOException when the [file] can't be read. */
internal fun readNfo(file: Path): NfoContent {
    if (file.fileSize() > MAX_NFO_BYTES) return NfoContent(isOwn = false, nfo = null)
    val bytes = file.readBytes()
    val isOwn = isUnchangedNfo(bytes)
    return NfoContent(isOwn, if (isOwn) null else parseNfo(bytes))
}

/** The title of a file, and which episode of it the file is unless that is a movie. */
internal data class NfoMatch(
    val remoteId: RemoteId,
    val episode: EpisodeFile?,
)

/** Finds the title of a media file by the NFO files around it. */
internal class NfoMatcher(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val core: CoreMetadataService,
    private val fs: FileSystem,
    private val showLocator: ShowLocator,
) {
    private val movieParser = MovieFileNameParser()

    /** All files of a show ask for the same one, which isn't in the database until the first of them is linked. */
    private val showsLock = Mutex()
    private val shows = object : LinkedHashMap<Nfo, RemoteId>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Nfo, RemoteId>?): Boolean = size > MAX_REMEMBERED_SHOWS
    }

    /** Those that the provider is still loading. */
    private val notReadyShows = object : LinkedHashMap<Nfo, WorkerOutcome.Failure.NotReady>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Nfo, WorkerOutcome.Failure.NotReady>?): Boolean =
            size > MAX_REMEMBERED_SHOWS
    }

    /** Null when no NFO file tells the title of [link]. */
    suspend fun find(link: MediaLink): WorkerOutcome<NfoMatch?> {
        val file = link.filePath?.let(fs::getPath) ?: return NOT_FOUND
        val root = libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter(file::startsWith)
            .maxByOrNull(Path::getNameCount) ?: return NOT_FOUND
        return withContext(Dispatchers.IO) {
            when (link.mediaKind) {
                MediaKind.MOVIE -> findMovie(file, root)
                MediaKind.TV -> findShow(link, file, root)
                else -> NOT_FOUND
            }
        }
    }

    /** The numbers in the NFO file next to an episode, which don't have to be the ones in its name. */
    suspend fun findEpisode(file: Path): EpisodeFile? {
        val nfo = withContext(Dispatchers.IO) { read(nfoFilesIn(file.parent)[file.nfoName]) } ?: return null
        val episodes = nfo.entries.filter { it.kind == NfoKind.EPISODE && it.seasonNumber != null && it.episodeNumber != null }
        val season = episodes.firstOrNull()?.seasonNumber ?: return null
        val numbers = episodes
            .filter { it.seasonNumber == season }
            .mapNotNull { it.episodeNumber }
            .distinct()
            .sorted()
        val last = numbers.last().takeIf { numbers.size > 1 && it - numbers.first() == numbers.size - 1 }
        return EpisodeFile(season, numbers.first(), last)
    }

    private suspend fun findMovie(
        file: Path,
        root: Path,
    ): WorkerOutcome<NfoMatch?> {
        val folder = file.parent
        val files = nfoFilesIn(folder)
        val nfo = read(files[file.nfoName])?.takeIf { it.isAbout(NfoKind.MOVIE) }
            ?: files[MOVIE_NFO]
                ?.takeIf { folder != root && isFolderOfOneMovie(folder) }
                ?.let(::read)
                ?.takeIf { it.isAbout(NfoKind.MOVIE) }
            ?: return NOT_FOUND
        return resolve(nfo, NfoKind.MOVIE, movieName(file)) { NfoMatch(it, episode = null) }
    }

    private fun movieName(file: Path): ReleaseName? =
        (movieParser.parseFileName(file.titleFile()) as? ParsedFileNameResult.MovieFile)?.let { ReleaseName(it.name, it.year) }

    /** Different versions of a movie have the same name. */
    private suspend fun isFolderOfOneMovie(folder: Path): Boolean =
        mediaLinkDao
            .findByBasePathAndDescriptors(folder.toString(), listOf(Descriptor.VIDEO))
            .filter { it.extraType == null }
            .mapNotNull { it.filePath?.let(fs::getPath) }
            .filter { it.parent == folder }
            .map { movieName(it)?.title?.normalizedTitle() }
            .distinct()
            .size <= 1

    private suspend fun findShow(
        link: MediaLink,
        file: Path,
        root: Path,
    ): WorkerOutcome<NfoMatch?> {
        val (folder, nfo) = file.foldersBelow(root).firstNotNullOfOrNull { folder ->
            read(nfoFilesIn(folder)[SHOW_NFO])?.takeIf { it.isAbout(NfoKind.SHOW) }?.let { folder to it }
        } ?: return NOT_FOUND
        val episode = findEpisode(file)
            ?: libraryDao.fetchDirectory(link.directoryId)?.let { showLocator.parseEpisode(it, file.titleFile()) }
            ?: return NOT_FOUND
        val outcome = showsLock.withLock {
            shows[nfo]?.let { WorkerOutcome.Success(NfoMatch(it, episode)) }
                ?: notReadyShows[nfo]?.takeIf { System.currentTimeMillis() < it.retryAt }
                ?: resolve(nfo, NfoKind.SHOW, name = null) { remoteId ->
                    shows[nfo] = remoteId
                    NfoMatch(remoteId, episode)
                }.also { found ->
                    notReadyShows.remove(nfo)
                    if (found is WorkerOutcome.Failure.NotReady) notReadyShows.put(nfo, found)
                }
        }
        return when (outcome) {
            is WorkerOutcome.Failure -> outcome
            is WorkerOutcome.Success -> outcome.value?.takeUnless { hasOtherChosenShow(folder, it.remoteId) }?.let { outcome } ?: NOT_FOUND
        }
    }

    /** The user knows better which show the files in [folder] are. */
    private suspend fun hasOtherChosenShow(
        folder: Path,
        show: RemoteId,
    ): Boolean {
        val chosen = mediaLinkDao
            .findByBasePathAndDescriptors(folder.toString(), listOf(Descriptor.VIDEO))
            .filter { it.chosenAt != null && it.extraType == null }
            .mapNotNull { it.rootMetadataId }
            .distinct()
        return chosen.isNotEmpty() && metadataDao.findAllByIds(chosen).none { it.remoteId == show.canonical }
    }

    /** @param name of the file, to find the title when the [nfo] is only a link. */
    private suspend fun resolve(
        nfo: Nfo,
        kind: NfoKind,
        name: ReleaseName?,
        toMatch: (RemoteId) -> NfoMatch,
    ): WorkerOutcome<NfoMatch?> {
        val type = if (kind == NfoKind.MOVIE) MediaType.MOVIE else MediaType.TV_SHOW
        val mediaKind = if (kind == NfoKind.MOVIE) MediaKind.MOVIE else MediaKind.TV
        val ids = nfo.idsOf(kind)
        val known = ids.tmdb
            ?.let { metadataDao.findByTmdbIdAndType(it, type) }
            ?.remoteId
            ?.let { RemoteId.parse(it) }
        if (known != null) return WorkerOutcome.Success(toMatch(known))

        val title = nfo.find(kind)?.title?.title
        val year = nfo.find(kind)?.year ?: name?.year
        if (!ids.isEmpty) {
            val query = ProviderQuery(mediaKind, text = title ?: name?.title, externalIds = ids, year = year, firstResultOnly = true)
            when (val search = core.search(query)) {
                is WorkerOutcome.Failure -> return search
                is WorkerOutcome.Success -> search.value.firstOrNull()?.let { return WorkerOutcome.Success(toMatch(it.remoteId)) }
            }
        }
        if (title == null) return NOT_FOUND
        return when (val search = core.search(ProviderQuery(mediaKind, text = title, year = year, firstResultOnly = true))) {
            is WorkerOutcome.Failure -> {
                search
            }

            is WorkerOutcome.Success -> {
                val match = search.value.firstOrNull()?.takeIf {
                    listOf(ReleaseName(title, year)).fitOf(it) != TitleFit.UNCERTAIN
                }
                WorkerOutcome.Success(match?.let { toMatch(it.remoteId) })
            }
        }
    }

    private fun read(file: Path?): Nfo? =
        try {
            file?.let { readNfo(it).nfo }
        } catch (_: IOException) {
            null
        }

    private fun Nfo.isAbout(kind: NfoKind): Boolean = find(kind)?.title?.title != null || !idsOf(kind).isEmpty

    private companion object {
        val NOT_FOUND = WorkerOutcome.Success(null)
    }
}
