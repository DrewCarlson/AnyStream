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

import anystream.models.VideoQuality

private const val MAX_QUALITY_KEY = "MAX_QUALITY"

private val MAX_QUALITIES = listOf(
    VideoQuality(2160, 20_000_000),
    VideoQuality(1080, 8_000_000),
    VideoQuality(1080, 5_000_000),
    VideoQuality(720, 3_000_000),
    VideoQuality(480, 1_500_000),
    VideoQuality(360, 700_000),
)

/** What the user prefers on this device, as networks and screens differ. */
class PlaybackPreferences(
    private val dataStore: SessionDataStore,
) {
    /** The most the video may use, null for the original quality. */
    var maxQuality: VideoQuality?
        get() = dataStore.read(MAX_QUALITY_KEY)?.let { value ->
            try {
                json.decodeFromString<VideoQuality>(value)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        set(value) {
            if (value == null) {
                dataStore.remove(MAX_QUALITY_KEY)
            } else {
                dataStore.write(MAX_QUALITY_KEY, json.encodeToString(value))
            }
        }
}

/** Best first. [stored] can be another one, as the player offers what fits the file. */
fun maxQualityOptions(stored: VideoQuality?): List<Pair<VideoQuality?, String>> {
    val qualities = (MAX_QUALITIES + listOfNotNull(stored))
        .distinct()
        .sortedWith(compareByDescending(VideoQuality::height).thenByDescending(VideoQuality::bitrate))
    return listOf(null to "Original") + qualities.map { it to it.label }
}
