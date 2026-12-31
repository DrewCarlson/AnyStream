/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus
import anystream.models.api.ManagedUser
import anystream.presentation.account.count
import anystream.presentation.account.timeAgo
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Why there is no list of devices to look at, or null. */
val HardwareStatus.summary: String?
    get() = when {
        !isEnabled -> "Hardware acceleration is off. Your CPU transcodes all videos."
        isDetecting -> "Checking your hardware…"
        ffmpegVersion == null -> "FFmpeg didn't start, so videos can't be transcoded. Check the path to FFmpeg."
        devices.none { it.isWorking } -> "No supported video accelerator found. Your CPU transcodes all videos."
        else -> null
    }

val HardwareDeviceStatus.summary: String
    get() {
        if (!isWorking) return hint ?: "Not working"
        val limit = maxConversions?.let { " of $it max" }.orEmpty()
        val conversions = when (running) {
            0 -> "Ready"
            1 -> "Transcoding 1 video$limit"
            else -> "Transcoding $running videos$limit"
        }
        return listOfNotNull(conversions, load?.let { "${(it * 100).roundToInt()}% busy" }).joinToString(" · ")
    }

private fun Long.toTimeAgo(now: Instant): String = Instant.fromEpochMilliseconds(this).toTimeAgo(now)

internal fun Instant.toTimeAgo(now: Instant): String = timeAgo(now - this).replaceFirstChar(Char::lowercase)
