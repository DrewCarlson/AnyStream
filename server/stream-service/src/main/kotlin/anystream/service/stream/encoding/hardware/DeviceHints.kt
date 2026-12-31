/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.getAttribute
import kotlin.io.path.isReadable
import kotlin.io.path.isWritable

/** What to do about messages of ffmpeg, which come from its files nvenc.c, hwcontext_vaapi.c and vaapi_encode.c. */
private val HINTS = listOf(
    "Cannot load lib" to
        "The NVIDIA driver isn't available. Containers need the NVIDIA Container Toolkit and the capabilities compute, video, and utility.",
    "Driver does not support the required nvenc API version" to "The NVIDIA driver is too old. Update it.",
    "OpenEncodeSessionEx failed" to
        "The driver's limit for simultaneous encodes is reached. Close other programs that encode video, then check again.",
    "No usable encoding profile found" to
        "The driver can't encode H.264. Some Linux distributions remove it from Mesa. Install the full driver, or use Docker.",
    "No VA display found" to "The VAAPI driver for this device is missing.",
    "Failed to initialise VAAPI connection" to "The VAAPI driver for this device is missing or too old.",
)

/** What administrators can do when this doesn't work, null when only ffmpeg can explain it. */
internal fun DetectedDevice.findHint(): String? {
    if (isWorking) return null
    val file = device.address?.takeIf { it.startsWith("/dev/") }?.let(Path::of)
    if (file != null && file.exists() && !file.isUsable) {
        val group = file.findGroup()?.let { "group $it" } ?: "the group that owns it"
        return "The server doesn't have access to $file. Add its user to $group."
    }
    return HINTS.firstOrNull { (message) -> problems.values.any { message in it } }?.second
}

internal val Path.isUsable: Boolean get() = isReadable() && isWritable()

/** Containers often have no name for it. */
internal fun Path.findGroup(): Any? = runCatching { getAttribute("unix:gid") }.getOrNull()
