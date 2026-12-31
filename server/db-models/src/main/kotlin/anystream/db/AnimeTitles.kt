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
package anystream.db

import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.util.awaitInto
import anystream.models.MetadataId
import anystream.models.TagType
import anystream.models.TitleSearchInfoRow
import kotlinx.coroutines.future.await
import org.jooq.DSLContext

/** The number of the genre in the metadata, whose name depends on the language. */
private const val ANIMATION = 16
private const val ANIMATION_NAME = "Animation"
private const val ANIME = "anime"
private val JAPANESE = setOf("ja", "jpn")

/** Whether a movie or show is anime, which decides about its sites, its numbers and its policy. */
data class AnimeState(
    val byMetadata: Boolean = false,
    /** What a person has chosen, null for what the metadata says. */
    val chosen: Boolean? = null,
) {
    val isAnime: Boolean get() = chosen ?: byMetadata
}

/** For movies and shows alike. This is the only place that decides it. Titles without any metadata have the default. */
internal suspend fun DSLContext.findAnimeStates(ids: Collection<MetadataId>): Map<MetadataId, AnimeState> =
    ids.distinct().chunked(WANTED_QUERY_IDS).fold(emptyMap()) { all, some -> all + findStates(some) }

private suspend fun DSLContext.findStates(ids: List<MetadataId>): Map<MetadataId, AnimeState> {
    val infos = selectFrom(TITLE_SEARCH_INFO)
        .where(TITLE_SEARCH_INFO.METADATA_ID.`in`(ids))
        .awaitInto<TitleSearchInfoRow>()
        .associateBy { it.metadataId }
    val genres = select(METADATA_GENRE.METADATA_ID, TAG.NAME, TAG.TMDB_ID)
        .from(METADATA_GENRE)
        .join(TAG)
        .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
        .where(METADATA_GENRE.METADATA_ID.`in`(ids), TAG.TYPE.eq(TagType.GENRE))
        .fetchAsync()
        .await()
        .groupBy({ it.value1()!! }, { it.value2() to it.value3() })
    return ids.associateWith { id ->
        val info = infos[id]
        val named = genres[id].orEmpty()
        // Its name depends on the language.
        val names = named.map { (name, number) -> if (number == ANIMATION) ANIMATION_NAME else name.orEmpty() }
        AnimeState(
            byMetadata = isAnimeByMetadata(info?.providerIsAnime, info?.originalLanguage, names),
            chosen = info?.isAnime,
        )
    }
}

/**
 * What the metadata provider says about a title, also about one that isn't stored.
 *
 * @param providerIsAnime null when it doesn't say it.
 */
fun isAnimeByMetadata(
    providerIsAnime: Boolean?,
    originalLanguage: String?,
    genres: Collection<String>,
): Boolean {
    fun has(name: String) = genres.any { it.equals(name, ignoreCase = true) }
    return providerIsAnime == true || has(ANIME) || (originalLanguage in JAPANESE && has(ANIMATION_NAME))
}
