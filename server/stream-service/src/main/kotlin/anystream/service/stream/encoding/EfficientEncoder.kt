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
package anystream.service.stream.encoding

/** The encoder has to be faster than the player by this factor, as it is not the only thing the server does. */
private const val MIN_SPEED = 1.5

/**
 * Hardware that encodes to HEVC or AV1. There is no software for them that is fast enough on most servers.
 *
 * @param pixelRate how many pixels it encodes in a second.
 */
data class EfficientEncoder(
    val target: VideoTarget,
    val encoder: VideoEncoder,
    val pixelRate: Double,
) {
    internal fun isFastEnough(
        size: FrameSize,
        frameRate: Double,
    ): Boolean = size.width.toDouble() * size.height * frameRate * MIN_SPEED <= pixelRate
}
