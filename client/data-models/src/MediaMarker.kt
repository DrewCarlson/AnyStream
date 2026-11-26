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
package anystream.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Duration

enum class MediaMarkerType {
    CHAPTER,
    INTRO,
    RECAP,
    CREDITS,
}

/** A part of a video, several can overlap. */
data class MediaMarker(
    val type: MediaMarkerType,
    val start: Duration,
    val end: Duration,
    val title: String? = null,
)

/** Before that they are part of the opening, or of the first episodes in a file with several. */
private const val CREDITS_SHARE = 0.8

/** Where the credits start, null when they aren't known. From there on a title counts as watched. */
fun List<MediaMarker>.findCreditsStart(duration: Duration): Duration? =
    filter { it.type == MediaMarkerType.CREDITS && duration.isPositive() && it.start >= duration * CREDITS_SHARE }.minOfOrNull { it.start }

/** Leaves out markers of types that this version doesn't know. */
internal object MediaMarkersSerializer : KSerializer<List<MediaMarker>> {
    @Serializable
    private class Entry(
        val type: String,
        val start: Duration,
        val end: Duration,
        val title: String? = null,
    )

    private val delegate = ListSerializer(Entry.serializer())
    override val descriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: List<MediaMarker>,
    ) = delegate.serialize(encoder, value.map { Entry(it.type.name, it.start, it.end, it.title) })

    override fun deserialize(decoder: Decoder): List<MediaMarker> =
        delegate.deserialize(decoder).mapNotNull { entry ->
            val type = MediaMarkerType.entries.find { it.name == entry.type } ?: return@mapNotNull null
            MediaMarker(type, entry.start, entry.end, entry.title)
        }
}
