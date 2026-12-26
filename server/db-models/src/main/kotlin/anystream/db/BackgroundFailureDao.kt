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

import anystream.db.tables.references.BACKGROUND_FAILURE
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.api.ActivityKind
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Instant

private const val CHUNK_SIZE = 500

/** More are of no use for anybody. */
private const val MAX_FAILURES = 500

/** A file of which something couldn't be prepared in the background. */
data class BackgroundFailure(
    val mediaLinkId: MediaLinkId,
    val filePath: String,
    val libraryName: String?,
    val message: String?,
    val failedAt: Instant,
)

/** The last failure of each file and kind of work, until it works or the file changes. */
@SingleIn(ServerScope::class)
@Inject
class BackgroundFailureDao(
    private val db: DSLContext,
) {
    /** Returns false when it is known already that this version of the file fails, or the file was removed. */
    suspend fun save(
        kind: ActivityKind,
        id: MediaLinkId,
        fileVersion: String,
        message: String?,
        failedAt: Instant = Clock.System.now(),
    ): Boolean {
        if (db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.ID.eq(id)) == 0) return false
        val isKnown = db.fetchCountAsync(
            BACKGROUND_FAILURE,
            BACKGROUND_FAILURE.KIND.eq(kind),
            BACKGROUND_FAILURE.MEDIA_LINK_ID.eq(id),
            BACKGROUND_FAILURE.FILE_VERSION.eq(fileVersion),
        ) > 0
        val time = failedAt.toEpochMilliseconds()
        db
            .insertInto(BACKGROUND_FAILURE)
            .set(BACKGROUND_FAILURE.KIND, kind)
            .set(BACKGROUND_FAILURE.MEDIA_LINK_ID, id)
            .set(BACKGROUND_FAILURE.FILE_VERSION, fileVersion)
            .set(BACKGROUND_FAILURE.MESSAGE, message)
            .set(BACKGROUND_FAILURE.FAILED_AT, time)
            .onConflict(BACKGROUND_FAILURE.KIND, BACKGROUND_FAILURE.MEDIA_LINK_ID)
            .doUpdate()
            .set(BACKGROUND_FAILURE.FILE_VERSION, fileVersion)
            .set(BACKGROUND_FAILURE.MESSAGE, message)
            .set(BACKGROUND_FAILURE.FAILED_AT, time)
            .awaitFirstOrNull()
        return !isKnown
    }

    suspend fun delete(
        kind: ActivityKind,
        ids: Collection<MediaLinkId>,
    ) {
        ids.chunked(CHUNK_SIZE).forEach { chunk ->
            db
                .deleteFrom(BACKGROUND_FAILURE)
                .where(BACKGROUND_FAILURE.KIND.eq(kind), BACKGROUND_FAILURE.MEDIA_LINK_ID.`in`(chunk))
                .awaitFirstOrNull()
        }
    }

    suspend fun findIds(kind: ActivityKind): List<MediaLinkId> =
        db
            .select(BACKGROUND_FAILURE.MEDIA_LINK_ID)
            .from(BACKGROUND_FAILURE)
            .where(BACKGROUND_FAILURE.KIND.eq(kind))
            .fetchAsync()
            .await()
            .map { it.value1()!! }

    /** The newest first, without files that are missing or that a scan found in another version. */
    suspend fun find(kind: ActivityKind): List<BackgroundFailure> =
        db
            .select(
                BACKGROUND_FAILURE.MEDIA_LINK_ID,
                MEDIA_LINK.FILE_PATH,
                LIBRARY.NAME,
                BACKGROUND_FAILURE.MESSAGE,
                BACKGROUND_FAILURE.FAILED_AT,
            ).from(BACKGROUND_FAILURE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(BACKGROUND_FAILURE.MEDIA_LINK_ID))
            .leftJoin(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .leftJoin(LIBRARY)
            .on(LIBRARY.ID.eq(DIRECTORY.LIBRARY_ID))
            .where(
                BACKGROUND_FAILURE.KIND.eq(kind),
                isPresent(),
                SCANNED_VERSION.isNull.or(BACKGROUND_FAILURE.FILE_VERSION.eq(SCANNED_VERSION)),
            ).orderBy(BACKGROUND_FAILURE.FAILED_AT.desc(), MEDIA_LINK.FILE_PATH)
            .limit(MAX_FAILURES)
            .fetchAsync()
            .await()
            .map { (id, filePath, libraryName, message, failedAt) ->
                BackgroundFailure(id!!, filePath.orEmpty(), libraryName, message, Instant.fromEpochMilliseconds(failedAt!!))
            }
}
