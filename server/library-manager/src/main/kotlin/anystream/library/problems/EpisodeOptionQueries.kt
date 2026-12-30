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
package anystream.library.problems

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.isFromFile
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.di.ServerScope
import anystream.library.workers.ShowLocation
import anystream.library.workers.ShowLocator
import anystream.library.workers.TitleKey
import anystream.library.workers.findEpisodes
import anystream.library.workers.inDefaultOrder
import anystream.library.workers.inOrder
import anystream.media.file.ExtraClassifier
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.TvFileNameParser
import anystream.media.file.episodeTitle
import anystream.media.file.titleFile
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.episodeTitleKey
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptionSeason
import anystream.models.api.EpisodeOptionShow
import anystream.models.api.EpisodeOptions
import anystream.models.api.MatchedEpisodes
import anystream.models.api.fileNameOf
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import java.nio.file.FileSystem
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Instant

/** Finds the episodes that a file can be matched with by hand. */
@SingleIn(ServerScope::class)
@Inject
class EpisodeOptionQueries(
    private val db: DSLContext,
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val showOrderDao: ShowOrderDao,
    private val core: CoreMetadataService,
    private val fs: FileSystem,
) {
    private val parser = TvFileNameParser()
    private val showLocator = ShowLocator(libraryDao, mediaLinkDao, metadataDao, fs, parser)

    /** @param showId another show than the one that [link] seems to belong to. */
    suspend fun find(
        link: MediaLink,
        showId: RemoteId? = null,
    ): WorkerOutcome<EpisodeOptions> {
        val name = readName(link)
        val options = EpisodeOptions(
            fileName = fileNameOf(link.filePath.orEmpty()),
            showName = name.show,
            seasonNumber = name.episode?.seasonNumber,
            episodeNumber = name.episode?.run { episodeNumber ?: absoluteNumber },
            isExtra = link.extraType != null || isExtraFile(link),
        )
        val show = if (showId ==
            null
        ) {
            name.location ?: return WorkerOutcome.Success(options)
        } else {
            metadataDao.findByRemoteId(showId.canonical)
        }
        val episodes = show?.let { findEpisodes(it.id) }.orEmpty()
        if (show != null && episodes.isNotEmpty()) return WorkerOutcome.Success(options.withEpisodes(link, name, show, episodes))
        // It isn't in the library, or only without its episodes.
        val id = showId ?: show?.remoteId?.let(RemoteId::parse) ?: return WorkerOutcome.Success(options)
        return when (val fetched = core.fetch(id)) {
            is WorkerOutcome.Failure -> fetched
            is WorkerOutcome.Success -> WorkerOutcome.Success(options.withRecord(name, fetched.value as? ProviderRecord.TvShow))
        }
    }

    /** Null for files without an episode. */
    suspend fun findMatched(id: MediaLinkId): MatchedEpisodes? {
        val link = mediaLinkDao.findById(id) ?: return null
        val episodeIds = listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(id)
        val byId = metadataDao.findAllByIds(episodeIds).filter { it.mediaType == MediaType.TV_EPISODE }.associateBy { it.id }
        val episodes = episodeIds.mapNotNull { byId[it]?.toOption(emptyList()) }.ifEmpty { return null }
        val show = link.rootMetadataId?.let { metadataDao.find(it) }
        return MatchedEpisodes(show?.title.orEmpty(), episodes)
    }

    private suspend fun EpisodeOptions.withEpisodes(
        link: MediaLink,
        name: FileName,
        show: Metadata,
        episodes: List<Metadata>,
    ): EpisodeOptions {
        val files = findFiles(show.id)
        val byId = episodes.associateBy { it.id }
        val current = (listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id)).mapNotNull { byId[it]?.remoteId }
        val names = metadataDao
            .findAllByRootIdAndType(show.id, MediaType.TV_SEASON)
            .associate { it.index to it.title }
        val places = showOrderDao.findFilePlaces(show.id)
        val inFileOrder = if (places == null) episodes.inDefaultOrder() else episodes.inOrder(places)
        val byNumber = name.episode
            ?.let { inFileOrder.findEpisodes(it) }
            ?.episodes
            .orEmpty()
            .mapNotNull { it.remoteId }
        return copy(
            show = EpisodeOptionShow(
                remoteId = checkNotNull(show.remoteId),
                title = show.title.orEmpty(),
                year = show.firstAvailableAt?.year,
                metadataId = show.id,
            ),
            seasons = episodes
                .mapNotNull { episode -> episode.toOption(files[episode.id].orEmpty().filter { it.first != link.id }.map { it.second }) }
                .toSeasons(names),
            currentIds = current,
        ).withSuggestions(name, byNumber)
    }

    private fun EpisodeOptions.withRecord(
        name: FileName,
        record: ProviderRecord.TvShow?,
    ): EpisodeOptions {
        if (record == null) return this
        val episodes = record.seasons.flatMap { it.episodes }
        val byNumber = episodes.filter { it.seasonNumber == name.episode?.seasonNumber && it.episodeNumber == name.episode.episodeNumber }
        return copy(
            show = EpisodeOptionShow(
                remoteId = record.remoteId.canonical,
                title = record.title,
                year = record.firstAirDate?.year,
                posterUrl = record.images.firstOrNull { it.imageType == ImageType.POSTER }?.remoteUrl,
            ),
            seasons = episodes
                .map {
                    EpisodeOption(
                        remoteId = it.remoteId.canonical,
                        seasonNumber = it.seasonNumber,
                        number = it.episodeNumber,
                        title = it.title,
                        airDate = it.airDate,
                        overview = it.overview?.ifBlank { null },
                        pictureUrl = it.images.firstOrNull()?.run { thumbnailUrl ?: remoteUrl },
                    )
                }.toSeasons(record.seasons.associate { it.seasonNumber to it.title }),
        ).withSuggestions(name, byNumber.map { it.remoteId.canonical })
    }

    /** The episode with the title of the file comes first, since its number is often counted differently. */
    private fun EpisodeOptions.withSuggestions(
        name: FileName,
        byNumber: List<String>,
    ): EpisodeOptions {
        val byTitle = name.title
            ?.let { title -> seasons.flatMap { it.episodes }.map { it to title.similarityTo(it.title) } }
            .orEmpty()
            .filter { (_, similarity) -> similarity >= MIN_SIMILARITY }
            .sortedByDescending { it.second }
            .take(MAX_SUGGESTIONS)
            .map { (episode) -> episode.remoteId }
        val shown = seasons.flatMap { season -> season.episodes.map { it.remoteId } }.toSet()
        val suggested = (byTitle + byNumber).distinct().filter { it in shown && it !in currentIds }
        return copy(suggestedIds = suggested.take(MAX_SUGGESTIONS))
    }

    private fun TitleKey.similarityTo(title: String): Double = episodeTitleKey(title)?.let { similarityTo(TitleKey(it)) } ?: 0.0

    private suspend fun findEpisodes(showId: MetadataId): List<Metadata> =
        metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE).filterNot { it.isFromFile || it.remoteId == null }

    /** The files of each episode. */
    private suspend fun findFiles(showId: MetadataId): Map<MetadataId, List<Pair<MediaLinkId, String>>> {
        val files = mediaLinkDao
            .findByRootMetadataIds(listOf(showId), ContentAccess.All)
            .filter { it.descriptor.isMediaFileLink() && it.metadataId != null }
            .associateBy { it.id }
        val additional = db
            .select(MEDIA_LINK_EPISODE.METADATA_ID, MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.ROOT_METADATA_ID.eq(showId))
            .fetchAsync()
            .await()
            .map { (episodeId, linkId) -> episodeId!! to linkId!! }
        val all = files.values.map { checkNotNull(it.metadataId) to it.id } + additional
        return all
            .mapNotNull { (episodeId, linkId) -> files[linkId]?.let { episodeId to (linkId to fileNameOf(it.filePath.orEmpty())) } }
            .groupBy({ it.first }, { it.second })
    }

    /** @property location The show that the file seems to belong to. */
    private class FileName(
        val show: String,
        val episode: EpisodeFile?,
        val title: TitleKey?,
        val location: Metadata?,
    )

    /** Also when it is matched with an episode. */
    private suspend fun isExtraFile(link: MediaLink): Boolean {
        val root = libraryDao.fetchDirectory(link.directoryId)?.let { showLocator.rootOf(it) } ?: return false
        return ExtraClassifier.classify(fs.getPath(link.filePath ?: return false), fs.getPath(root.filePath), link.mediaKind).extraType !=
            null
    }

    private suspend fun readName(link: MediaLink): FileName {
        val path = fs.getPath(link.filePath.orEmpty()).titleFile()
        val directory = libraryDao.fetchDirectory(link.directoryId)
        return FileName(
            show = directory?.let { showLocator.namesOfShow(it, path).firstOrNull()?.title } ?: path.nameWithoutExtension,
            episode = directory?.let { showLocator.parseEpisode(it, path) },
            title = episodeTitleKey(parser.episodeTitle(path.nameWithoutExtension))?.let(::TitleKey),
            location = link.rootMetadataId?.let { metadataDao.find(it) }
                ?: findMissingShow(link.id)
                ?: directory?.let { (showLocator.locate(it, path, renamedAt = null) as? ShowLocation.Linked)?.show },
        )
    }

    /** The show that doesn't have the episode of the file. */
    private suspend fun findMissingShow(id: MediaLinkId): Metadata? {
        val message = mediaLinkDao.findProblemMessage(id, ProblemCode.NEEDS_EPISODE) ?: return null
        val showId = MISSING_EPISODE.find(message)?.groupValues?.get(1) ?: return null
        return metadataDao.findByRemoteId(showId) ?: metadataDao.find(MetadataId(showId))
    }

    private fun Metadata.toOption(fileNames: List<String>): EpisodeOption? =
        EpisodeOption(
            remoteId = remoteId ?: id.value,
            seasonNumber = parentIndex ?: return null,
            number = index ?: return null,
            title = title.orEmpty(),
            airDate = firstAvailableAt,
            overview = overview?.ifBlank { null },
            fileNames = fileNames,
            metadataId = id,
        )

    /** Specials are last, like in the show. */
    private fun List<EpisodeOption>.toSeasons(names: Map<Int?, String?>): List<EpisodeOptionSeason> =
        groupBy { it.seasonNumber }
            .map { (number, episodes) ->
                val name = names[number]?.ifBlank { null } ?: if (number == 0) "Specials" else "Season $number"
                EpisodeOptionSeason(number, name, episodes.sortedBy { it.number })
            }.sortedWith(compareBy({ it.number == 0 }, { it.number }))

    private val Instant.year: Int get() = toLocalDateTime(TimeZone.UTC).year

    private companion object {
        const val MAX_SUGGESTIONS = 3

        /** Titles with other numbers are always below it. */
        const val MIN_SIMILARITY = 0.75
    }
}
