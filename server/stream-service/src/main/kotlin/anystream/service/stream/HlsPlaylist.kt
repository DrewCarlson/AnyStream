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
package anystream.service.stream

import java.util.Locale
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit.SECONDS

internal fun createHlsPlaylist(
    name: String,
    token: String,
    plan: StreamPlan,
): String {
    val durations = plan.segmentStarts.indices.map(plan::segmentDuration)
    return buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-VERSION:${if (plan.isFmp4) 7 else 3}")
        appendLine("#EXT-X-TARGETDURATION:${ceil(durations.max().toDouble(SECONDS)).toInt()}")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        if (plan.isFmp4) {
            appendLine("#EXT-X-MAP:URI=\"$token-$name-init.${plan.segmentExtension}\"")
        }
        durations.forEachIndexed { index, duration ->
            appendLine("#EXTINF:${duration.toExtInf()},")
            appendLine("$token-$name-$index.${plan.segmentExtension}")
        }
        appendLine("#EXT-X-ENDLIST")
    }
}

private fun Duration.toExtInf(): String = "%.3f".format(Locale.ROOT, toDouble(SECONDS))
