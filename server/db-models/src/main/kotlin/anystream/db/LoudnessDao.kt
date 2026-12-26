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

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.MUSIC_LOUDNESS
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TrackLoudness
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.math.log10
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** A file with a track, and which version of it was analyzed. */
data class LoudnessCandidate(
    val id: MediaLinkId,
    val filePath: String,
    /** Null when it wasn't analyzed yet. */
    val fileVersion: String?,
    val analyzerVersion: Int?,
)

@SingleIn(ServerScope::class)
@Inject
class LoudnessDao(
    private val db: DSLContext,
) {
    /**
     * The files with tracks that weren't analyzed by this [analyzerVersion] or were replaced since, newest first. Also
     * those whose version isn't known without reading the disk.
     */
    suspend fun findCandidates(analyzerVersion: Int): List<LoudnessCandidate> =
        db
            .select(MEDIA_LINK.ID, MEDIA_LINK.FILE_PATH, MUSIC_LOUDNESS.FILE_VERSION, MUSIC_LOUDNESS.ANALYZER_VERSION)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(MUSIC_LOUDNESS)
            .on(MUSIC_LOUDNESS.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
            .where(
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                MEDIA_LINK.DESCRIPTOR.eq(Descriptor.AUDIO),
                MEDIA_LINK.FILE_PATH.isNotNull,
                MEDIA_LINK.LIFECYCLE_STATE.`in`(LifecycleState.ENRICHED.name, LifecycleState.READY.name),
                METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK),
                isPresent(),
                MUSIC_LOUDNESS.ANALYZER_VERSION
                    .isDistinctFrom(analyzerVersion)
                    .or(MUSIC_LOUDNESS.FILE_VERSION.isDistinctFrom(SCANNED_VERSION))
                    .or(SCANNED_VERSION.isNull),
            ).orderBy(MEDIA_LINK.CREATED_AT.desc())
            .fetchAsync()
            .await()
            .map { (id, filePath, fileVersion, analyzerVersion) ->
                LoudnessCandidate(id!!, filePath!!, fileVersion, analyzerVersion)
            }

    /** Remember the result for a new version of a file. */
    suspend fun save(
        id: MediaLinkId,
        fileVersion: String,
        analyzerVersion: Int,
        loudness: TrackLoudness,
    ) {
        val record = db.newRecord(MUSIC_LOUDNESS).apply {
            mediaLinkId = id
            this.fileVersion = fileVersion
            this.analyzerVersion = analyzerVersion
            trackGain = loudness.trackGain
            trackPeak = loudness.trackPeak
            albumGain = loudness.albumGain
            albumPeak = loudness.albumPeak
        }
        db
            .insertInto(MUSIC_LOUDNESS)
            .set(record)
            .onConflict(MUSIC_LOUDNESS.MEDIA_LINK_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** They are analyzed again then. */
    suspend fun forget(ids: Collection<MediaLinkId>) {
        ids.chunked(500).forEach { db.deleteFrom(MUSIC_LOUDNESS).where(MUSIC_LOUDNESS.MEDIA_LINK_ID.`in`(it)).awaitFirstOrNull() }
    }
}

/** Of all files of these albums that were analyzed. */
internal suspend fun DSLContext.findLoudness(albumIds: Collection<MetadataId>): Map<MediaLinkId, TrackLoudness> {
    if (albumIds.isEmpty()) return emptyMap()
    return select(
        MEDIA_LINK.ROOT_METADATA_ID,
        MEDIA_LINK.ID,
        METADATA.RUNTIME,
        MUSIC_LOUDNESS.TRACK_GAIN,
        MUSIC_LOUDNESS.TRACK_PEAK,
        MUSIC_LOUDNESS.ALBUM_GAIN,
        MUSIC_LOUDNESS.ALBUM_PEAK,
    ).from(MUSIC_LOUDNESS)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(MUSIC_LOUDNESS.MEDIA_LINK_ID))
        .join(METADATA)
        .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
        .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(albumIds), isPresent())
        .fetchAsync()
        .await()
        .groupBy { it.value1() }
        .values
        .flatMap { files ->
            val album = files.map { (_, _, duration, trackGain, trackPeak, albumGain, albumPeak) ->
                TrackLoudness(trackGain, trackPeak, albumGain, albumPeak) to (duration ?: ZERO)
            }
            files.map { it.value2()!! }.zip(completeAlbum(album))
        }.toMap()
}

/**
 * Gives all tracks of an album the same album gain, unless the tags of all of them have one. The energy of the tracks
 * is what counts for the loudness of the album, so long ones count more.
 */
internal fun completeAlbum(tracks: List<Pair<TrackLoudness, Duration>>): List<TrackLoudness> {
    if (tracks.all { (track) -> track.albumGain != null }) return tracks.map { it.first }
    val audible = tracks.filter { (track) -> track.trackGain != null }
    if (audible.isEmpty()) return tracks.map { it.first }
    val weights = audible.map { (_, duration) -> maxOf(duration, 1.seconds).toDouble(SECONDS) }
    val energy = audible.zip(weights) { (track), weight -> weight * 10.0.pow(-track.trackGain!! / 10) }.sum() / weights.sum()
    val peaks = audible.map { (track) -> track.trackPeak }
    val peak = if (null in peaks) null else peaks.filterNotNull().max()
    return tracks.map { (track) -> track.copy(albumGain = -10 * log10(energy), albumPeak = peak) }
}
