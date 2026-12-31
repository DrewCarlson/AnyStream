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

import anystream.db.tables.records.TitleAliasRecord
import anystream.db.tables.records.TitleSearchInfoRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TITLE_ALIAS
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TitleAliasRow
import anystream.models.TitleSearchInfoRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import kotlin.time.Instant

/** Not the official code, but the metadata has it. */
private const val CANTONESE = "cn"

/** The names that a movie or show has itself. */
class TitleNamesRow(
    val id: MetadataId,
    val title: String?,
    val originalTitle: String?,
    val firstAvailableAt: Instant?,
)

/** Names and ids of movies and shows that are only needed to search them. They come with the metadata. */
@SingleIn(ServerScope::class)
@Inject
class TitleSearchDao(
    private val db: DSLContext,
) {
    /** Null when the title wasn't refreshed since the server stores this. */
    suspend fun findInfo(metadataId: MetadataId): TitleSearchInfoRow? =
        db.selectFrom(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.METADATA_ID.eq(metadataId)).awaitFirstOrNullInto()

    /** An ISO 639 code, null when it isn't known. */
    suspend fun findOriginalLanguage(metadataId: MetadataId): String? =
        findInfo(metadataId)?.originalLanguage?.let { if (it == CANTONESE) "zh" else it }

    /** Of several titles, without those that have none. */
    suspend fun findInfos(metadataIds: Collection<MetadataId>): List<TitleSearchInfoRow> =
        db.selectFrom(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.METADATA_ID.`in`(metadataIds)).awaitInto()

    /** Of movies and shows, also of those without any metadata. */
    suspend fun findAnimeStates(metadataIds: Collection<MetadataId>): Map<MetadataId, AnimeState> = db.findAnimeStates(metadataIds)

    suspend fun isAnime(metadataId: MetadataId): Boolean = findAnimeStates(listOf(metadataId))[metadataId]?.isAnime == true

    /**
     * The voice actors are only known for anime, so they are asked for then, and not anymore for others.
     *
     * @param isAnime null for what the metadata says.
     */
    suspend fun chooseAnime(
        metadataId: MetadataId,
        isAnime: Boolean?,
    ) {
        db
            .insertInto(TITLE_SEARCH_INFO)
            .set(TITLE_SEARCH_INFO.METADATA_ID, metadataId)
            .set(TITLE_SEARCH_INFO.IS_ANIME, isAnime)
            .onConflict(TITLE_SEARCH_INFO.METADATA_ID)
            .doUpdate()
            .set(TITLE_SEARCH_INFO.IS_ANIME, isAnime)
            .awaitFirstOrNull()
        val casts = TitleCastDao(db)
        if (isAnime(metadataId)) casts.request(metadataId) else casts.delete(metadataId)
    }

    /** Without the title and the original one. */
    suspend fun findAliases(metadataId: MetadataId): List<TitleAliasRow> =
        db
            .selectFrom(TITLE_ALIAS)
            .where(TITLE_ALIAS.METADATA_ID.eq(metadataId))
            .orderBy(TITLE_ALIAS.TITLE)
            .awaitInto()

    /** Of all movies or all shows. */
    suspend fun findAllNames(type: MediaType): List<TitleNamesRow> =
        db
            .select(METADATA.ID, METADATA.TITLE, METADATA.ORIGINAL_TITLE, METADATA.FIRST_AVAILABLE_AT)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(type))
            .awaitInto()

    /** The same for their other names. */
    suspend fun findAllAliases(type: MediaType): List<TitleAliasRow> =
        db
            .select(TITLE_ALIAS.asterisk())
            .from(TITLE_ALIAS)
            .join(METADATA)
            .on(METADATA.ID.eq(TITLE_ALIAS.METADATA_ID))
            .where(METADATA.MEDIA_TYPE.eq(type))
            .awaitInto()
}

/** Part of the transaction that writes the metadata. What a person has chosen stays. */
fun DSLContext.replaceTitleSearch(
    info: TitleSearchInfoRow,
    aliases: List<TitleAliasRow>,
) {
    val isAnime = select(TITLE_SEARCH_INFO.IS_ANIME)
        .from(TITLE_SEARCH_INFO)
        .where(TITLE_SEARCH_INFO.METADATA_ID.eq(info.metadataId))
        .fetchOne()
        ?.value1()
    deleteFrom(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.METADATA_ID.eq(info.metadataId)).execute()
    insertInto(TITLE_SEARCH_INFO).set(TitleSearchInfoRecord(info.copy(isAnime = isAnime))).execute()
    deleteFrom(TITLE_ALIAS).where(TITLE_ALIAS.METADATA_ID.eq(info.metadataId)).execute()
    batchInsert(aliases.distinctBy { it.title }.map(::TitleAliasRecord)).execute()
}
