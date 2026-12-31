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

import anystream.db.tables.records.QualityProfileRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.POLICY_ASSIGNMENT
import anystream.db.tables.references.QUALITY_PROFILE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.api.PolicyUse
import anystream.models.normalizeLanguage
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@Inject
class QualityProfileDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<QualityProfileRow> = db.selectFrom(QUALITY_PROFILE).orderBy(QUALITY_PROFILE.ID).awaitInto()

    suspend fun find(id: QualityProfileId): QualityProfileRow? =
        db.selectFrom(QUALITY_PROFILE).where(QUALITY_PROFILE.ID.eq(id)).awaitFirstOrNullInto()

    suspend fun findDefault(): QualityProfileRow? =
        db.selectFrom(QUALITY_PROFILE).where(QUALITY_PROFILE.IS_DEFAULT.eq(true)).awaitFirstOrNullInto()

    /** What titles get that don't have their own policy. The second versions are missing when there are none. */
    suspend fun findAssignments(): Map<PolicyUse, QualityProfileId> =
        db
            .select(POLICY_ASSIGNMENT.USED_FOR, POLICY_ASSIGNMENT.PROFILE_ID)
            .from(POLICY_ASSIGNMENT)
            .fetchAsync()
            .await()
            .mapNotNull { record -> PolicyUse.entries.find { it.name == record.value1() }?.let { it to record.value2()!! } }
            .toMap()

    /**
     * Changes these and leaves the others. The one for movies is also the default, which is all that older apps know.
     *
     * @return false when one of the profiles doesn't exist. Nothing changes then.
     */
    suspend fun assign(assignments: Map<PolicyUse, QualityProfileId?>): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val ids = assignments.values.filterNotNull().toSet()
            if (tx.fetchCountAsync(QUALITY_PROFILE, QUALITY_PROFILE.ID.`in`(ids)) != ids.size) return@transactionCoroutine false
            assignments.forEach { (use, id) -> tx.assign(use, id) }
            assignments[PolicyUse.MOVIES]?.let { tx.makeDefault(it) }
            true
        }

    /** For everything that isn't a second version, as older apps mean it. Returns false when it doesn't exist. */
    suspend fun setDefault(id: QualityProfileId): Boolean =
        assign(mapOf(PolicyUse.MOVIES to id, PolicyUse.SHOWS to id, PolicyUse.ANIME to id))

    private suspend fun DSLContext.assign(
        use: PolicyUse,
        id: QualityProfileId?,
    ) {
        deleteFrom(POLICY_ASSIGNMENT).where(POLICY_ASSIGNMENT.USED_FOR.eq(use.name)).awaitFirstOrNull()
        if (id == null) return
        insertInto(POLICY_ASSIGNMENT)
            .set(POLICY_ASSIGNMENT.USED_FOR, use.name)
            .set(POLICY_ASSIGNMENT.PROFILE_ID, id)
            .awaitFirstOrNull()
    }

    private suspend fun DSLContext.makeDefault(id: QualityProfileId) {
        // There can't be two at any time, not even within one statement.
        update(QUALITY_PROFILE).set(QUALITY_PROFILE.IS_DEFAULT, false).where(QUALITY_PROFILE.IS_DEFAULT.eq(true)).awaitFirstOrNull()
        update(QUALITY_PROFILE).set(QUALITY_PROFILE.IS_DEFAULT, true).where(QUALITY_PROFILE.ID.eq(id)).awaitFirstOrNull()
    }

    /** What titles of this kind get, or the default. */
    suspend fun findFor(use: PolicyUse): QualityProfileRow = findAssignments()[use]?.let { find(it) } ?: findDefault() ?: findAll().first()

    /** The same for a movie or show that the server has. */
    suspend fun findForTitle(id: MetadataId): QualityProfileRow = findForTitles(listOf(id)).getValue(id)

    suspend fun findForTitles(ids: Collection<MetadataId>): Map<MetadataId, QualityProfileRow> {
        if (ids.isEmpty()) return emptyMap()
        val movies = ids
            .distinct()
            .chunked(WANTED_QUERY_IDS)
            .flatMap { some ->
                db
                    .select(METADATA.ID)
                    .from(METADATA)
                    .where(METADATA.ID.`in`(some), METADATA.MEDIA_TYPE.eq(MediaType.MOVIE))
                    .awaitInto<MetadataId>()
            }.toSet()
        val anime = db.findAnimeStates(ids).filterValues { it.isAnime }.keys
        val profiles = PolicyUse.entries.associateWith { findFor(it) }
        return ids.associateWith { id ->
            val use = when (id) {
                in anime -> PolicyUse.ANIME
                in movies -> PolicyUse.MOVIES
                else -> PolicyUse.SHOWS
            }
            profiles.getValue(use)
        }
    }

    /** How many movies and shows have a version with each profile. Those without any are missing. */
    suspend fun countTitles(): Map<QualityProfileId, Int> {
        val count = countDistinct(WANTED_VERSION.METADATA_ID)
        return db
            .select(WANTED_VERSION.QUALITY_PROFILE_ID, count)
            .from(WANTED_VERSION)
            .groupBy(WANTED_VERSION.QUALITY_PROFILE_ID)
            .fetchAsync()
            .await()
            .associate { it.value1()!! to it.value2() }
    }

    /** What policies mean by the language of the server, as an ISO 639-2/T code. */
    suspend fun findServerLanguage(): String? = normalizeLanguage(SettingsDao(db).get(ServerSettings.Language))

    /** Adds or replaces it. When it's the default, no other one is anymore. */
    suspend fun save(profile: QualityProfileRow) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (profile.isDefault) {
                tx
                    .update(QUALITY_PROFILE)
                    .set(QUALITY_PROFILE.IS_DEFAULT, false)
                    .where(QUALITY_PROFILE.ID.ne(profile.id))
                    .awaitFirstOrNull()
            }
            val record = QualityProfileRecord(profile)
            val updated = tx
                .update(QUALITY_PROFILE)
                .set(record)
                .where(QUALITY_PROFILE.ID.eq(profile.id))
                .awaitFirstOrNull()
            if (updated != 1) tx.insertInto(QUALITY_PROFILE).set(record).awaitFirstOrNull()
        }
    }

    /**
     * Compares the files from before with its policy as well, which can replace them from now on.
     *
     * @return false when it doesn't exist or has no policy.
     */
    suspend fun replaceOlderFiles(
        id: QualityProfileId,
        now: Instant,
    ): Boolean =
        db
            .update(QUALITY_PROFILE)
            .setNull(QUALITY_PROFILE.POLICY_SAVED_AT)
            .set(QUALITY_PROFILE.POLICY_REPLACED_AT, now)
            .where(QUALITY_PROFILE.ID.eq(id), QUALITY_PROFILE.POLICY.isNotNull)
            .awaitFirstOrNull() == 1

    /** Returns false when it doesn't exist, is the default, is used by a title or is what new ones get. */
    suspend fun delete(id: QualityProfileId): Boolean =
        db
            .deleteFrom(QUALITY_PROFILE)
            .where(QUALITY_PROFILE.ID.eq(id), QUALITY_PROFILE.IS_DEFAULT.eq(false))
            .and(notExists(selectOne().from(WANTED_VERSION).where(WANTED_VERSION.QUALITY_PROFILE_ID.eq(id))))
            .and(notExists(selectOne().from(POLICY_ASSIGNMENT).where(POLICY_ASSIGNMENT.PROFILE_ID.eq(id))))
            .awaitFirstOrNull() == 1
}
