/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.db.TitleSearchDao
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_COMPANY
import anystream.db.tables.references.METADATA_COUNTRY
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.METADATA_KEYWORD
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.TAG
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.util.awaitRows
import anystream.metadata.core.networkKey
import anystream.models.CreditJob
import anystream.models.CreditType
import anystream.models.MediaType
import anystream.models.MetadataId
import org.jooq.DSLContext
import java.util.Locale

internal const val NETWORK_ID = "network:"
internal const val NETWORK_NAME = "network-name:"

/**
 * Whether a show has only the [name] of this network, as files and older metadata know no id. The same name with an id is
 * matched by that, or networks of several countries would be mixed.
 */
internal fun Map<String, String>.hasOnlyNetworkName(name: String): Boolean {
    val key = networkKey(name)
    return NETWORK_NAME + key in this && none { (facet, label) -> facet.startsWith(NETWORK_ID) && networkKey(label) == key }
}

private val TWO_LETTER_CODES by lazy { Locale.getISOLanguages().associateBy { Locale.of(it).isO3Language } }

private val NO_LANGUAGES = setOf("und", "zxx", "mul", "mis")

/** Null for what isn't a language, like the codes of titles without one. */
private fun findLanguage(code: String): Pair<String, String>? {
    if (code == "cn") return code to "Cantonese"
    val short = TWO_LETTER_CODES[code] ?: code
    val name = Locale.of(short).getDisplayLanguage(Locale.ENGLISH)
    return (short to name).takeUnless { short in NO_LANGUAGES || name.equals(short, ignoreCase = true) }
}

/** Null for codes that aren't countries anymore. */
private fun findCountry(code: String): String? =
    when (code) {
        "HK" -> "Hong Kong"
        "MO" -> "Macao"
        else -> Locale.of("", code).getDisplayCountry(Locale.ENGLISH).takeUnless { it == code }
    }

/** The provider has other genres for shows than for movies. */
private val SHOW_GENRES = mapOf(
    "action & adventure" to listOf("Action", "Adventure"),
    "sci-fi & fantasy" to listOf("Science Fiction", "Fantasy"),
    "war & politics" to listOf("War", "Politics"),
)

/** Build once per library pass. All episodes of a series share the same title-level attributes. */
internal suspend fun DSLContext.channelFacets(): Map<MetadataId, Map<String, String>> {
    val result = mutableMapOf<MetadataId, MutableMap<String, String>>()

    fun add(
        id: MetadataId?,
        key: String,
        label: String?,
    ) {
        if (id == null || label.isNullOrBlank() || label.length > 100 || key.length > 180) return
        result.getOrPut(id) { mutableMapOf() }[key] = label.trim()
    }
    selectFrom(METADATA_NETWORK).awaitRows { rows ->
        for (row in rows) {
            row.tmdbId?.let { add(row.metadataId, "$NETWORK_ID$it", row.name) }
            // Also with an id, as a channel can have been saved before it was known.
            add(row.metadataId, NETWORK_NAME + networkKey(row.name), row.name)
        }
    }
    selectFrom(METADATA_COUNTRY).awaitRows { rows ->
        rows.forEach { add(it.metadataId, "country:${it.code}", findCountry(it.code)) }
    }
    selectFrom(METADATA_KEYWORD).awaitRows { rows ->
        rows.forEach { add(it.metadataId, "keyword:${it.name}", it.name) }
    }
    selectFrom(TITLE_SEARCH_INFO).awaitRows { rows ->
        for (row in rows) {
            row.originalLanguage?.lowercase()?.takeIf { it.length in 2..3 }?.let(::findLanguage)?.let { (code, name) ->
                add(row.metadataId, "language:$code", name)
            }
        }
    }
    val titleIds = select(METADATA.ID)
        .from(METADATA)
        .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW))
        .awaitRows { rows -> rows.mapNotNull { it.value1() } }
    TitleSearchDao(this).findAnimeStates(titleIds).forEach { (id, state) -> if (state.isAnime) add(id, "theme:anime", "Anime") }
    select(METADATA_COMPANY.METADATA_ID, TAG.NAME)
        .from(METADATA_COMPANY)
        .join(TAG)
        .on(TAG.ID.eq(METADATA_COMPANY.COMPANY_ID))
        .awaitRows { rows ->
            rows.forEach { add(it.value1(), "studio:${it.value2()?.lowercase()}", it.value2()) }
        }
    select(METADATA.ID, METADATA_COLLECTION.REMOTE_ID, METADATA_COLLECTION.NAME)
        .from(METADATA_COLLECTION)
        .join(METADATA_COLLECTION_ITEM)
        .on(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(METADATA_COLLECTION.ID))
        .join(METADATA)
        .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
        .awaitRows { rows ->
            rows.forEach { add(it.value1(), "franchise:${it.value2()}", it.value3()) }
        }
    select(METADATA_CREDIT.METADATA_ID, METADATA_CREDIT.TYPE, METADATA_CREDIT.JOB, TAG.ID, TAG.TMDB_ID, TAG.NAME)
        .from(METADATA_CREDIT)
        .join(TAG)
        .on(TAG.ID.eq(METADATA_CREDIT.PERSON_ID))
        .join(METADATA)
        .on(METADATA.ID.eq(METADATA_CREDIT.METADATA_ID))
        .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW))
        .and(METADATA_CREDIT.TYPE.eq(CreditType.CAST).or(METADATA_CREDIT.JOB.`in`(CreditJob.DIRECTOR, CreditJob.CREATOR)))
        .awaitRows { rows ->
            for (row in rows) {
                val role = when {
                    row.value2() == CreditType.CAST -> "actor"
                    row.value3() == CreditJob.DIRECTOR -> "director"
                    else -> "creator"
                }
                val person = row.value5()?.let { "tmdb-$it" } ?: row.value4().toString()
                add(row.value1(), "$role:$person", row.value6())
            }
        }
    return result
}

internal fun titleFacets(
    known: Map<String, String>,
    genres: Set<String>,
    year: Int?,
    movie: Boolean,
    age: Int?,
): Map<String, String> =
    buildMap {
        putAll(known)
        if (movie) put("kind:movie", "Movies")
        // Anime is a theme, which not only the genre decides.
        genres
            .filterNot { it.equals("Anime", ignoreCase = true) }
            .flatMap { SHOW_GENRES[it.lowercase()] ?: listOf(it) }
            .forEach { put("genre:${it.lowercase()}", it) }
        year?.let {
            val decade = it / 10 * 10
            put("decade:$decade", "${decade}s")
        }
        if ("genre:animation" in keys) {
            val explicit = "keyword:adult animation" in keys || "keyword:adult cartoon" in keys
            val adultComedy = "keyword:adult humor" in keys || "keyword:adult comedy" in keys || "keyword:adult themes" in keys
            if (explicit || (adultComedy && age != null && age >= 16)) put("theme:adult-animation", "Adult Animation")
        }
    }
