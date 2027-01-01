/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.service.stream

import anystream.disc.readFileVersion
import anystream.models.AudioMode
import anystream.models.MediaLink
import anystream.models.MediaMarker
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackLimits
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.findCreditsStart
import anystream.models.isComplete
import anystream.service.stream.encoding.SessionQualities
import anystream.service.stream.markers.createMarkers
import anystream.service.stream.subtitle.StreamedSubtitles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import java.nio.file.Path
import java.security.SecureRandom
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

private const val STREAM_TOKEN_BYTES = 32

private val random = SecureRandom()

/** One connected player, it doesn't share anything with other players. */
class PlayerSession internal constructor(
    override val id: PlaybackSessionId,
    initialState: PlaybackState,
    /** Of the user when they signed in. */
    internal val permissions: Set<Permission>,
    method: PlaybackMethod,
    val reasons: Set<PlaybackReason>,
    val hasVideo: Boolean,
    frameRate: Double?,
    val hasAudio: Boolean,
    val audioTrack: Int?,
    val audioMode: AudioMode?,
    tracks: SessionTracks,
    val qualities: SessionQualities,
    /** Whether the player can change between several sizes of the video by itself, and whether it does. */
    val canAdaptQuality: Boolean,
    val adaptsQuality: Boolean,
    internal val limits: StreamLimits,
    /** The token of the previous session of the same player. */
    internal val replaces: String?,
    /** The token of the session that still plays before this one. */
    internal val follows: String?,
    /** Higher for what was requested later. */
    internal val startNumber: Long,
    internal val mediaFile: MediaFile,
    internal val recording: PlaybackRecording,
    /** Only for [PlaybackMethod.DIRECT], also when it was converted in advance. */
    val original: OriginalFile? = null,
    /** Channel video counts toward stream limits and retains the ordinary video controls. */
    internal val channelId: String? = null,
    internal val isVideo: Boolean = true,
    /** The file that was converted in advance and is played instead of [mediaFile]. */
    internal val preparedFile: Path? = null,
    internal val preparedInfo: MediaInfo? = null,
    /** Only its position is stored, for the whole book. */
    internal val isAudiobook: Boolean = false,
    /** Only for music. */
    internal val listening: MusicListening? = null,
    /** Only for audiobooks. */
    internal val bookListening: AudiobookListening? = null,
    /** Whether the player is outside the home network. */
    val isRemote: Boolean = false,
    /** The one of the same file that it goes on with, for example after the quality was changed. */
    replaced: PlayerSession? = null,
    /** Null when nobody knows about [replaced]. */
    val replacedId: PlaybackSessionId? = replaced?.id,
    /** Not for TVs, which only ask for the stream. */
    private val tellsPosition: Boolean = true,
) : ObservedPlayer {
    /** Changes when the stream could not be started as it was planned. */
    @Volatile
    var method: PlaybackMethod = method
        internal set

    /** Of the video that is delivered, null when it isn't known. Changes like [method]. */
    @Volatile
    var frameRate: Double? = frameRate
        internal set

    /** Of the first one when it replaces others. */
    val startedAt: Instant = replaced?.startedAt ?: Clock.System.now()
    val activity: SessionActivity = replaced?.activity ?: SessionActivity()

    /** Ends with the session, parent of everything that only exists for it. */
    val job: Job = SupervisorJob()

    /** Authorizes stream requests, where players cannot send a session header. */
    val token: String = ByteArray(STREAM_TOKEN_BYTES).also(random::nextBytes).toHexString()

    /** With the current position, also when it isn't stored. */
    @Volatile
    override var state: PlaybackState = initialState
        internal set

    @Volatile
    override var isPaused: Boolean? = null

    /** The name of the device or browser and the kind of app, null when they aren't known. */
    @Volatile
    var device: String? = null

    @Volatile
    var client: String? = null

    @Volatile
    override var isWatched = false
        internal set

    /** The time that the user can go on watching today, null for no limit. */
    @Volatile
    var viewingMinutesLeft: Int? = null
        internal set

    /** Tells the user why the server ended the session, null when there is nothing to tell. */
    @Volatile
    var endMessage: String? = null
        internal set

    /** Grows when subtitles are downloaded. */
    @Volatile
    var tracks: SessionTracks = tracks
        internal set

    /** Chapters and what can be skipped. */
    val markers: List<MediaMarker> get() = mediaFile.run { createMarkers(info.chapters, info.runtime, detectedMarkers) }

    /** What the user can't choose, null when nothing is limited. */
    val shownLimits: PlaybackLimits?
        get() = PlaybackLimits(
            maxBitrate = limits.maxBitrate.takeIf { qualities.isOriginalTooLarge },
            isRemote = qualities.isOriginalTooLarge && limits.isBitrateRemote,
            allowsEncoding = limits.allowsEncoding || !hasVideo,
        ).takeIf { it != PlaybackLimits() }

    val mediaPath: Path get() = mediaFile.path

    /** Whether positions and what was played to its end are stored. Channels only add to the history. */
    internal val isRemembered: Boolean get() = isVideo && channelId == null
    internal val isMusic: Boolean get() = !isVideo && !isAudiobook

    /** Whether image subtitles can be chosen, by starting another session. */
    val canBurnSubtitles: Boolean get() = mediaFile.info.canBurnSubtitles && limits.allowsEncoding

    /** Whether the user may look for more subtitles at online providers, which only know movies and episodes. */
    val canFindSubtitles: Boolean
        get() = isVideo && !mediaFile.isExtra && Permission.check(Permission.ManageCollection, permissions)

    private val creditsStart: Duration? by lazy { markers.findCreditsStart(mediaFile.info.runtime) }

    /** Whether the credits have started, or only a small part is left when it isn't known where they are. */
    internal val isComplete: Boolean
        get() = state.isComplete || creditsStart?.let { state.position >= it } == true

    internal val streamedSubtitles = StreamedSubtitles(CoroutineScope(job + IO))

    /** Set until the player has moved on from it, guarded like the stored positions. */
    internal var watchedChange: WatchedChange? = null

    internal fun isPlaying(now: Instant): Boolean = !tellsPosition || (isPaused != true && now - state.updatedAt < MAX_UPDATE_INTERVAL)

    internal fun end() = job.cancel()
}

/** The user marked what the session plays or removed its position, which the player must not undo. */
internal data class WatchedChange(
    /** Of the player at that time. */
    val position: Duration,
    val isWatched: Boolean,
    /** Whether the user decided about the end that the player is still at. */
    val isAtEnd: Boolean,
)

internal class MediaFile(
    val path: Path,
    val info: MediaInfo,
    /** The movie, show, album or book it belongs to. */
    val titleId: MetadataId,
    val detectedMarkers: List<MediaMarker>,
    /** A trailer or the like, nothing is stored about watching it. */
    val isExtra: Boolean,
)

/** A media file that is played as it is. */
class OriginalFile internal constructor(
    val path: Path,
    /** One of [MediaInfo.container]. */
    val container: String,
) {
    /** Another one means that the file was replaced. */
    val version: String = path.fileVersion()

    internal fun isUnchanged(): Boolean = runCatching { path.fileVersion() }.getOrNull() == version
}

/** Changes when the file or disc is replaced, throws an exception when it is missing. */
fun Path.fileVersion(): String = readFileVersion().run { "$sizeBytes-$modifiedAt" }

/** The [fileVersion] at the last scan, without reading the disk. Null when it isn't known. */
val MediaLink.scannedVersion: String?
    get() = sizeBytes?.let { size -> modifiedAt?.let { "$size-$it" } }
