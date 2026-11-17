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

import kotlinx.serialization.Serializable
import kotlin.time.Duration

/** [text] is WebVTT markup without blank lines, [settings] are those of a WebVTT cue. */
@Serializable
data class SubtitleCue(
    val start: Duration,
    val end: Duration,
    val text: String,
    val settings: String = "",
)

@Serializable
data class SubtitleCues(
    val cues: List<SubtitleCue>,
    /** False when only those around a position are included. */
    val isComplete: Boolean = true,
)
