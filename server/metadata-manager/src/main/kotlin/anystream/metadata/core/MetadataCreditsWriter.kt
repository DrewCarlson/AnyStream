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
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.TAG
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.models.CreditJob
import anystream.models.CreditType
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.TagType
import anystream.util.ObjectId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.jooq.impl.DSL

internal class MetadataCreditsWriter(
    private val db: DSLContext,
) {
    private val mutex = Mutex()

    suspend fun replace(
        metadataId: MetadataId,
        credits: List<ProviderCredit>,
    ) = mutex.withLock {
        withContext(Dispatchers.IO) {
            db.transaction { configuration ->
                val tx = DSL.using(configuration)
                tx.deleteFrom(METADATA_CREDIT).where(METADATA_CREDIT.METADATA_ID.eq(metadataId)).execute()
                val rows = credits
                    .mapIndexedNotNull { index, credit ->
                        if (credit.personName.isBlank()) return@mapIndexedNotNull null
                        val job = CreditJob.entries.firstOrNull { it.name.equals(credit.job?.replace(' ', '_'), ignoreCase = true) }
                        if (credit.type == ProviderCreditType.CREW && job == null) return@mapIndexedNotNull null
                        val identity = if (credit.personTmdbId != null) {
                            TAG.TMDB_ID.eq(credit.personTmdbId)
                        } else {
                            TAG.TMDB_ID.isNull.and(TAG.NAME.eq(credit.personName))
                        }
                        val existing = tx
                            .selectFrom(TAG)
                            .where(TAG.TYPE.eq(TagType.PERSON))
                            .and(identity)
                            .fetchAny()
                        val personId = existing?.id ?: TagId(ObjectId.next())
                        tx
                            .insertInto(TAG)
                            .set(TAG.ID, personId)
                            .set(TAG.TYPE, TagType.PERSON)
                            .set(TAG.NAME, credit.personName)
                            .set(TAG.TMDB_ID, credit.personTmdbId)
                            .set(TAG.PROFILE_IMAGE_URL, credit.profileImageUrl?.takeIf(String::isNotBlank) ?: existing?.profileImageUrl)
                            .onConflict(TAG.ID)
                            .doUpdate()
                            .set(TAG.NAME, credit.personName)
                            .set(TAG.PROFILE_IMAGE_URL, credit.profileImageUrl?.takeIf(String::isNotBlank) ?: existing?.profileImageUrl)
                            .execute()
                        MetadataCreditRecord(
                            personId = personId,
                            metadataId = metadataId,
                            type = if (credit.type == ProviderCreditType.CAST) CreditType.CAST else CreditType.CREW,
                            character = if (credit.type == ProviderCreditType.CAST) credit.character.orEmpty() else null,
                            order = if (credit.type == ProviderCreditType.CAST) credit.order ?: index else null,
                            job = if (credit.type == ProviderCreditType.CREW) job else null,
                        )
                    }.distinctBy { listOf(it.personId, it.type, it.character, it.job) }
                if (rows.isNotEmpty()) tx.batchInsert(rows).execute()
            }
        }
    }
}
