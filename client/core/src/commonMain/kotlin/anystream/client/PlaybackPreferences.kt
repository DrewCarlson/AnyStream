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
package anystream.client

import anystream.models.PlaybackLimits
import anystream.models.VideoQuality
import kotlinx.serialization.Serializable

private const val MAX_QUALITY_KEY = "MAX_QUALITY"
private const val MOBILE_QUALITY_KEY = "MOBILE_QUALITY"
private const val AUTOMATIC_QUALITY_KEY = "AUTOMATIC_QUALITY"
private const val NIGHT_MODE_KEY = "NIGHT_MODE"
private const val LEAVE_ACTION_KEY = "LEAVE_ACTION"
private const val SKIP_MODE_KEY = "SKIP_MODE"
private const val REFRESH_RATE_MODE_KEY = "REFRESH_RATE_MODE"
private const val STILL_WATCHING_KEY = "STILL_WATCHING"
private const val THEME_MUSIC_KEY = "THEME_MUSIC"
private const val GOOGLE_CAST_KEY = "GOOGLE_CAST"

private val MAX_QUALITIES = listOf(
    VideoQuality(2160, 20_000_000),
    VideoQuality(1080, 8_000_000),
    VideoQuality(1080, 5_000_000),
    VideoQuality(720, 3_000_000),
    VideoQuality(480, 1_500_000),
    VideoQuality(360, 700_000),
)

/** What happens to a playing video when the user leaves the app. */
enum class LeaveAction { PICTURE_IN_PICTURE, SOUND, PAUSE }

/** What happens at an intro, a recap or credits. */
enum class SkipMode(
    val label: String,
) {
    BUTTON("Show skip button"),

    /** Only for intros and recaps, as something can follow the credits. */
    AUTOMATIC("Skip intros and recaps automatically"),
    OFF("Off"),
}

/** When the display switches to the frame rate of the video. */
enum class RefreshRateMode(
    val label: String,
) {
    /** The picture never disappears. */
    SEAMLESS("Only when seamless"),
    ALWAYS("Always (screen may go black briefly)"),
    OFF("Off"),
}

/** @param quality the most the video may use, null for the original. */
@Serializable
data class MobileQuality(
    val quality: VideoQuality?,
)

@Serializable
data class MusicVisualizer(
    val scene: String = "",
    val colors: Map<String, String> = emptyMap(),
    val detail: String = "Auto",
    val keepsScreenOn: Boolean = true,
)

