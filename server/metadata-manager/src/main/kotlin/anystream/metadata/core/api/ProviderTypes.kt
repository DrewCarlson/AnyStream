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
package anystream.metadata.core.api

import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.TvNetwork
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderSource
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

@JvmInline
@Serializable
value class ProviderId(
    val value: String,
)

@Serializable
data class ProviderQuery(
    val mediaKind: MediaKind,
    val text: String? = null,
    val remoteId: RemoteId? = null,
    /** With them, only the title that has one of these ids is found. The [text] helps to find it. */
    val externalIds: ExternalIds? = null,
    val year: Int? = null,
    val firstResultOnly: Boolean = false,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    /** What the names of the files of a show tell about their episodes. Of several shows with one name, it is the one that has them. */
    val episodes: List<QueriedEpisode> = emptyList(),
    /** Only looks for another show with a related name that has the [episodes], as later seasons can be a show of their own. */
    val relatedTo: RemoteId? = null,
)

@Serializable
data class QueriedEpisode(
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val title: String? = null,
)

/** What other services call a title. */
@Serializable
data class ExternalIds(
    val tmdb: Int? = null,
    val imdb: String? = null,
    val tvdb: Int? = null,
) {
    val isEmpty: Boolean get() = this == ExternalIds()

    fun orElse(others: ExternalIds): ExternalIds = ExternalIds(tmdb ?: others.tmdb, imdb ?: others.imdb, tvdb ?: others.tvdb)
}

@Serializable
data class ProviderMatch(
    val providerId: ProviderId,
    val remoteId: RemoteId,
    val mediaKind: MediaKind,
    val title: String,
    /** In the main country of a movie. */
    val year: Int? = null,
    val overview: String? = null,
    val images: List<ProviderImageSource> = emptyList(),
    /** Of its first release anywhere, which is what the server shows once it has the title. Null when only the [year] is known. */
    val firstYear: Int? = null,
    /** The original title and those of other countries, which files can also have. */
    val otherTitles: List<String> = emptyList(),
    /** Whether the provider found no other title of the same name. */
    val isOnlyOfName: Boolean = false,
    /** Whether the show has the titles of the [ProviderQuery.episodes], which is more than a similar name can tell. */
    val isConfirmed: Boolean = false,
)

/** Another name of a title. @property language as the provider gives it. */
@Serializable
data class ProviderAlias(
    val title: String,
    val language: String? = null,
)

@Serializable
sealed interface ProviderRecord {
    val remoteId: RemoteId

    @Serializable
    data class Movie(
        override val remoteId: RemoteId,
        val title: String,
        val originalTitle: String? = null,
        val sortTitle: String? = null,
        val year: Int? = null,
        val overview: String? = null,
        val tagline: String? = null,
        val runtime: Duration? = null,
        val releaseDate: Instant? = null,
        /** Everything that is known about when it appears, and where. */
        val releaseDates: List<ProviderReleaseDate> = emptyList(),
        val certification: String? = null,
        /** That gave the [certification]. */
        val certificationCountry: String? = null,
        val tmdbId: Int? = null,
        val imdbId: String? = null,
        val tmdbRating: Int? = null,
        val genres: List<String> = emptyList(),
        val companies: List<String> = emptyList(),
        val credits: List<ProviderCredit> = emptyList(),
        val images: List<ProviderImageSource> = emptyList(),
        val ratings: List<ProviderRating> = emptyList(),
        /** The id of a YouTube video. */
        val trailerId: String? = null,
        val collection: ProviderCollection? = null,
        /** Similar titles, best first. */
        val recommendations: List<RemoteId> = emptyList(),
        /** As the provider gives it. */
        val originalLanguage: String? = null,
        /** Other names, which releases can have. */
        val aliases: List<ProviderAlias> = emptyList(),
        /** Null when the provider doesn't say it. The server then decides it by the language and the genres. */
        val isAnime: Boolean? = null,
        val keywords: List<String> = emptyList(),
        /** Codes of the countries that made it, not of those where it was released. Null when the provider only knows them later. */
        val countries: List<String>? = emptyList(),
    ) : ProviderRecord

    @Serializable
    data class TvShow(
        override val remoteId: RemoteId,
        val title: String,
        val originalTitle: String? = null,
        val sortTitle: String? = null,
        val overview: String? = null,
        val status: String? = null,
        val firstAirDate: Instant? = null,
        val lastAirDate: Instant? = null,
        val nextAirDate: Instant? = null,
        val certification: String? = null,
        /** That gave the [certification]. */
        val certificationCountry: String? = null,
        val tmdbId: Int? = null,
        val tmdbRating: Int? = null,
        val genres: List<String> = emptyList(),
        val networks: List<TvNetwork> = emptyList(),
        val credits: List<ProviderCredit> = emptyList(),
        val images: List<ProviderImageSource> = emptyList(),
        val ratings: List<ProviderRating> = emptyList(),
        /** The id of a YouTube video. */
        val trailerId: String? = null,
        /** Similar titles, best first. */
        val recommendations: List<RemoteId> = emptyList(),
        val seasons: List<TvSeason> = emptyList(),
        /** The id of the order that the [seasons] are arranged in, null for the default one. */
        val order: String? = null,
        /** Have to be shown with the [order]. */
        val orderSources: List<EpisodeOrderSource> = emptyList(),
        val imdbId: String? = null,
        val tvdbId: Int? = null,
        /** As the provider gives it. */
        val originalLanguage: String? = null,
        /** Other names, which releases can have. */
        val aliases: List<ProviderAlias> = emptyList(),
        /** Null when the provider doesn't say it. The server then decides it by the language and the genres. */
        val isAnime: Boolean? = null,
        val keywords: List<String> = emptyList(),
        /** Codes of the countries that made it, not of those where it was released. Null when the provider only knows them later. */
        val countries: List<String>? = emptyList(),
    ) : ProviderRecord

