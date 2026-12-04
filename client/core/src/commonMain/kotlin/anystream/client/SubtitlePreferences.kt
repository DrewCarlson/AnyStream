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

import anystream.models.MediaLinkId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

private const val STYLE_KEY = "SUBTITLE_STYLE"
private const val SYSTEM_STYLE_KEY = "SUBTITLE_STYLE_OF_SYSTEM"

/** Those that weren't changed for the longest time are forgotten. */
private const val MAX_DELAYS = 500

/** In both directions. */
val MAX_DELAY = 1.minutes

enum class SubtitleSize(
    val label: String,
    val scale: Double,
) {
    SMALL("Small", 0.8),
    NORMAL("Normal", 1.0),
    LARGE("Large", 1.3),
    VERY_LARGE("Very large", 1.7),
}

/** @param rgb has eight bits for each of red, green and blue. */
enum class SubtitleColor(
    val label: String,
    val rgb: Int,
) {
    WHITE("White", 0xFFFFFF),

    /** Bright white hurts in a dark room. */
    GRAY("Gray", 0xB8B8B8),
    YELLOW("Yellow", 0xFFE94A),
    GREEN("Green", 0x7CF37C),
    CYAN("Cyan", 0x6CEAF5),
}

/** @param opacity of the black box behind the text, which has an outline without one. */
enum class SubtitleBackground(
    val label: String,
    val opacity: Double,
) {
    OUTLINE("Outline", 0.0),
    TRANSLUCENT("Translucent box", 0.6),
    BLACK("Black box", 1.0),
}

/** @param margin below the text, compared to the height of the picture. */
enum class SubtitlePosition(
    val label: String,
    val margin: Double,
) {
    LOW("Low", 0.015),
    NORMAL("Normal", 0.05),
    HIGH("High", 0.12),
    VERY_HIGH("Very high", 0.2),
}

/** How subtitles look that are drawn by the player, which are all but images. */
@Serializable
data class SubtitleStyle(
    val size: SubtitleSize = SubtitleSize.NORMAL,
    val color: SubtitleColor = SubtitleColor.WHITE,
    val background: SubtitleBackground = SubtitleBackground.OUTLINE,
    val position: SubtitlePosition = SubtitlePosition.NORMAL,
)

class SubtitlePreferences(
    private val dataStore: SessionDataStore,
) {
    var style: SubtitleStyle
        get() = dataStore.readJson<SubtitleStyle>(STYLE_KEY) ?: SubtitleStyle()
        set(value) = dataStore.write(STYLE_KEY, json.encodeToString(value))

    /** Whether the captioning settings of the system replace the [style], where it has some. */
    var usesSystemStyle: Boolean
        get() = dataStore.read(SYSTEM_STYLE_KEY).toBoolean()
        set(value) = dataStore.write(SYSTEM_STYLE_KEY, value.toString())

    /** How much later than in the file subtitles are shown. */
    val delays = MediaDelays(dataStore, "SUBTITLE_DELAYS")
}

/** Delays for single files, up to [MAX_DELAY]. Something is earlier when its delay is negative. */
class MediaDelays(
    private val dataStore: SessionDataStore,
    private val key: String,
) {
    operator fun get(mediaLinkId: MediaLinkId): Duration = read()[mediaLinkId.value]?.milliseconds ?: ZERO

    operator fun set(
        mediaLinkId: MediaLinkId,
        delay: Duration,
    ) {
        val others = read() - mediaLinkId.value
        val delays = if (delay == ZERO) others else others + (mediaLinkId.value to delay.inWholeMilliseconds)
        val latest = delays.entries.drop((delays.size - MAX_DELAYS).coerceAtLeast(0)).associate { it.toPair() }
        dataStore.write(key, json.encodeToString(latest))
    }

    private fun read(): Map<String, Long> = dataStore.readJson<Map<String, Long>>(key).orEmpty()
}

/** Null when nothing is stored or this version can't read it. */
internal inline fun <reified T> SessionDataStore.readJson(key: String): T? =
    read(key)?.let { value ->
        try {
            json.decodeFromString<T>(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
