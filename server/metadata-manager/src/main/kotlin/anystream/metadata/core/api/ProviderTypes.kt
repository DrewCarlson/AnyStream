package anystream.metadata.core.api

import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.RemoteId
import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

@JvmInline
@Serializable
value class ProviderId(val value: String)

@Serializable
data class ProviderQuery(
    val mediaKind: MediaKind,
    val text: String? = null,
    val remoteId: RemoteId? = null,
    val year: Int? = null,
    val firstResultOnly: Boolean = false,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
)

@Serializable
data class ProviderMatch(
    val providerId: ProviderId,
    val remoteId: RemoteId,
    val mediaKind: MediaKind,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    val images: List<ProviderImageSource> = emptyList(),
)

@Serializable
sealed interface ProviderRecord {

    val remoteId: RemoteId

    @Serializable
    data class Movie(
        override val remoteId: RemoteId,
        val title: String,
        val originalTitle: String? = null,
        val year: Int? = null,
        val overview: String? = null,
        val tagline: String? = null,
        val runtime: Duration? = null,
        val releaseDate: Instant? = null,
        val certification: String? = null,
        val tmdbId: Int? = null,
        val imdbId: String? = null,
        val tmdbRating: Int? = null,
        val genres: List<String> = emptyList(),
        val companies: List<String> = emptyList(),
        val credits: List<ProviderCredit> = emptyList(),
        val images: List<ProviderImageSource> = emptyList(),
    ) : ProviderRecord

    @Serializable
    data class TvShow(
        override val remoteId: RemoteId,
        val title: String,
        val overview: String? = null,
        val status: String? = null,
        val firstAirDate: Instant? = null,
        val lastAirDate: Instant? = null,
        val nextAirDate: Instant? = null,
        val certification: String? = null,
        val tmdbId: Int? = null,
        val tmdbRating: Int? = null,
        val genres: List<String> = emptyList(),
        val networks: List<String> = emptyList(),
        val credits: List<ProviderCredit> = emptyList(),
        val images: List<ProviderImageSource> = emptyList(),
        val seasons: List<TvSeason> = emptyList(),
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

@Serializable
data class ProviderCredit(
    val personName: String,
    val personTmdbId: Int? = null,
    val type: ProviderCreditType,
    val character: String? = null,
    val job: String? = null,
    val order: Int? = null,
    val profileImageUrl: String? = null,
)

@Serializable
enum class ProviderCreditType { CAST, CREW }

@Serializable
data class ProviderImageSource(
    val remoteUrl: String,
    val imageType: ImageType,
    val hint: String? = null,
)

class ProviderImageBytes(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
)