    @Serializable
    data class TvSeason(
        override val remoteId: RemoteId,
        val showRemoteId: RemoteId,
        val seasonNumber: Int,
        val title: String? = null,
        val overview: String? = null,
        val airDate: Instant? = null,
        val tmdbId: Int? = null,
        val images: List<ProviderImageSource> = emptyList(),
        val episodes: List<TvEpisode> = emptyList(),
    ) : ProviderRecord

    @Serializable
    data class TvEpisode(
        override val remoteId: RemoteId,
        val showRemoteId: RemoteId,
        val seasonNumber: Int,
        val episodeNumber: Int,
        val title: String,
        val overview: String? = null,
        val airDate: Instant? = null,
        val runtime: Duration? = null,
        val tmdbId: Int? = null,
        val tmdbRating: Int? = null,
        val credits: List<ProviderCredit> = emptyList(),
        val images: List<ProviderImageSource> = emptyList(),
    ) : ProviderRecord
}

/** The ways to arrange the episodes of a show. */
data class ProviderOrders(
    val default: ProviderOrder,
    val others: List<ProviderOrder>,
    /** Other titles of episodes, which files can also have. */
    val otherTitles: Map<RemoteId, String> = emptyMap(),
    val sources: List<EpisodeOrderSource> = emptyList(),
) {
    /** Null for one that the provider doesn't have anymore. */
    fun find(id: String): ProviderOrder? = others.firstOrNull { it.id == id } ?: others.firstOrNull { id in it.otherIds }
}

data class ProviderOrder(
    val id: String,
    val name: String,
    val kind: EpisodeOrderKind,
    val source: String,
    /** Without specials. */
    val seasonCount: Int,
    /** Without specials. */
    val episodeCount: Int,
    val episodes: List<ProviderOrderEpisode>,
    /** Of the same order at other places. */
    val otherIds: List<String> = emptyList(),
)

/** An order can count several episodes as one, which have the same number then. */
data class ProviderOrderEpisode(
    val seasonNumber: Int,
    val episodeNumber: Int,
    /** Null when the show itself doesn't have the episode, but only this order. */
    val remoteId: RemoteId?,
    /** Only of episodes without a [remoteId]. */
    val title: String? = null,
)

@Serializable
data class ProviderCredit(
    val personName: String,
    val personTmdbId: Int? = null,
    val type: ProviderCreditType,
    val character: String? = null,
    val job: String? = null,
    val order: Int? = null,
    val profileImageUrl: String? = null,
    /** For people without a [personTmdbId], and to recognize the others in titles where they don't have it. */
    val personAnilistId: Int? = null,
    /** What the person speaks, ISO 639-1. */
    val language: String? = null,
    /** Those with one in common play the same character. */
    val characterIds: List<Int> = emptyList(),
) {
    /** Whether more is known than who plays in the title. */
    val isVoice: Boolean get() = type == ProviderCreditType.CAST && (language != null || characterIds.isNotEmpty())
}

/** @property isComplete false when the voice actors are missing for now, but can be there later. */
data class ProviderCast(
    val credits: List<ProviderCredit>,
    val isComplete: Boolean,
)

@Serializable
enum class ProviderCreditType { CAST, CREW }

@Serializable
data class ProviderReleaseDate(
    val type: ReleaseDateType,
    val date: LocalDate,
    /** An ISO 3166-1 code, null when it isn't known. */
    val country: String? = null,
)

@Serializable
data class ProviderRating(
    val source: String,
    /** In the scale of the source. */
    val value: Double,
    val votes: Int? = null,
)

@Serializable
data class ProviderCollection(
    val remoteId: String,
    val name: String,
    val movies: List<RemoteId> = emptyList(),
)

@Serializable
data class ProviderImageSource(
    val remoteUrl: String,
    val imageType: ImageType,
    val hint: String? = null,
    /** A smaller version, for those who choose between several. */
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    /** Of the text in it, an ISO 639 code. Null when it has none or nobody knows. */
    val language: String? = null,
    /** Higher is better, in the scale of the provider. */
    val rating: Double? = null,
    /** Has to be shown with it. */
    val credit: String? = null,
)

class ProviderImageBytes(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
)
