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

/** Ways to show HDR video on other screens, best first. All of them need the colors of the source to be tagged. */
enum class ToneMapper(
    val filter: String,
) {
    /** Only in builds with the zimg library. */
    ZSCALE(
        "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0," +
            "zscale=t=bt709:m=bt709:r=tv,format=yuv420p",
    ),

    /** Fails in older versions of ffmpeg, which don't have these options. */
    SCALE(
        "scale=out_primaries=bt709:out_transfer=bt709:out_color_matrix=bt709:out_range=tv:intent=perceptual,format=yuv420p",
    ),
}
