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
package anystream.service.plugins

import anystream.commands.WorkerOutcome
import anystream.commands.map
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.bestMatch
import anystream.metadata.core.fetchImage
import anystream.metadata.core.isWebAddress
import anystream.metadata.core.readPicture
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.RemoteId
import anystream.models.TvNetwork
import anystream.plugin.api.Episode
import anystream.plugin.api.Person
import anystream.plugin.api.PersonRole
import anystream.plugin.api.Picture
import anystream.plugin.api.PictureType
import anystream.plugin.api.Season
import anystream.plugin.api.Title
import anystream.plugin.api.TitleKind
import anystream.plugin.api.TitleMatch
import anystream.plugin.api.TitleQuery
import io.ktor.client.HttpClient
import java.time.LocalDate
import kotlin.time.Instant
import anystream.plugin.api.MetadataProvider as PluginMetadataProvider

/** Without hyphens and colons, which separate the parts of a [RemoteId]. */
private val TITLE_ID = Regex("[A-Za-z0-9._]{1,200}")
private const val SECONDS_PER_DAY = 86_400L

/** How many search results are loaded to compare their ids. */
private const val MAX_CANDIDATES = 5

/** Lets the server use the [provider] of a plugin like its own. */
internal class PluginMetadata(
    private val pluginId: String,
    private val name: String,
    private val provider: PluginMetadataProvider,
    kinds: Set<TitleKind>,
    private val runner: PluginRunner,
    private val http: HttpClient,
) : MetadataProvider {
    override val id = ProviderId(pluginId)

    override val mediaKinds: Set<MediaKind> = kinds.mapTo(mutableSetOf()) { it.toMediaKind() }

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        val kind = query.mediaKind.toTitleKind() ?: return WorkerOutcome.Failure.UnsupportedMediaKind
        val remoteId = query.remoteId
        val externalIds = query.externalIds
        val text = query.text
        return attempt("Title search") {
            when {
                query.relatedTo != null -> {
                    emptyList()
                }

                remoteId != null -> {
                    listOfNotNull(if (remoteId.provider == pluginId) load(remoteId)?.toMatch(query.mediaKind) else null)
                }

                text != null && externalIds != null -> {
                    listOfNotNull(findByIds(externalIds, kind, text, query))
                }

                text != null -> {
                    val matches = provider
                        .search(TitleQuery(kind, text).apply { year = query.year })
                        .map { it.toMatch(query.mediaKind) }
                    if (query.firstResultOnly) {
                        listOfNotNull(matches.bestMatch(text, query.year, ProviderMatch::title, ProviderMatch::year))
                    } else {
                        matches
                    }
                }

                else -> {
                    emptyList()
                }
            }
        }
    }

    /** Plugins only know their own ids, so those of the likeliest titles are compared. Only called in the plugin. */
    private suspend fun findByIds(
        ids: ExternalIds,
        kind: TitleKind,
        text: String,
        query: ProviderQuery,
    ): ProviderMatch? =
        provider
            .search(TitleQuery(kind, text).apply { year = query.year })
            .take(MAX_CANDIDATES)
            .firstNotNullOfOrNull { match ->
                load(remoteId(query.mediaKind, match.id))?.takeIf { title ->
                    (ids.tmdb != null && title.tmdbId == ids.tmdb) || (ids.imdb != null && title.imdbId == ids.imdb)
                }
            }?.toMatch(query.mediaKind)

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> {
        if (remoteId.kind.toTitleKind() == null) return WorkerOutcome.Failure.UnsupportedMediaKind
        return when (val record = attempt("Title lookup") { load(remoteId)?.toRecord(remoteId.kind) }) {
            is WorkerOutcome.Failure -> {
                record
            }

            is WorkerOutcome.Success -> {
                record.value?.let { WorkerOutcome.Success(it) }
                    ?: WorkerOutcome.Failure.ParserFailure("The plugin couldn't find $remoteId")
            }
        }
    }

    /** Only called in the plugin. */
    private suspend fun load(remoteId: RemoteId): Title? {
        val title = remoteId.kind.toTitleKind()?.let { provider.load(it, remoteId.id) } ?: return null
        // The server would look for the title with the first id forever.
        require(title.id == remoteId.id) { "The title '${remoteId.id}' was returned with the id '${title.id}'" }
        return title
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
        when (val content = loadPicture(source)) {
            is WorkerOutcome.Failure -> {
                content
            }

            is WorkerOutcome.Success -> {
                readPicture(content.value)?.let { WorkerOutcome.Success(it) }
                    ?: WorkerOutcome.Failure.ParserFailure("${source.remoteUrl} isn't a supported image")
            }
        }

    private suspend fun loadPicture(source: ProviderImageSource): WorkerOutcome<ByteArray> =
        when (val content = attempt("Image download") { provider.loadPicture(source.remoteUrl) }) {
            is WorkerOutcome.Failure -> {
                content
            }

            is WorkerOutcome.Success -> {
                content.value?.let { WorkerOutcome.Success(it) } ?: http.fetchImage(source).map { it.bytes }
            }
        }

    /** Not only administrators see why the work of the library failed, and the text of a plugin could contain keys. */
    private suspend fun <T> attempt(
        work: String,
        block: suspend () -> T,
    ): WorkerOutcome<T> =
        try {
            WorkerOutcome.Success(runner.call(work, block))
        } catch (e: PluginException) {
            val cause = if (e.isForUsers) e else PluginException("The plugin $name failed. See Settings > Integrations.", cause = e)
            WorkerOutcome.Failure.ProviderFailure(pluginId, cause)
        }

    private fun remoteId(
        kind: MediaKind,
        id: String,
    ): RemoteId {
        require(TITLE_ID.matches(id)) { "The title ID '$id' isn't valid" }
        return RemoteId.parseOrThrow("$pluginId:${kind.name.lowercase()}:$id")
    }

    private fun TitleMatch.toMatch(kind: MediaKind) =
        ProviderMatch(
            providerId = this@PluginMetadata.id,
            remoteId = remoteId(kind, id),
            mediaKind = kind,
            title = name,
            year = year,
            overview = overview,
            images = listOfNotNull(posterUrl?.let { toWebPoster(it) }),
        )

    private fun Title.toMatch(kind: MediaKind) =
        ProviderMatch(
            providerId = this@PluginMetadata.id,
            remoteId = remoteId(kind, id),
            mediaKind = kind,
            title = name,
            year = year ?: releaseDate?.year,
            overview = overview,
            images = pictures.filter { it.type == PictureType.POSTER }.mapNotNull { toWebPoster(it.address) },
        )

    /** Browsers load them. */
    private fun toWebPoster(address: String): ProviderImageSource? =
        ProviderImageSource(address, ImageType.POSTER, hint = pluginId).takeIf { isWebAddress(address) }

    private fun Title.toRecord(kind: MediaKind): ProviderRecord {
        require(name.isNotBlank()) { "The title '$id' has no name" }
        val remoteId = remoteId(kind, id)
        val date = releaseDate ?: year?.let { LocalDate.of(it, 1, 1) }
        return if (kind == MediaKind.MOVIE) {
            ProviderRecord.Movie(
                remoteId = remoteId,
                title = name,
                originalTitle = originalName,
                sortTitle = sortName,
                year = year ?: releaseDate?.year,
                overview = overview,
                tagline = tagline,
                runtime = runtime,
                releaseDate = date?.toInstant(),
                certification = contentRating,
                certificationCountry = contentRatingCountry,
                tmdbId = tmdbId,
                imdbId = imdbId,
                genres = genres.toList(),
                companies = studios.toList(),
                credits = people.map { it.toCredit() },
                images = pictures.map { it.toSource() },
                ratings = ratings.map { ProviderRating(it.source, it.value, it.votes) },
                trailerId = trailerId,
            )
        } else {
            ProviderRecord.TvShow(
                remoteId = remoteId,
                title = name,
                originalTitle = originalName,
                sortTitle = sortName,
                overview = overview,
                status = isEnded?.let { if (it) "Ended" else "Continuing" },
                firstAirDate = date?.toInstant(),
                certification = contentRating,
                certificationCountry = contentRatingCountry,
                tmdbId = tmdbId,
                genres = genres.toList(),
                networks = listOfNotNull(network?.let(::TvNetwork)),
                credits = people.map { it.toCredit() },
                images = pictures.map { it.toSource() },
                ratings = ratings.map { ProviderRating(it.source, it.value, it.votes) },
                trailerId = trailerId,
                seasons = seasons.filter { it.number >= 0 }.distinctBy { it.number }.map { it.toRecord(remoteId) },
            )
        }
    }

    private fun Season.toRecord(showId: RemoteId): ProviderRecord.TvSeason {
        val seasonId = RemoteId.parseOrThrow("$showId-$number")
        return ProviderRecord.TvSeason(
            remoteId = seasonId,
            showRemoteId = showId,
            seasonNumber = number,
            title = name,
            overview = overview,
            airDate = airDate?.toInstant(),
            images = pictures.map { it.toSource() },
            episodes = episodes.filter { it.number >= 0 }.distinctBy { it.number }.map { it.toRecord(showId, seasonId, number) },
        )
    }

    private fun Episode.toRecord(
        showId: RemoteId,
        seasonId: RemoteId,
        season: Int,
    ) = ProviderRecord.TvEpisode(
        remoteId = RemoteId.parseOrThrow("$seasonId-$number"),
        showRemoteId = showId,
        seasonNumber = season,
        episodeNumber = number,
        title = name,
        overview = overview,
        airDate = airDate?.toInstant(),
        runtime = runtime,
        credits = people.map { it.toCredit() },
        images = pictures.map { it.toSource() },
    )

    private fun Picture.toSource() =
        ProviderImageSource(
            remoteUrl = address,
            imageType = when (type) {
                PictureType.POSTER -> ImageType.POSTER
                PictureType.BACKDROP -> ImageType.BACKDROP
            },
            hint = pluginId,
        )
}

private fun Person.toCredit() =
    ProviderCredit(
        personName = name,
        personTmdbId = tmdbId,
        type = if (role == PersonRole.ACTOR) ProviderCreditType.CAST else ProviderCreditType.CREW,
        character = character,
        job = role.name.takeIf { role != PersonRole.ACTOR },
        profileImageUrl = pictureUrl?.takeIf(::isWebAddress),
    )

private fun LocalDate.toInstant(): Instant = Instant.fromEpochSeconds(toEpochDay() * SECONDS_PER_DAY)

private fun TitleKind.toMediaKind(): MediaKind =
    when (this) {
        TitleKind.MOVIE -> MediaKind.MOVIE
        TitleKind.TV_SHOW -> MediaKind.TV
    }

private fun MediaKind.toTitleKind(): TitleKind? =
    when (this) {
        MediaKind.MOVIE -> TitleKind.MOVIE
        MediaKind.TV -> TitleKind.TV_SHOW
        else -> null
    }
