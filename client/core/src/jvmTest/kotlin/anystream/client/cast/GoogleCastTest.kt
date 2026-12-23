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
package anystream.client.cast

import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class GoogleCastTest :
    FunSpec({
        test("a TV can't reach a server that is only known on this device") {
            listOf("http://localhost:8888/api", "http://127.0.0.1", "http://[::1]:8888", "http://tv.localhost")
                .filter(::canCastFrom)
                .shouldBeEmpty()
            val reachable = listOf("http://192.168.1.5:8888/api", "https://media.example.com", "http://localhost.example.com")
            reachable.filter(::canCastFrom) shouldBe reachable
        }

        test("only known models get more than full HD") {
            listOf(null, "Chromecast").forEach { model ->
                val capabilities = castCapabilities(model)
                capabilities.direct.shouldBeEmpty()
                (capabilities.hls + capabilities.dash).flatMap { it.video }.map { it.codec }.toSet() shouldBe setOf("h264")
            }
            castCapabilities("Chromecast Ultra")
                .dash
                .single()
                .video
                .map { it.codec } shouldContainExactly listOf("h264", "hevc")
        }

        test("the TV loads text subtitles by itself") {
            val image = SubtitleTrack("embedded-1", "hdmv_pgs_subtitle", isImage = true)
            val text = SubtitleTrack("embedded-2", "subrip", url = "http://server/subtitles/embedded-2?token=a")
            PlaybackSource("/video", "video/mp4", subtitleTracks = listOf(image, text)).castSubtitles shouldBe
                listOf(CastSubtitle(2, text, "http://server/subtitles/embedded-2?token=a&format=vtt"))
        }
    })
