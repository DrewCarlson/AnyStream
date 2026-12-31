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
package anystream.metadata.core

import anystream.db.tables.records.MetadataCreditRecord
import anystream.db.tables.records.TagRecord
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.TAG
import anystream.db.transactionCoroutine
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.models.CreditJob
import anystream.models.CreditType
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.TagType
import anystream.util.ObjectId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL

internal class MetadataCreditsWriter(
    private val db: DSLContext,
    private val mutex: Mutex,
) {
    /**
     * @param keepsVoices whether a present cast with voice actors stays. The usual details of a title never have them, so they
     * would be gone until they are loaded again.
     */
    suspend fun replace(
        metadataId: MetadataId,
        credits: List<ProviderCredit>,
        keepsVoices: Boolean = false,
    ) = transaction { tx ->
        val isKept = keepsVoices && tx.hasVoices(metadataId)
        val isReplaced = METADATA_CREDIT.METADATA_ID.eq(metadataId)
        tx
            .deleteFrom(METADATA_CREDIT)
            .where(if (isKept) isReplaced.and(METADATA_CREDIT.TYPE.ne(CreditType.CAST)) else isReplaced)
            .execute()
        tx.insert(metadataId, if (isKept) credits.filter { it.type != ProviderCreditType.CAST } else credits)
    }

    /**
     * Replaces the cast with one that has voice actors, unless it can have less than the present one. A complete one without them takes
     * them away, as they belong to another title then.
     *
     * @return whether the cast is another one now.
     */
    suspend fun replaceCast(
        metadataId: MetadataId,
        cast: ProviderCast,
    ): Boolean =
        transaction { tx ->
            val hadVoices = tx.hasVoices(metadataId)
            val isUseful = if (hadVoices) cast.isComplete else cast.credits.any { it.isVoice }
            if (!isUseful || cast.credits.isEmpty()) return@transaction false
            val before = tx.findCast(metadataId)
            tx
                .deleteFrom(METADATA_CREDIT)
                .where(METADATA_CREDIT.METADATA_ID.eq(metadataId), METADATA_CREDIT.TYPE.eq(CreditType.CAST))
                .execute()
            tx.insert(metadataId, cast.credits)
            tx.findCast(metadataId) != before
        }

    private suspend fun <T> transaction(block: (DSLContext) -> T): T =
        mutex.withLock {
            db.transactionCoroutine { configuration -> block(DSL.using(configuration)) }
        }

    /** In the order in which it was saved, with what is shown of the people. */
    private fun DSLContext.findCast(metadataId: MetadataId): List<List<Any?>> =
        select(
            METADATA_CREDIT.PERSON_ID,
            METADATA_CREDIT.CHARACTER,
            METADATA_CREDIT.ORDER,
            METADATA_CREDIT.LANGUAGE,
            METADATA_CREDIT.CHARACTER_IDS,
            TAG.NAME,
            TAG.PROFILE_IMAGE_URL,
        ).from(METADATA_CREDIT)
            .join(TAG)
            .on(TAG.ID.eq(METADATA_CREDIT.PERSON_ID))
            .where(METADATA_CREDIT.METADATA_ID.eq(metadataId), METADATA_CREDIT.TYPE.eq(CreditType.CAST))
            .orderBy(METADATA_CREDIT.rowid())
            .fetch()
            .map { it.intoList() }

    private fun DSLContext.hasVoices(metadataId: MetadataId): Boolean =
        fetchExists(
            METADATA_CREDIT,
            METADATA_CREDIT.METADATA_ID.eq(metadataId),
            METADATA_CREDIT.TYPE.eq(CreditType.CAST),
            METADATA_CREDIT.LANGUAGE.isNotNull.or(METADATA_CREDIT.CHARACTER_IDS.isNotNull),
        )

    private fun DSLContext.insert(
        metadataId: MetadataId,
        credits: List<ProviderCredit>,
    ) {
        val known = credits.withIndex().filter { (_, credit) ->
            credit.personName.isNotBlank() && (credit.type != ProviderCreditType.CREW || credit.findJob() != null)
        }
        // Somebody who is in it with and without the TMDB id is one person then.
        val people = known.sortedBy { it.value.personTmdbId == null }.associate { it.index to savePerson(it.value) }
        val rows = known
            .map { (index, credit) ->
                val isCast = credit.type == ProviderCreditType.CAST
                MetadataCreditRecord(
                    personId = people.getValue(index),
                    metadataId = metadataId,
                    type = if (isCast) CreditType.CAST else CreditType.CREW,
                    character = if (isCast) credit.character.orEmpty() else null,
                    order = if (isCast) credit.order ?: index else null,
                    job = if (isCast) null else credit.findJob(),
                    language = credit.language,
                    characterIds = credit.characterIds.joinToString(",").ifEmpty { null },
                )
            }.distinctBy { listOf(it.personId, it.type, it.character, it.job, it.language) }
        if (rows.isNotEmpty()) batchInsert(rows).execute()
    }

    private fun ProviderCredit.findJob(): CreditJob? =
        CreditJob.entries.firstOrNull { it.name.equals(job?.replace(' ', '_'), ignoreCase = true) }

    private fun DSLContext.savePerson(credit: ProviderCredit): TagId {
        val existing = findPerson(credit)
        val personId = existing?.id ?: TagId(ObjectId.next())
        // Those of TMDB are used by all other titles.
        val keepsDetails = existing?.tmdbId != null && credit.personTmdbId == null
        val image = credit.profileImageUrl?.takeIf(String::isNotBlank)
        val values = mapOf(
            TAG.NAME to if (keepsDetails) existing.name else credit.personName,
            TAG.TMDB_ID to (credit.personTmdbId ?: existing?.tmdbId),
            TAG.ANILIST_ID to (credit.personAnilistId ?: existing?.anilistId),
            TAG.PROFILE_IMAGE_URL to if (keepsDetails) existing.profileImageUrl ?: image else image ?: existing?.profileImageUrl,
        )
        insertInto(TAG)
            .set(TAG.ID, personId)
            .set(TAG.TYPE, TagType.PERSON)
            .set(values)
            .onConflict(TAG.ID)
            .doUpdate()
            .set(values)
            .execute()
        if (credit.personTmdbId != null) credit.personAnilistId?.let { mergePeople(personId, it) }
        return personId
    }

    /** The provider has said who has this [anilistId], so nobody else has it. Those who are only known by it are the same person. */
    private fun DSLContext.mergePeople(
        personId: TagId,
        anilistId: Int,
    ) {
        val isOther = TAG.TYPE
            .eq(TagType.PERSON)
            .and(TAG.ANILIST_ID.eq(anilistId))
            .and(TAG.ID.ne(personId))
        val same = select(TAG.ID)
            .from(TAG)
            .where(isOther, TAG.TMDB_ID.isNull)
            .fetch()
            .mapNotNull { it.value1() }
        if (same.isNotEmpty()) {
            update(METADATA_CREDIT)
                .set(METADATA_CREDIT.PERSON_ID, personId)
                .where(METADATA_CREDIT.PERSON_ID.`in`(same))
                .execute()
            // Without an id, others with the same name would be taken for them.
            deleteFrom(TAG).where(TAG.ID.`in`(same)).execute()
        }
        update(TAG).setNull(TAG.ANILIST_ID).where(isOther).execute()
    }

    /** Somebody without any id is only known by the name, which others with an id can have too. */
    private fun DSLContext.findPerson(credit: ProviderCredit): TagRecord? {
        fun find(identity: Condition): TagRecord? =
            selectFrom(TAG)
                .where(TAG.TYPE.eq(TagType.PERSON), identity)
                .orderBy(TAG.TMDB_ID.asc().nullsLast())
                .limit(1)
                .fetchOne()

        val tmdbId = credit.personTmdbId
        val byAnilistId = credit.personAnilistId?.let(TAG.ANILIST_ID::eq)
        return when {
            // Another title can have had the person without this id.
            tmdbId != null -> find(TAG.TMDB_ID.eq(tmdbId)) ?: byAnilistId?.let { find(it.and(TAG.TMDB_ID.isNull)) }

            byAnilistId != null -> find(byAnilistId)

            else -> find(
                TAG.TMDB_ID.isNull
                    .and(TAG.ANILIST_ID.isNull)
                    .and(TAG.NAME.eq(credit.personName)),
            )
        }
    }
}
