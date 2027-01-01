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
package anystream.metadata.nfo

import anystream.metadata.core.ContentRating
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.networkKey
import anystream.models.TvNetwork
import anystream.models.api.MediaField
import anystream.models.isSameLanguage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** What an NFO file is about, by the name of its element. */
enum class NfoKind(
    val element: String,
) {
    MOVIE("movie"),
    SHOW("tvshow"),
    SEASON("season"),
    EPISODE("episodedetails"),
}

/** What an NFO file says about a title. It leaves everything open that is null or empty. */
@Serializable
data class NfoTitle(
    val title: String? = null,
    val originalTitle: String? = null,
    val sortTitle: String? = null,
    val tagline: String? = null,
    val overview: String? = null,
    val releaseDate: LocalDate? = null,
    val contentRating: String? = null,
    /** That gave the [contentRating]. */
    val contentRatingCountry: String? = null,
    val runtimeMinutes: Int? = null,
    /** The id of a YouTube video. */
    val trailerId: String? = null,
    val genres: List<String> = emptyList(),
    /** Of a show it is the network. */
    val companies: List<String> = emptyList(),
    val credits: List<ProviderCredit> = emptyList(),
    val ratings: List<ProviderRating> = emptyList(),
) {
    /** Whether this has a value for everything that [other] has one for. */
    internal fun covers(other: NfoTitle): Boolean = parts.containsAll(other.parts)

    private val parts: Set<String>
        get() = buildSet {
            addAll(fields.keys.map(MediaField::name))
            if (runtimeMinutes != null) add("runtime")
            if (trailerId != null) add("trailer")
            if (genres.isNotEmpty()) add("genres")
            if (companies.isNotEmpty()) add("companies")
            credits.mapTo(this) { "credits.${it.role}" }
            ratings.mapTo(this) { "ratings.${it.source}" }
        }

    /** The editable fields that it has, the way `provider_value` has them. */
    internal val fields: Map<MediaField, String>
        get() = buildMap {
            title?.let { put(MediaField.TITLE, it) }
            originalTitle?.let { put(MediaField.ORIGINAL_TITLE, it) }
            sortTitle?.let { put(MediaField.SORT_TITLE, it) }
            tagline?.let { put(MediaField.TAGLINE, it) }
            overview?.let { put(MediaField.OVERVIEW, it) }
            releasedAt?.let { put(MediaField.RELEASE_DATE, it.toString()) }
            ContentRating(contentRating, contentRatingCountry).encode()?.let { put(MediaField.CONTENT_RATING, it) }
        }

    internal val releasedAt: Instant? get() = releaseDate?.atStartOfDayIn(TimeZone.UTC)

    internal val tmdbPercent: Int? get() = ratings.firstOrNull { it.source == "tmdb" }?.let { (it.value * 10).roundToInt() }
}

/** A title in an NFO file. */
data class NfoEntry(
    val kind: NfoKind,
    val title: NfoTitle = NfoTitle(),
    val ids: ExternalIds = ExternalIds(),
    val year: Int? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
)

/** Everything in an NFO file, which can also be only a link to a title. */
data class Nfo(
    val entries: List<NfoEntry> = emptyList(),
    private val linkedIds: Map<NfoKind, ExternalIds> = emptyMap(),
) {
    fun find(kind: NfoKind): NfoEntry? = entries.firstOrNull { it.kind == kind }

    fun idsOf(kind: NfoKind): ExternalIds = (find(kind)?.ids ?: ExternalIds()).orElse(linkedIds[kind] ?: ExternalIds())
}

private val WRITING = setOf("WRITER", "STORY", "SCREENPLAY")

/** What has to be replaced as a whole. NFO files have no difference between the kinds of writing. */
private val ProviderCredit.role: String
    get() {
        if (type == ProviderCreditType.CAST) return "CAST"
        val job = job.orEmpty().uppercase().replace(' ', '_')
        return if (job in WRITING) "WRITING" else job
    }

