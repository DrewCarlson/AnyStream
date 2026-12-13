/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import anystream.media.analyzer.FFMPEG_DIR
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

class MusicCoverReaderTest :
    FunSpec({
        val dir = tempdir().toPath()

        test("pictures are converted unless they are huge").config(enabled = FFMPEG_DIR != null) {
            fun picture(
                width: Int,
                height: Int,
            ): Path {
                val file = dir.resolve("$width.png")
                ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY), "png", file.toFile())
                return file
            }
            val reader = MusicCoverReader(FFMPEG_DIR!!.resolve("ffmpeg"))
            reader.read(picture(700, 600)).shouldNotBeNull()
            reader.read(picture(7_000, 6_000)).shouldBeNull()
        }
    })