/** What the user prefers on this device, as networks, screens and rooms differ. */
class PlaybackPreferences(
    private val dataStore: SessionDataStore,
) {
    /** The most the video may use, null for the original quality. */
    var maxQuality: VideoQuality?
        get() = dataStore.readJson<VideoQuality>(MAX_QUALITY_KEY)
        set(value) {
            if (value == null) {
                dataStore.remove(MAX_QUALITY_KEY)
            } else {
                dataStore.write(MAX_QUALITY_KEY, json.encodeToString(value))
            }
        }

    /** Used instead of [maxQuality] on mobile data, null when it is the same. */
    var mobileQuality: MobileQuality?
        get() = dataStore.readJson<MobileQuality>(MOBILE_QUALITY_KEY)
        set(value) {
            if (value == null) {
                dataStore.remove(MOBILE_QUALITY_KEY)
            } else {
                dataStore.write(MOBILE_QUALITY_KEY, json.encodeToString(value))
            }
        }

    /** The most the video may use on the current network, null for the original quality. */
    fun qualityFor(isMobileData: Boolean): VideoQuality? {
        val mobile = mobileQuality.takeIf { isMobileData } ?: return maxQuality
        return mobile.quality
    }

    /** Remember for the current network what the user selected for a file that offers [options], best first. */
    fun chooseQuality(
        quality: VideoQuality?,
        options: List<VideoQuality>,
        limits: PlaybackLimits?,
        isMobileData: Boolean = false,
    ) {
        // The best that is allowed is no wish for less, other networks and accounts can allow more.
        val ceiling = quality.takeUnless { limits?.maxBitrate != null && it == options.firstOrNull() }
        if (isMobileData) mobileQuality = MobileQuality(ceiling) else maxQuality = ceiling
    }

    /** Whether the player changes the quality by itself, up to what [qualityFor] allows. */
    var isQualityAutomatic: Boolean
        get() = dataStore.read(AUTOMATIC_QUALITY_KEY).toBoolean()
        set(value) = dataStore.write(AUTOMATIC_QUALITY_KEY, value.toString())

    var isNightModeOn: Boolean
        get() = dataStore.read(NIGHT_MODE_KEY).toBoolean()
        set(value) = dataStore.write(NIGHT_MODE_KEY, value.toString())

    var leaveAction: LeaveAction
        get() = dataStore.read(LEAVE_ACTION_KEY).let { value ->
            LeaveAction.entries.find { it.name == value } ?: LeaveAction.PICTURE_IN_PICTURE
        }
        set(value) = dataStore.write(LEAVE_ACTION_KEY, value.name)

    /** Pauses when this device can't do what was chosen. */
    fun findLeaveAction(supported: List<LeaveAction>): LeaveAction = leaveAction.takeIf(supported::contains) ?: LeaveAction.PAUSE

    var skipMode: SkipMode
        get() = dataStore.read(SKIP_MODE_KEY).let { value -> SkipMode.entries.find { it.name == value } } ?: SkipMode.BUTTON
        set(value) = dataStore.write(SKIP_MODE_KEY, value.name)

    /** Whether the player asks before another episode starts when nobody has used it for long. */
    var asksIfStillWatching: Boolean
        get() = dataStore.read(STILL_WATCHING_KEY) != false.toString()
        set(value) = dataStore.write(STILL_WATCHING_KEY, value.toString())

    var refreshRateMode: RefreshRateMode
        get() = dataStore.read(REFRESH_RATE_MODE_KEY).let { value ->
            RefreshRateMode.entries.find { it.name == value } ?: RefreshRateMode.SEAMLESS
        }
        set(value) = dataStore.write(REFRESH_RATE_MODE_KEY, value.name)

    var musicVisualizer: MusicVisualizer
        get() = dataStore.readJson<MusicVisualizer>("MUSIC_VISUALIZER") ?: MusicVisualizer()
        set(value) = dataStore.write("MUSIC_VISUALIZER", json.encodeToString(value))

    val subtitles = SubtitlePreferences(dataStore)

    /** How much later than the picture the sound is played, by players that can do that. */
    val audioDelays = MediaDelays(dataStore, "AUDIO_DELAYS")

    /** Whether the pages of movies and shows play their music. */
    var playsThemeMusic: Boolean
        get() = dataStore.read(THEME_MUSIC_KEY).toBoolean()
        set(value) = dataStore.write(THEME_MUSIC_KEY, value.toString())

    /** Whether the web client may load what it needs for that from Google. */
    var usesGoogleCast: Boolean
        get() = dataStore.read(GOOGLE_CAST_KEY).toBoolean()
        set(value) = dataStore.write(GOOGLE_CAST_KEY, value.toString())
}

/** Best first. [stored] can be another one, as the player offers what fits the file. */
fun maxQualityOptions(stored: VideoQuality?): List<Pair<VideoQuality?, String>> {
    val qualities = (MAX_QUALITIES + listOfNotNull(stored))
        .distinct()
        .sortedWith(compareByDescending(VideoQuality::height).thenByDescending(VideoQuality::bitrate))
    return listOf(null to "Original") + qualities.map { it to it.label }
}

fun mobileQualityOptions(stored: MobileQuality?): List<Pair<MobileQuality?, String>> =
    listOf(null to "Same as Wi-Fi") + maxQualityOptions(stored?.quality).map { (quality, label) -> MobileQuality(quality) to label }
