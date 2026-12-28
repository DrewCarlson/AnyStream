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

import anystream.db.tables.records.BlockedReleaseRecord
import anystream.db.tables.references.BLOCKED_RELEASE
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.AcquisitionReason
import anystream.models.BlockedReleaseRow
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** @property title of the movie or show, null when the release is blocked for all of them. */
class BlockedReleaseEntry(
    val release: BlockedReleaseRow,
    val title: String?,
)

class BlockedReleasePage(
    val releases: List<BlockedReleaseEntry>,
    val nextCursor: Int?,
)

/**
 * The entry for a torrent or a release with this name. Of several reasons, it's the one that nobody can ignore.
 *
 * @receiver what [BlockedReleaseDao.findFor] has found.
 */
fun Collection<BlockedReleaseRow>.findBlocking(
    infoHash: String?,
    releaseTitle: String,
): BlockedReleaseRow? =
    filter {
        if (it.infoHash != null && infoHash != null) {
            it.infoHash.equals(infoHash, ignoreCase = true)
        } else {
            it.releaseTitle.equals(releaseTitle, ignoreCase = true)
        }
    }.maxByOrNull { it.reason == AcquisitionReason.DANGEROUS_FILE }

/** Releases that aren't downloaded again. [AcquisitionDao.move] adds those that were downloaded before. */
@SingleIn(ServerScope::class)
@Inject
class BlockedReleaseDao(
    private val db: DSLContext,
) {
    /**
     * The newest first, without those that have expired.
     *
     * @param before the cursor of the page before.
     */
    suspend fun find(
        access: ContentAccess,
        limit: Int,
        now: Instant,
        before: Int? = null,
    ): BlockedReleasePage {
        val releases = db
            .select(BLOCKED_RELEASE, METADATA.TITLE)
            .from(BLOCKED_RELEASE)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(BLOCKED_RELEASE.METADATA_ID))
            .where(isBlocked(now), access.allowsRelease(), before?.let(BLOCKED_RELEASE.ID::lt) ?: noCondition())
            .orderBy(BLOCKED_RELEASE.ID.desc())
            .limit(limit + 1)
            .fetchAsync()
            .await()
            .map { (release, title) -> BlockedReleaseEntry(release.into(BlockedReleaseRow::class.java), title) }
        val page = releases.take(limit)
        return BlockedReleasePage(
            page,
            page
                .lastOrNull()
                ?.release
                ?.id
                ?.takeIf { releases.size > limit },
        )
    }

    /** What is blocked for the movie or show, or for all of them. */
    suspend fun findFor(
        metadataId: MetadataId?,
        protocol: DownloadProtocol,
        now: Instant,
    ): List<BlockedReleaseRow> {
        val isForTitle = metadataId?.let { BLOCKED_RELEASE.METADATA_ID.eq(it) }
        return db
            .selectFrom(BLOCKED_RELEASE)
            .where(
                isBlocked(now),
                BLOCKED_RELEASE.PROTOCOL.eq(protocol),
                BLOCKED_RELEASE.METADATA_ID.isNull.or(isForTitle ?: noCondition()),
            ).awaitInto()
    }

    /** Whether a torrent or a release with this name is blocked for the title, or for all of them. */
    suspend fun findBlocking(
        metadataId: MetadataId?,
        protocol: DownloadProtocol,
        infoHash: String?,
        releaseTitle: String,
        now: Instant,
    ): BlockedReleaseRow? = findFor(metadataId, protocol, now).findBlocking(infoHash, releaseTitle)

    /** For all titles. */
    suspend fun findAll(now: Instant): List<BlockedReleaseRow> = db.selectFrom(BLOCKED_RELEASE).where(isBlocked(now)).awaitInto()

    /** Blocks one that was never downloaded. The id is ignored. */
    suspend fun add(release: BlockedReleaseRow) = db.transactionCoroutine { it.dsl().addBlocked(release) }

    /** Returns false when it doesn't exist or the user can't see it. */
    suspend fun delete(
        id: Int,
        access: ContentAccess,
    ): Boolean =
        db
            .deleteFrom(BLOCKED_RELEASE)
            .where(BLOCKED_RELEASE.ID.eq(id), access.allowsRelease())
            .awaitFirstOrNull() == 1

    suspend fun deleteExpired(now: Instant) {
        db.deleteFrom(BLOCKED_RELEASE).where(BLOCKED_RELEASE.EXPIRES_AT.le(now)).awaitFirstOrNull()
    }

    private fun isBlocked(now: Instant): Condition = BLOCKED_RELEASE.EXPIRES_AT.isNull.or(BLOCKED_RELEASE.EXPIRES_AT.gt(now))

    private fun ContentAccess.allowsRelease(): Condition = allowsDownload(BLOCKED_RELEASE.LIBRARY_ID, BLOCKED_RELEASE.METADATA_ID)
}

/** Takes the place of an earlier entry for the same. */
internal suspend fun DSLContext.addBlocked(release: BlockedReleaseRow) {
    val hash = release.infoHash
    val isSame = listOf(
        release.metadataId?.let(BLOCKED_RELEASE.METADATA_ID::eq) ?: BLOCKED_RELEASE.METADATA_ID.isNull,
        BLOCKED_RELEASE.PROTOCOL.eq(release.protocol),
        if (hash == null) {
            BLOCKED_RELEASE.INFO_HASH.isNull.and(BLOCKED_RELEASE.RELEASE_TITLE.equalIgnoreCase(release.releaseTitle))
        } else {
            BLOCKED_RELEASE.INFO_HASH.equalIgnoreCase(hash)
        },
    )
    val isForGood = selectOne().from(BLOCKED_RELEASE).where(isSame + BLOCKED_RELEASE.EXPIRES_AT.isNull).awaitFirstOrNull() != null
    deleteFrom(BLOCKED_RELEASE).where(isSame).awaitFirstOrNull()
    val record = BlockedReleaseRecord(if (isForGood) release.copy(expiresAt = null) else release)
    record.reset(BLOCKED_RELEASE.ID)
    insertInto(BLOCKED_RELEASE).set(record).awaitFirstOrNull()
}
