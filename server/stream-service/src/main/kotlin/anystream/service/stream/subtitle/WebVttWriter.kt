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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import java.util.Locale
import kotlin.time.Duration

private const val MPEG_TS_CLOCK = 90

/**
 * @param timestampOffset of the MPEG-TS or fMP4 segments that a segment of [cues] belongs to,
 * null for a file of its own.
 */
fun writeWebVtt(
    cues: List<SubtitleCue>,
    timestampOffset: Duration? = null,
): String =
    buildString {
        append("WEBVTT\n")
        if (timestampOffset != null) {
            append("X-TIMESTAMP-MAP=MPEGTS:${timestampOffset.inWholeMilliseconds * MPEG_TS_CLOCK},LOCAL:00:00:00.000\n")
        }
        cues.forEach { cue ->
            append("\n${cue.start.toTimestamp()} --> ${cue.end.toTimestamp()}")
            if (cue.settings.isNotEmpty()) append(" ${cue.settings}")
            append("\n${cue.text}\n")
        }
    }

private fun Duration.toTimestamp(): String =
    toComponents { hours, minutes, seconds, nanoseconds ->
        "%02d:%02d:%02d.%03d".format(Locale.ROOT, hours, minutes, seconds, nanoseconds / 1_000_000)
    }
