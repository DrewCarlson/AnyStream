/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.db.tables.records.MetadataCompanyRecord
import anystream.db.tables.records.MetadataCreditRecord
import anystream.db.tables.records.MetadataGenreRecord
import anystream.db.tables.records.TagRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COMPANY
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.db.util.*
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.CastCredit
import anystream.models.ContentAccess
import anystream.models.CreditType
import anystream.models.CrewCredit
import anystream.models.Genre
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.ProductionCompany
import anystream.models.Tag
import anystream.models.TagId
import anystream.models.TagType
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce

@SingleIn(ServerScope::class)
@Inject
class TagsDao(
    private val db: DSLContext,
) {
    suspend fun insertTag(
        name: String,
        type: TagType,
        tmdbId: Int?,
    ): TagId {
        val id = TagId(ObjectId.next())
        val record = TagRecord(id, name, tmdbId, type)
        val newTag: Tag = db.newRecordAsync(TAG, record)
        return newTag.id
    }

    suspend fun insertMetadataGenreLink(
        mediaId: MetadataId,
        genreId: TagId,
    ) {
        db
            .insertInto(METADATA_GENRE)
            .set(MetadataGenreRecord(mediaId, genreId))
            .awaitFirstOrNull()
    }

    suspend fun insertMetadataCompanyLink(
        mediaId: MetadataId,
        companyId: TagId,
    ) {
        db
            .insertInto(METADATA_COMPANY)
            .set(MetadataCompanyRecord(mediaId, companyId))
            .awaitFirstOrNull()
    }

    suspend fun insertCredits(credits: List<MetadataCredit>) {
        db
            .insertInto(METADATA_CREDIT)
            .set(credits.map(::MetadataCreditRecord))
            .awaitFirstOrNull()
    }

    suspend fun findGenresForMetadata(metadataId: MetadataId): List<Genre> {
        return db
            .select(TAG)
            .from(TAG)
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.GENRE_ID.eq(TAG.ID))
            .where(METADATA_GENRE.METADATA_ID.eq(metadataId))
            .and(TAG.TYPE.eq(TagType.GENRE))
            .awaitInto<Tag>()
            .map {
                Genre(
                    id = it.id,
                    name = it.name,
                    tmdbId = it.tmdbId,
                )
            }
    }

    suspend fun findCompaniesForMetadata(metadataId: MetadataId): List<ProductionCompany> {
        return db
            .select(TAG)
            .from(TAG)
            .join(METADATA_COMPANY)
            .on(METADATA_COMPANY.COMPANY_ID.eq(TAG.ID))
            .where(METADATA_COMPANY.METADATA_ID.eq(metadataId))
            .and(TAG.TYPE.eq(TagType.COMPANY))
            .awaitInto<Tag>()
            .map {
                ProductionCompany(
                    id = it.id,
                    name = it.name,
                    tmdbId = it.tmdbId,
                )
            }
    }

    suspend fun findCastAndCrewForMetadata(metadataId: MetadataId): Pair<List<CastCredit>, List<CrewCredit>> {
        return findCastAndCrewForMetadata(listOf(metadataId))
    }

    suspend fun findCastAndCrewForMetadata(metadataIds: List<MetadataId>): Pair<List<CastCredit>, List<CrewCredit>> {
        val cast = mutableListOf<CastCredit>()
        val crew = mutableListOf<CrewCredit>()
        db
            .select(METADATA_CREDIT, TAG)
            .from(METADATA_CREDIT)
            .join(TAG)
            .on(
                METADATA_CREDIT.PERSON_ID
                    .eq(TAG.ID)
                    .and(TAG.TYPE.eq(TagType.PERSON)),
            ).run {
                if (metadataIds.size == 1) {
                    where(METADATA_CREDIT.METADATA_ID.eq(metadataIds.first()))
                } else {
                    where(METADATA_CREDIT.METADATA_ID.`in`(metadataIds))
                }
            }.orderBy(METADATA_CREDIT.ORDER.asc(), METADATA_CREDIT.rowid())
            .fetchAsync()
            .thenApplyAsync { records ->
                records.forEach { (credit, tag) ->
                    val person = tag.toPerson()
                    when (credit.type) {
                        CreditType.CAST -> CastCredit(
                            person = person,
                            character = credit.character!!,
                            order = credit.order!!,
                            language = credit.language,
                            characterIds = credit.characterIds
                                .orEmpty()
                                .split(',')
                                .filter(String::isNotBlank),
                        ).run(cast::add)

                        CreditType.CREW -> CrewCredit(
                            person = person,
                            job = credit.job!!,
                        ).run(crew::add)
                    }
                }
            }.await()

        // An episode can have somebody of the show again, without the language.
        val voices = cast.filter { it.language != null }.map { it.person.id to it.character }.toSet()
        return Pair(
            cast
                .filter { it.language != null || (it.person.id to it.character) !in voices }
                .distinctBy { Triple(it.person.id, it.character, it.language) },
            crew.distinctBy { it.person.id to it.job },
        )
    }

    suspend fun findPerson(personId: TagId): Person? {
        return db
            .selectFrom(TAG)
            .where(TAG.ID.eq(personId))
            .and(TAG.TYPE.eq(TagType.PERSON))
            .awaitFirstOrNull()
            ?.toPerson()
    }

    /** Whether a person has a part in anything that the user can see. */
    suspend fun isPersonVisible(
        personId: TagId,
        access: ContentAccess,
    ): Boolean {
        if (!access.isLimited) return true
        return db
            .selectOne()
            .from(METADATA_CREDIT)
            .join(METADATA)
            .on(METADATA.ID.eq(METADATA_CREDIT.METADATA_ID))
            .where(METADATA_CREDIT.PERSON_ID.eq(personId), access.allowsTitle())
            .limit(1)
            .awaitFirstOrNull() != null
    }

    /** What a person did in movies and shows, with the credits of episodes given to their show. */
    suspend fun findTitleCredits(personId: TagId): List<MetadataCredit> {
        val titleId = coalesce(METADATA.ROOT_ID, METADATA.ID)
        return db
            .select(titleId, METADATA_CREDIT.TYPE, METADATA_CREDIT.CHARACTER, METADATA_CREDIT.ORDER, METADATA_CREDIT.JOB)
            .from(METADATA_CREDIT)
            .join(METADATA)
            .on(METADATA.ID.eq(METADATA_CREDIT.METADATA_ID))
            .where(METADATA_CREDIT.PERSON_ID.eq(personId))
            .orderBy(METADATA_CREDIT.ORDER)
            .fetchAsync()
            .await()
            .map { (metadataId, type, character, order, job) ->
                MetadataCredit(personId, metadataId!!, type!!, character, order, job)
            }
    }

    suspend fun findPersonByTmdbId(tmdbId: Int): Person? = findByTmdbId(tmdbId, TagType.PERSON)

    suspend fun findGenreByTmdbId(tmdbId: Int): Genre? = findByTmdbId(tmdbId, TagType.GENRE)

    suspend fun findCompanyByTmdbId(tmdbId: Int): ProductionCompany? = findByTmdbId(tmdbId, TagType.COMPANY)

    private suspend inline fun <reified T> findByTmdbId(
        tmdbId: Int,
        type: TagType,
    ): T? {
        return db
            .selectFrom(TAG)
            .where(TAG.TMDB_ID.eq(tmdbId))
            .and(TAG.TYPE.eq(type))
            .awaitFirstOrNullInto()
    }
}

private fun TagRecord.toPerson() = Person(id = id, name = name, tmdbId = tmdbId, hasPicture = profileImageUrl != null)
