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
package anystream.acquisition.importing

import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.db.EpisodePlace
import anystream.db.LibraryImportDao
import anystream.db.MetadataDao
import anystream.db.ReleaseOrderDao
import anystream.db.ShowOrder
import anystream.db.ShowOrderDao
import anystream.db.TitleSearchDao
import anystream.db.WantedTitleDao
import anystream.db.defaultNumber
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ReleaseOrderRow
import anystream.models.api.DEFAULT_EPISODE_ORDER
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** From the database, nothing is requested. */
@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<TitleLoader>(),
)
@Inject
class StoredTitleLoader(
    private val metadataDao: MetadataDao,
    private val showOrderDao: ShowOrderDao,
    private val wantedTitleDao: WantedTitleDao,
    private val importDao: LibraryImportDao,
    private val releaseOrderDao: ReleaseOrderDao,
    private val searchDao: TitleSearchDao,
) : TitleLoader {
    override suspend fun load(id: MetadataId): ImportTitle? {
        val metadata = metadataDao.find(id) ?: return null
        return when (metadata.mediaType) {
            MediaType.MOVIE -> loadMovie(metadata)
            MediaType.TV_SHOW -> loadShow(metadata)
            else -> null
        }
    }

    private suspend fun loadMovie(movie: Metadata): ImportTitle? {
        val provided = metadataDao.findAsProvided(movie)
        return ImportTitle(
            id = movie.id,
            kind = MediaKind.MOVIE,
            title = provided.title ?: return null,
            originalTitle = movie.originalTitle,
            year = provided.releaseDate?.year,
            collection = importDao.findCollectionName(movie.id),
            certification = movie.contentRating,
            imdbId = movie.imdbId,
            tmdbId = movie.tmdbId,
            runtime = movie.runtime,
        )
    }

    private suspend fun loadShow(show: Metadata): ImportTitle? {
        val provided = metadataDao.findAsProvided(show)
        val stored = metadataDao.findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
        val order = showOrderDao.find(show.id)
        val places = showOrderDao.findFilePlaces(show.id)
        val inFiles = if (places == null) stored.inDefaultOrder() else stored.inFileOrder(places)
        val confirmedOrder = wantedTitleDao.find(show.id)?.title?.confirmedOrder
        return ImportTitle(
            id = show.id,
            kind = MediaKind.TV,
            title = provided.title ?: return null,
            originalTitle = show.originalTitle,
            year = provided.releaseDate?.year,
            certification = show.contentRating,
            imdbId = show.imdbId,
            tmdbId = show.tmdbId,
            runtime = show.runtime,
            episodes = inFiles.toEpisodes(findSeasonTitles(show, order)),
            numbers = EpisodeNumbers(findOrders(stored, inFiles, order, releaseOrderDao.find(show.id)), confirmedOrder),
            tvdbId = searchDao.findInfo(show.id)?.tvdbId,
        )
    }

    /** The titles of seasons only fit when the files are numbered like what is shown. */
    private suspend fun findSeasonTitles(
        show: Metadata,
        order: ShowOrder,
    ): Map<Int, String> {
        if (order.files != order.applied) return emptyMap()
        val seasons = metadataDao.findAllByRootIdAndType(show.id, MediaType.TV_SEASON)
        return seasons.mapNotNull { season -> season.index?.let { index -> season.title?.let { index to it } } }.toMap()
    }

    /**
     * Those that the server knows without asking: the one of the files, the usual one, the one that is shown, and the one of the
     * sites when it was loaded.
     */
    private fun findOrders(
        stored: List<Metadata>,
        inFiles: List<PlacedEpisode>,
        order: ShowOrder,
        ofSites: ReleaseOrderRow?,
    ): List<NumberedOrder> {
        val shown = stored.mapNotNull { episode -> episode.placeAt(episode.parentIndex, episode.index) }
        val byId = stored.associateBy { it.id }
        val siteEpisodes = ofSites?.places.orEmpty().mapNotNull { place ->
            place.episodeId?.let { byId[it] }?.placeAt(place.season, place.number)
        }
        val known = siteEpisodes.map { it.season to it.number }.toSet()
        // An episode can also be gone since the order was loaded.
        val missing = ofSites
            ?.places
            .orEmpty()
            .map { it.season to it.number }
            .toSet() - known
        val orders = listOf(
            (order.files ?: DEFAULT_EPISODE_ORDER) to inFiles,
            DEFAULT_EPISODE_ORDER to stored.inDefaultOrder(),
            (order.applied ?: DEFAULT_EPISODE_ORDER) to shown,
        ).distinctBy { it.first }
        val siteOrder = ofSites?.orderId
        val all = if (siteOrder == null || orders.any { it.first == siteOrder }) orders else orders + (siteOrder to siteEpisodes)
        return all.map { (id, episodes) ->
            NumberedOrder(id, episodes.map(PlacedEpisode::toNumbered), missing.takeIf { id == siteOrder }.orEmpty())
        }
    }

    private fun List<PlacedEpisode>.toEpisodes(seasonTitles: Map<Int, String>): List<ImportEpisode> {
        val sorted = sortedWith(compareBy(PlacedEpisode::season, PlacedEpisode::number))
        val absolutes = sorted.filter { it.season > 0 }.withIndex().associate { (index, episode) -> episode.metadata.id to index + 1 }
        return sorted.map { episode ->
            ImportEpisode(
                id = episode.metadata.id,
                season = episode.season,
                number = episode.number,
                absolute = absolutes[episode.metadata.id],
                airDate = episode.metadata.releaseDate,
                title = episode.metadata.title,
                seasonTitle = seasonTitles[episode.season],
                runtime = episode.metadata.runtime,
            )
        }
    }
}

private class PlacedEpisode(
    val metadata: Metadata,
    val season: Int,
    val number: Int,
) {
    fun toNumbered() = NumberedEpisode(metadata.id, season, number, airDate = metadata.releaseDate, title = metadata.title)
}

private val Metadata.releaseDate: LocalDate? get() = firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.date

private fun Metadata.placeAt(
    season: Int?,
    number: Int?,
): PlacedEpisode? = if (season == null || number == null) null else PlacedEpisode(this, season, number)

private fun List<Metadata>.inDefaultOrder(): List<PlacedEpisode> =
    mapNotNull { episode -> episode.defaultNumber.let { episode.placeAt(it?.season, it?.episode) } }

/** Like a scan reads the names of the files. Episodes that the order doesn't have keep their usual number when it's free. */
private fun List<Metadata>.inFileOrder(places: List<EpisodePlace>): List<PlacedEpisode> {
    val byRemoteId = associateBy { it.remoteId }
    val placed = places
        .mapNotNull { place -> byRemoteId[place.remoteId]?.placeAt(place.season, place.episode) }
        .distinctBy { it.metadata.id }
    val ids = placed.map { it.metadata.id }.toSet()
    val taken = places.map { it.season to it.episode }.toSet()
    return placed + inDefaultOrder().filter { it.metadata.id !in ids && (it.season to it.number) !in taken }
}
