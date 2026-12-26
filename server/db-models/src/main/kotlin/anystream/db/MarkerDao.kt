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

import anystream.db.tables.references.DETECTED_MARKER
import anystream.db.tables.references.MARKER_SCAN
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaMarker
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.`when`
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Duration.Companion.milliseconds

/** A film or an episode, and what is known about its markers. */
data class MarkerCandidate(
    val id: MediaLinkId,
    val filePath: String,
    /** All that are in the file, or the film. */
    val episodeIds: Set<MetadataId>,
    /** The film itself, or the season of an episode. */
    val titleId: MetadataId,
    val isFilm: Boolean,
    val episodeNumber: Int,
    /** The version at the last scan of the library, null when it isn't known. */
    val scannedVersion: String?,
    /** Null when it wasn't analyzed yet. */
    val fileVersion: String?,
    val detectorVersion: Int?,
    val comparedAs: MetadataId?,
    val hasFingerprint: Boolean,
)

/** The markers that were found by analyzing files, those in chapters are not stored. */
@SingleIn(ServerScope::class)
@Inject
class MarkerDao(
    private val db: DSLContext,
) {
    /** All matched films and episodes that aren't missing, newest first. */
    suspend fun findCandidates(): List<MarkerCandidate> {
        val titleId = `when`(METADATA.MEDIA_TYPE.eq(MediaType.MOVIE), METADATA.ID).otherwise(METADATA.PARENT_ID)
        val hasFingerprint = MARKER_SCAN.FINGERPRINT.isNotNull
        val otherEpisodes = db
            .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .fetchAsync()
            .await()
            .groupBy({ it.value1() }, { it.value2()!! })
        return db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.FILE_PATH,
                METADATA.ID,
                titleId,
                METADATA.MEDIA_TYPE,
                METADATA.INDEX,
                SCANNED_VERSION,
                MARKER_SCAN.FILE_VERSION,
                MARKER_SCAN.DETECTOR_VERSION,
                MARKER_SCAN.TITLE_ID,
                hasFingerprint,
            ).from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(MARKER_SCAN)
            .on(MARKER_SCAN.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
            .where(
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                MEDIA_LINK.FILE_PATH.isNotNull,
                MEDIA_LINK.LIFECYCLE_STATE.`in`(LifecycleState.ENRICHED.name, LifecycleState.READY.name),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_EPISODE),
                titleId.isNotNull,
                isPresent(),
            ).orderBy(MEDIA_LINK.CREATED_AT.desc())
            .fetchAsync()
            .await()
            .map { row ->
                MarkerCandidate(
                    id = row[MEDIA_LINK.ID]!!,
                    filePath = row[MEDIA_LINK.FILE_PATH]!!,
                    episodeIds = otherEpisodes[row[MEDIA_LINK.ID]].orEmpty().toSet() + row[METADATA.ID]!!,
                    titleId = row[titleId]!!,
                    isFilm = row[METADATA.MEDIA_TYPE] == MediaType.MOVIE,
                    episodeNumber = row[METADATA.INDEX] ?: 0,
                    scannedVersion = row[SCANNED_VERSION],
                    fileVersion = row[MARKER_SCAN.FILE_VERSION],
                    detectorVersion = row[MARKER_SCAN.DETECTOR_VERSION],
                    comparedAs = row[MARKER_SCAN.TITLE_ID],
                    hasFingerprint = row[hasFingerprint] == true,
                )
            }
    }

    suspend fun findFingerprint(id: MediaLinkId): ByteArray? =
        db
            .select(MARKER_SCAN.FINGERPRINT)
            .from(MARKER_SCAN)
            .where(MARKER_SCAN.MEDIA_LINK_ID.eq(id))
            .awaitFirstOrNull()
            ?.value1()

    /** Remember that a new version of a file was analyzed, its markers follow with [saveMarkers]. */
    suspend fun saveScan(
        id: MediaLinkId,
        fileVersion: String,
        detectorVersion: Int,
        fingerprint: ByteArray?,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(DETECTED_MARKER).where(DETECTED_MARKER.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
            tx.deleteFrom(MARKER_SCAN).where(MARKER_SCAN.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
            tx
                .insertInto(MARKER_SCAN)
                .set(MARKER_SCAN.MEDIA_LINK_ID, id)
                .set(MARKER_SCAN.FILE_VERSION, fileVersion)
                .set(MARKER_SCAN.DETECTOR_VERSION, detectorVersion)
                .set(MARKER_SCAN.FINGERPRINT, fingerprint)
                .awaitFirstOrNull()
        }
    }

    /** They are analyzed again then. */
    suspend fun forget(ids: Collection<MediaLinkId>) {
        ids.chunked(500).forEach { db.deleteFrom(MARKER_SCAN).where(MARKER_SCAN.MEDIA_LINK_ID.`in`(it)).awaitFirstOrNull() }
    }

    /** Replace the markers of a file, which belongs to [titleId]. */
    suspend fun saveMarkers(
        id: MediaLinkId,
        titleId: MetadataId,
        markers: List<MediaMarker>,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(DETECTED_MARKER).where(DETECTED_MARKER.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
            markers.forEach { marker ->
                tx
                    .insertInto(DETECTED_MARKER)
                    .set(DETECTED_MARKER.MEDIA_LINK_ID, id)
                    .set(DETECTED_MARKER.TYPE, marker.type)
                    .set(DETECTED_MARKER.START_MS, marker.start.inWholeMilliseconds)
                    .set(DETECTED_MARKER.END_MS, marker.end.inWholeMilliseconds)
                    .awaitFirstOrNull()
            }
            tx
                .update(MARKER_SCAN)
                .set(MARKER_SCAN.TITLE_ID, titleId)
                .where(MARKER_SCAN.MEDIA_LINK_ID.eq(id))
                .awaitFirstOrNull()
        }
    }

    /** None when the file was replaced since they were found. */
    suspend fun findMarkers(
        id: MediaLinkId,
        fileVersion: String,
    ): List<MediaMarker> = findMarkers(mapOf(id to fileVersion))[id].orEmpty()

    /** By the ids of [fileVersions], without files that have none. */
    suspend fun findMarkers(fileVersions: Map<MediaLinkId, String>): Map<MediaLinkId, List<MediaMarker>> =
        db
            .select(
                DETECTED_MARKER.MEDIA_LINK_ID,
                MARKER_SCAN.FILE_VERSION,
                DETECTED_MARKER.TYPE,
                DETECTED_MARKER.START_MS,
                DETECTED_MARKER.END_MS,
            ).from(DETECTED_MARKER)
            .join(MARKER_SCAN)
            .on(MARKER_SCAN.MEDIA_LINK_ID.eq(DETECTED_MARKER.MEDIA_LINK_ID))
            .where(DETECTED_MARKER.MEDIA_LINK_ID.`in`(fileVersions.keys))
            .orderBy(DETECTED_MARKER.START_MS)
            .fetchAsync()
            .await()
            .filter { (id, version) -> fileVersions[id] == version }
            .groupBy({ it.value1()!! }) { (_, _, type, start, end) -> MediaMarker(type!!, start!!.milliseconds, end!!.milliseconds) }
}