/** The people of [nfo] in place of those with the same roles, who keep what is known about them. */
internal fun List<ProviderCredit>.withNfo(nfo: List<ProviderCredit>): List<ProviderCredit> {
    if (nfo.isEmpty()) return this
    val known = filter { it.personTmdbId != null || it.personAnilistId != null }.associateBy { it.personName.lowercase() }
    val roles = nfo.map { it.role }.toSet()
    return filterNot { it.role in roles } + nfo.map { credit ->
        val person = known[credit.personName.lowercase()]
        credit.copy(
            personTmdbId = person?.personTmdbId,
            personAnilistId = person?.personAnilistId,
            profileImageUrl = person?.profileImageUrl,
        )
    }
}

internal val NfoTitle.hasCast: Boolean get() = credits.any { it.type == ProviderCreditType.CAST }

/** NFO files have no place for the language, so every character would be there twice. */
internal fun List<ProviderCredit>.withoutDubs(originalLanguage: String?): List<ProviderCredit> {
    fun ProviderCredit.isOriginal() = language != null && isSameLanguage(language, originalLanguage)
    return if (any { it.isOriginal() }) filter { it.language == null || it.isOriginal() } else this
}

internal fun ProviderRecord.Movie.withNfo(nfo: NfoTitle?): ProviderRecord.Movie {
    if (nfo == null) return this
    return copy(
        title = nfo.title ?: title,
        originalTitle = nfo.originalTitle ?: originalTitle,
        sortTitle = nfo.sortTitle ?: sortTitle,
        overview = nfo.overview ?: overview,
        tagline = nfo.tagline ?: tagline,
        runtime = nfo.runtimeMinutes?.minutes ?: runtime,
        releaseDate = nfo.releasedAt ?: releaseDate,
        certification = nfo.contentRating ?: certification,
        certificationCountry = if (nfo.contentRating != null) nfo.contentRatingCountry else certificationCountry,
        tmdbRating = nfo.tmdbPercent ?: tmdbRating,
        genres = nfo.genres.ifEmpty { genres },
        companies = nfo.companies.ifEmpty { companies },
        credits = credits.withNfo(nfo.credits),
        ratings = nfo.ratings + ratings,
        trailerId = nfo.trailerId ?: trailerId,
    )
}

/** An NFO file has no ids and countries of networks, so those that the provider knows stay after the ones of [names]. */
internal fun List<TvNetwork>.withNamesFirst(names: List<String>): List<TvNetwork> {
    if (names.isEmpty()) return this
    val known = filter { it.tmdbId != null }
    val named = names.distinctBy(::networkKey).flatMap { name ->
        known.filter { networkKey(it.name) == networkKey(name) }.ifEmpty { listOf(TvNetwork(name)) }
    }
    return (named + known).distinct()
}

internal fun ProviderRecord.TvShow.withNfo(nfo: NfoTitle?): ProviderRecord.TvShow {
    if (nfo == null) return this
    return copy(
        title = nfo.title ?: title,
        originalTitle = nfo.originalTitle ?: originalTitle,
        sortTitle = nfo.sortTitle ?: sortTitle,
        overview = nfo.overview ?: overview,
        firstAirDate = nfo.releasedAt ?: firstAirDate,
        certification = nfo.contentRating ?: certification,
        certificationCountry = if (nfo.contentRating != null) nfo.contentRatingCountry else certificationCountry,
        tmdbRating = nfo.tmdbPercent ?: tmdbRating,
        genres = nfo.genres.ifEmpty { genres },
        networks = networks.withNamesFirst(nfo.companies),
        credits = credits.withNfo(nfo.credits),
        ratings = nfo.ratings + ratings,
        trailerId = nfo.trailerId ?: trailerId,
    )
}

/** Without its episodes. */
internal fun ProviderRecord.TvSeason.withNfo(nfo: NfoTitle?): ProviderRecord.TvSeason {
    if (nfo == null) return this
    return copy(
        title = nfo.title ?: title,
        overview = nfo.overview ?: overview,
        airDate = nfo.releasedAt ?: airDate,
    )
}

internal fun ProviderRecord.TvEpisode.withNfo(nfo: NfoTitle?): ProviderRecord.TvEpisode {
    if (nfo == null) return this
    return copy(
        title = nfo.title ?: title,
        overview = nfo.overview ?: overview,
        airDate = nfo.releasedAt ?: airDate,
        runtime = nfo.runtimeMinutes?.minutes ?: runtime,
        tmdbRating = nfo.tmdbPercent ?: tmdbRating,
        credits = credits.withNfo(nfo.credits),
    )
}
