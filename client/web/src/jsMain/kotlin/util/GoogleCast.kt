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
package anystream.util

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.cast.CastSubtitle
import js.objects.unsafeJso
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.await
import org.w3c.dom.HTMLScriptElement
import kotlin.js.Promise
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val SENDER_SCRIPT = "https://www.gstatic.com/cv/js/sender/v1/cast_sender.js?loadCastFramework=1"

private const val NO_DEVICES = "NO_DEVICES_AVAILABLE"
private const val CONNECTED = "CONNECTED"

/** The TVs that Chrome finds. Nothing is loaded from Google until [turnOn] is called. */
internal object GoogleCast {
    private var isOn by mutableStateOf(false)
    private var state by mutableStateOf(NO_DEVICES)
    private var isLoaded = false

    val canCast: Boolean get() = isOn && state != NO_DEVICES
    val isConnected: Boolean get() = state == CONNECTED

    val deviceName: String?
        get() = session?.getCastDevice()?.friendlyName.unsafeCast<String?>()

    private val framework: dynamic get() = window.asDynamic().cast.framework
    private val api: dynamic get() = window.asDynamic().chrome.cast
    private val context: dynamic get() = framework.CastContext.getInstance()
    private val session: dynamic get() = if (isConnected) context.getCurrentSession() else null

    fun turnOn() {
        isOn = true
        if (isLoaded) return
        isLoaded = true
        window.asDynamic().__onGCastApiAvailable = { isAvailable: Boolean -> if (isAvailable) start() }
        val script = document.createElement("script") as HTMLScriptElement
        script.src = SENDER_SCRIPT
        // The next one who turns it on tries again.
        script.addEventListener("error", {
            script.remove()
            isLoaded = false
        })
        document.head?.appendChild(script)
    }

    /** What was loaded stays until the page is opened again, but isn't used. */
    fun turnOff() {
        if (isConnected) disconnect()
        isOn = false
    }

    private fun start() {
        val receiver = api.media.DEFAULT_MEDIA_RECEIVER_APP_ID
        val joinPolicy = api.AutoJoinPolicy.PAGE_SCOPED
        context.setOptions(
            unsafeJso<dynamic> {
                receiverApplicationId = receiver
                autoJoinPolicy = joinPolicy
            },
        )
        context.addEventListener(framework.CastContextEventType.CAST_STATE_CHANGED) { event: dynamic ->
            state = event.castState.unsafeCast<String>()
        }
        state = context.getCastState().unsafeCast<String>()
    }

    /** Lets the user choose a TV, or stop when one is connected. The browser shows its own dialog. */
    fun showDevices() {
        // Closing the dialog is an error, too.
        context.requestSession().catch { }
    }

    fun disconnect() {
        context.endCurrentSession(true)
    }

    /** Fails when the TV can't play it. */
    suspend fun load(
        media: CastRequest,
        position: Duration,
        isPlaying: Boolean,
        subtitleTrack: String?,
    ): CastMedia {
        val session: dynamic = session ?: error("No TV is connected")
        val request = js("Reflect").construct(api.media.LoadRequest, arrayOf(createMediaInfo(media)))
        request.currentTime = position.toDouble(SECONDS)
        request.autoplay = isPlaying
        request.activeTrackIds = media.subtitles.activeTrackIds(subtitleTrack)
        // The reason is a text, which can't be caught as an error.
        val failure = session
            .loadMedia(request)
            .unsafeCast<Promise<Any?>>()
            .then({ it }, { reason -> "$reason" })
            .await()
        check(failure == null) { "Failed to load: $failure" }
        val loaded: dynamic = session.getMediaSession() ?: error("Nothing was loaded")
        return CastMedia(api, loaded.unsafeCast<Any>())
    }

    private fun createMediaInfo(media: CastRequest): dynamic {
        val construct = { type: dynamic, arguments: Array<Any?> -> js("Reflect").construct(type, arguments) }
        val info = construct(api.media.MediaInfo, arrayOf(media.url, media.mimeType))
        info.streamType = api.media.StreamType.BUFFERED
        info.metadata = construct(api.media.GenericMediaMetadata, emptyArray())
        info.metadata.title = media.title
        info.metadata.subtitle = media.subtitle
        info.metadata.images = listOfNotNull(media.artworkUrl).map { construct(api.Image, arrayOf(it)) }.toTypedArray()
        info.tracks = media.subtitles
            .map { subtitle ->
                val track = construct(api.media.Track, arrayOf(subtitle.trackId, api.media.TrackType.TEXT))
                track.trackContentId = subtitle.url
                track.trackContentType = "text/vtt"
                track.subtype = api.media.TextTrackType.SUBTITLES
                track.name = subtitle.track.label
                track.language = subtitle.track.language ?: "und"
                track
            }.toTypedArray()
        return info
    }
}

internal class CastRequest(
    val url: String,
    val mimeType: String,
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val subtitles: List<CastSubtitle>,
)

internal fun List<CastSubtitle>.activeTrackIds(subtitleTrack: String?): Array<Int> =
    filter { it.track.id == subtitleTrack }.map { it.trackId }.toTypedArray()

internal enum class CastPlayback { LOADING, PLAYING, PAUSED, ENDED, FAILED, STOPPED }

/** What the TV plays, a `chrome.cast.media.Media`. */
internal class CastMedia(
    private val api: dynamic,
    media: Any,
) {
    private val media: dynamic = media

    val position: Duration get() = media.getEstimatedTime().unsafeCast<Double>().seconds

    val playback: CastPlayback
        get() = when (media.playerState.unsafeCast<String?>()) {
            "PLAYING" -> CastPlayback.PLAYING

            "PAUSED" -> CastPlayback.PAUSED

            "IDLE" -> when (media.idleReason.unsafeCast<String?>()) {
                "FINISHED" -> CastPlayback.ENDED
                "ERROR" -> CastPlayback.FAILED
                else -> CastPlayback.STOPPED
            }

            else -> CastPlayback.LOADING
        }

    fun play() = media.play(null, {}, {}).unsafeCast<Unit>()

    fun pause() = media.pause(null, {}, {}).unsafeCast<Unit>()

    fun stop() = media.stop(null, {}, {}).unsafeCast<Unit>()

    fun seekTo(position: Duration) {
        val request = js("Reflect").construct(api.media.SeekRequest, emptyArray<Any?>())
        request.currentTime = position.toDouble(SECONDS)
        media.seek(request, {}, {})
    }

    fun showSubtitles(trackIds: Array<Int>) {
        val request = js("Reflect").construct(api.media.EditTracksInfoRequest, arrayOf<Any?>(trackIds))
        media.editTracksInfo(request, {}, {})
    }
}
