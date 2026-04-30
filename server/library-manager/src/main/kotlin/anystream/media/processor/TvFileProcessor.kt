package anystream.media.processor

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.media.file.FileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.metadata.MetadataService
import anystream.models.*
import anystream.models.api.*
import anystream.util.concurrentMap
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import kotlin.io.path.absolutePathString

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<MediaFileProcessor>(),
)
@Inject
class TvFileProcessor(
    private val metadataService: MetadataService,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val fs: FileSystem,
) : MediaFileProcessor {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val mediaKinds: List<MediaKind> = listOf(MediaKind.TV)
    override val fileNameParser: FileNameParser = TvFileNameParser()

    override suspend fun findMetadataMatches(
        directory: Directory,
        import: Boolean,
    ): List<MediaLinkMatchResult> {
        val libraryRootIds = libraryDao
            .fetchLibraryRootDirectories(directory.libraryId)
            .map(Directory::id)
            .takeIf { it.isNotEmpty() }
            ?: return emptyList() // TODO: return no library error
        val contentRootDirectories = when {
            // directory is a library root, scan all direct children
            libraryRootIds.contains(directory.id) -> libraryDao.fetchChildDirectories(directory.id)

            // directory is child of library root, scan it
            libraryRootIds.contains(directory.parentId) -> listOf(directory)

            else -> TODO("Handle scanning from season folder")
        }

        return coroutineScope {
            contentRootDirectories
                .asFlow()
                .concurrentMap(this, scanConcurrencyLevel) { dir ->
                    findMatchesForMediaDir(dir, import = import)
                }.toList()
        }
    }

    override suspend fun findMetadataMatches(
        mediaLink: MediaLink,
        import: Boolean,
    ): MediaLinkMatchResult {
        return when (mediaLink.descriptor) {
            Descriptor.VIDEO,
            -> findMatchesForFile(mediaLink, import)

            Descriptor.AUDIO,
            Descriptor.SUBTITLE,
            Descriptor.IMAGE,
            -> MediaLinkMatchResult.NoSupportedFiles(mediaLink, null)
        }
    }

    private suspend fun findMatchesForMediaDir(
        directory: Directory,
        import: Boolean,
    ): MediaLinkMatchResult {
        val episodeLinks = mediaLinkDao.findByBasePathAndDescriptor(directory.filePath, Descriptor.VIDEO)
        if (episodeLinks.isEmpty()) {
            return MediaLinkMatchResult.NoSupportedFiles(null, directory)
        }

        val (tvShowName, year) = when (val result = fileNameParser.parseFileName(fs.getPath(directory.filePath))) {
            is ParsedFileNameResult.Tv.ShowFolder -> {
                result
            }

            else -> {
                logger.debug("Expected to find show folder but could not parse '{}' {}", directory.filePath, result)
                return MediaLinkMatchResult.FileNameParseFailed(null, directory)
            }
        }
        val results = metadataService.search(MediaKind.TV) {
            this.query = tvShowName
            this.year = year
            firstResultOnly = import
        }
        val matches = results
            .filterIsInstance<QueryMetadataResult.Success>()
            .flatMap { it.results }
            .filterIsInstance<MetadataMatch.TvShowMatch>()
        if (matches.isEmpty()) {
            logger.debug("No metadata match results '{}' (year {})", tvShowName, year)
            return MediaLinkMatchResult.NoMatchesFound(null, directory)
        }

        logger.debug("Found {} Metadata match results '{}' (year {})", matches.size, tvShowName, year)

        val matchResults = if (import) {
            // When importing, do not include unused metadata matches
            val importedMatch = importMetadataMatch(directory, matches.first())
                // TODO: Return real error for import failure
                ?: return MediaLinkMatchResult.NoMatchesFound(null, directory)
            listOf(importedMatch)
        } else {
            matches
        }

        return MediaLinkMatchResult.Success(
            mediaLink = null,
            directory = directory,
            matches = matchResults,
            subResults = emptyList(),
        )
    }

    /**
     * Episode-level matching for an individual VIDEO link. Strategy:
     *  1. Parse the file name to extract `(season, episode)`.
     *  2. Walk up the directory chain to find a sibling/parent video link
     *     that already carries `rootMetadataId`. That identifies the show
     *     without re-querying a provider.
     *  3. If found, build a [MetadataMatch.TvShowMatch] for the existing
     *     show and (optionally on `import`) link the episode.
     *  4. Otherwise fall back to a provider search using the show folder
     *     name, and import only when [import] is true.
     */
    private suspend fun findMatchesForFile(
        mediaLink: MediaLink,
        import: Boolean,
    ): MediaLinkMatchResult {
        val knownShowMatch = findExistingShowMatchForLink(mediaLink)
        val matches: List<MetadataMatch.TvShowMatch> = if (knownShowMatch != null) {
            listOf(knownShowMatch)
        } else {
            findShowMatchesViaProvider(mediaLink, firstResultOnly = import)
        }
        if (matches.isEmpty()) {
            return MediaLinkMatchResult.NoMatchesFound(mediaLink, null)
        }

        val resultMatches = if (import) {
            val seed = matches.first()
            val resolved = importMetadataMatch(mediaLink, seed)
                ?: return MediaLinkMatchResult.NoMatchesFound(mediaLink, null)
            listOf(resolved)
        } else {
            matches
        }

        return MediaLinkMatchResult.Success(
            mediaLink = mediaLink,
            directory = null,
            matches = resultMatches,
            subResults = emptyList(),
        )
    }

    /**
     * Walk parent directories looking for any sibling VIDEO link whose
     * `rootMetadataId` is set. Returns a fully-loaded TV show match if one
     * is found, or null otherwise.
     */
    private suspend fun findExistingShowMatchForLink(mediaLink: MediaLink): MetadataMatch.TvShowMatch? {
        // Walk up via directory chain.
        var directoryId: DirectoryId? = mediaLink.directoryId
        var hops = 0
        while (directoryId != null && hops < 6) {
            val rootMetadataId = mediaLinkDao
                .findByDirectoryId(directoryId)
                .firstOrNull { it.descriptor == Descriptor.VIDEO && it.rootMetadataId != null }
                ?.rootMetadataId
            if (rootMetadataId != null) {
                return loadTvShowMatch(rootMetadataId)
            }
            val parent = libraryDao.fetchDirectory(directoryId)?.parentId ?: return null
            directoryId = parent
            hops += 1
        }
        return null
    }

    private suspend fun loadTvShowMatch(showId: MetadataId): MetadataMatch.TvShowMatch? {
        val showRecord = metadataDao.findByIdAndType(showId, MediaType.TV_SHOW) ?: return null
        val seasons = metadataDao
            .findAllByParentIdAndType(showId, MediaType.TV_SEASON)
            .map(Metadata::toTvSeasonModel)
        val episodes = metadataDao
            .findAllByRootIdAndType(showId, MediaType.TV_EPISODE)
            .map(Metadata::toTvEpisodeModel)
        val tvShow = showRecord.toTvShowModel()
        return MetadataMatch.TvShowMatch(
            tvShow = tvShow,
            seasons = seasons,
            episodes = episodes,
            remoteMetadataId = showRecord.tmdbId?.toString().orEmpty(),
            remoteId = "local:tv:${tvShow.id.value}",
            exists = true,
            providerId = showRecord.providerId ?: "local",
        )
    }

    private suspend fun findShowMatchesViaProvider(
        mediaLink: MediaLink,
        firstResultOnly: Boolean,
    ): List<MetadataMatch.TvShowMatch> {
        // Walk up to find the show folder name. Episode lives in a season
        // folder, whose parent is typically the show folder.
        val seasonDir = libraryDao.fetchDirectory(mediaLink.directoryId)
        val showDirId = seasonDir?.parentId ?: return emptyList()
        val showDir = libraryDao.fetchDirectory(showDirId) ?: return emptyList()
        val showPath = showDir.filePath
        val parseResult = fileNameParser.parseFileName(fs.getPath(showPath))
        val showFolder = parseResult as? ParsedFileNameResult.Tv.ShowFolder
            ?: run {
                logger.debug("Could not parse show folder '{}' (got {})", showPath, parseResult)
                return emptyList()
            }
        val results = metadataService.search(MediaKind.TV) {
            this.query = showFolder.name
            this.year = showFolder.year
            this.firstResultOnly = firstResultOnly
        }
        return results
            .filterIsInstance<QueryMetadataResult.Success>()
            .flatMap { it.results }
            .filterIsInstance<MetadataMatch.TvShowMatch>()
    }

    override suspend fun findMetadata(
        mediaLink: MediaLink,
        remoteId: String,
    ): MetadataMatch? {
        return when (val result = metadataService.findByRemoteId(remoteId)) {
            is QueryMetadataResult.Success -> result.results.firstOrNull()

            is QueryMetadataResult.ErrorDataProviderException,
            is QueryMetadataResult.ErrorDatabaseException,
            QueryMetadataResult.ErrorProviderNotFound,
            -> null
        }
    }

    override suspend fun importMetadataMatch(
        mediaLink: MediaLink,
        metadataMatch: MetadataMatch,
    ): MetadataMatch? {
        val seed = (metadataMatch as? MetadataMatch.TvShowMatch) ?: return null
        // Ensure the show is fully imported. After this we can either trust
        // the seed's episode list (when `exists`) or reload from the DB.
        val match = getOrImportMetadata(seed) ?: return null

        when (mediaLink.descriptor) {
            Descriptor.VIDEO -> {
                val episodeFile = fs.getPath(requireNotNull(mediaLink.filePath))
                val parsed = fileNameParser.parseFileName(episodeFile)
                val episodeParse = parsed as? ParsedFileNameResult.Tv.EpisodeFile
                    ?: run {
                        logger.warn(
                            "Could not parse episode file '{}' for import (got {})",
                            episodeFile.absolutePathString(),
                            parsed,
                        )
                        return null
                    }

                // Fall back to a freshly loaded match if the seed's episode
                // list looks empty (search results often are).
                val resolved = if (match.episodes.isEmpty()) {
                    loadTvShowMatch(match.tvShow.id) ?: match
                } else {
                    match
                }
                val episode = resolved.episodes.firstOrNull { ep ->
                    ep.seasonNumber == (episodeParse.seasonNumber ?: -1) &&
                        ep.number == episodeParse.episodeNumber
                }
                if (episode == null) {
                    logger.warn(
                        "No episode S{}E{} found for show '{}' while importing '{}'",
                        episodeParse.seasonNumber,
                        episodeParse.episodeNumber,
                        resolved.tvShow.name,
                        episodeFile.absolutePathString(),
                    )
                    return null
                }
                mediaLinkDao.updateMetadataIds(
                    MediaLinkMetadataUpdate(
                        mediaLinkId = mediaLink.id,
                        metadataId = episode.id,
                        rootMetadataId = resolved.tvShow.id,
                    ),
                )
                // Sweep sibling SUBTITLE / IMAGE files in the same directory
                // and link them to the same episode.
                SupplementaryFileLinker.linkSiblings(
                    mediaLinkDao = mediaLinkDao,
                    video = mediaLink,
                    metadataId = episode.id,
                    rootMetadataId = resolved.tvShow.id,
                )
                return resolved
            }

            else -> {
                error("Cannot import metadata for ${mediaLink.descriptor}")
            }
        }
    }

    private suspend fun importMetadataMatch(
        directory: Directory,
        metadataMatch: MetadataMatch,
    ): MetadataMatch? {
        val match = (metadataMatch as? MetadataMatch.TvShowMatch)
            ?.let { getOrImportMetadata(it) }
            ?: return null

        val childDirectories = libraryDao.fetchChildDirectories(directory.id)
        val mediaLinkUpdates = childDirectories
            .flatMap { childDirLink ->
                linkSeasonDirectory(childDirLink, match, match.tvShow)
            }

        mediaLinkDao.updateMetadataIds(mediaLinkUpdates)

        // Pair sibling SUBTITLE / IMAGE files alongside each freshly-linked
        // episode VIDEO. Done in a second pass so DAO state is consistent
        // when the linker reads it back.
        mediaLinkUpdates.forEach { update ->
            val video = mediaLinkDao.findById(update.mediaLinkId) ?: return@forEach
            SupplementaryFileLinker.linkSiblings(
                mediaLinkDao = mediaLinkDao,
                video = video,
                metadataId = update.metadataId,
                rootMetadataId = update.rootMetadataId,
            )
        }

        return match
    }

    private suspend fun linkSeasonDirectory(
        seasonDirectory: Directory,
        match: MetadataMatch.TvShowMatch,
        show: TvShow,
    ): List<MediaLinkMetadataUpdate> {
        val file = fs.getPath(checkNotNull(seasonDirectory.filePath))
        return when (val result = fileNameParser.parseFileName(file)) {
            is ParsedFileNameResult.Tv.SeasonFolder -> {
                val seasonMatch = match.seasons.find { it.seasonNumber == result.seasonNumber }
                if (seasonMatch == null) {
                    logger.warn("No season match for '{}' {}", file.absolutePathString(), result)
                    emptyList()
                } else {
                    val videoFileLinks = mediaLinkDao.findByDirectoryIdAndDescriptor(
                        seasonDirectory.id,
                        Descriptor.VIDEO,
                    )

                    videoFileLinks.mapNotNull { videoFileLink ->
                        linkEpisodeFile(videoFileLink, match, seasonMatch, show)
                    }
                }
            }

            else -> {
                logger.warn("Expected '{}' to be a season folder but parsed {}", file.absolutePathString(), result)
                emptyList()
            }
        }
    }

    private fun linkEpisodeFile(
        videoFileLink: MediaLink,
        match: MetadataMatch.TvShowMatch,
        seasonMatch: TvSeason,
        show: TvShow,
    ): MediaLinkMetadataUpdate? {
        val videoFile = fs.getPath(checkNotNull(videoFileLink.filePath))
        return when (val videoParseResult = fileNameParser.parseFileName(videoFile)) {
            is ParsedFileNameResult.Tv.EpisodeFile -> {
                val episodeMatch = match.episodes.find {
                    it.seasonNumber == seasonMatch.seasonNumber &&
                        it.number == videoParseResult.episodeNumber
                }
                if (episodeMatch == null) {
                    logger.warn("No episode for show ({}-{}) found for '{}'", show.id, show.name, videoFileLink)
                    null
                } else {
                    MediaLinkMetadataUpdate(
                        mediaLinkId = videoFileLink.id,
                        metadataId = episodeMatch.id,
                        rootMetadataId = show.id,
                    )
                }
            }

            else -> {
                logger.warn(
                    "Expected '{}' to be an episode file but parsed {}",
                    videoFile.absolutePathString(),
                    videoParseResult,
                )
                null
            }
        }
    }

    private suspend fun getOrImportMetadata(metadataMatch: MetadataMatch.TvShowMatch): MetadataMatch.TvShowMatch? {
        return if (metadataMatch.exists) {
            metadataMatch.also {
                logger.debug("Matched existing metadata for '{}'", it.tvShow.name)
            }
        } else {
            val show = metadataMatch.tvShow
            logger.debug("Importing new metadata for '{}'", show.name)
            val importResults = metadataService
                .importMetadata(
                    ImportMetadata(
                        metadataIds = listOfNotNull(metadataMatch.remoteMetadataId),
                        providerId = metadataMatch.providerId,
                        mediaKind = MediaKind.TV,
                    ),
                ).filterIsInstance<ImportMetadataResult.Success>()

            if (importResults.isEmpty()) {
                logger.error("No import results for match {}", metadataMatch.tvShow)
                return null // MediaScanResult.ErrorNothingToScan
            } else {
                importResults.single().match as MetadataMatch.TvShowMatch
            }
        }
    }
}
