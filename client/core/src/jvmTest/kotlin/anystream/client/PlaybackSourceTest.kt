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
package anystream.client

import anystream.models.AudioMode
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.PlaybackSource
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class PlaybackSourceTest :
    FunSpec({
        val markers = listOf(
            MediaMarker(MediaMarkerType.CHAPTER, 0.seconds, 30.seconds, "Opening"),
            MediaMarker(MediaMarkerType.INTRO, 0.seconds, 30.seconds),
        )

        test("sources of older servers have no previews and markers") {
            val source = json.decodeFromString<PlaybackSource>("""{"url":"/video","mimeType":"video/mp4"}""")
            source.masterUrl.shouldBeNull()
            source.previewsUrl.shouldBeNull()
            source.markers.shouldBeEmpty()
            source.isNightModeOn.shouldBeNull()
        }

        test("night mode is only known when the server offers it") {
            val source = PlaybackSource("/video", "video/mp4", audioModes = setOf(AudioMode.NIGHT))
            source.isNightModeOn shouldBe false
            val changed = source.copy(audioMode = AudioMode.NIGHT)
            changed.isNightModeOn shouldBe true
            val text = json.encodeToString(changed)
            json.decodeFromString<PlaybackSource>(text) shouldBe changed
            json.decodeFromString<PlaybackSource>(text.replace("NIGHT", "KARAOKE")).run {
                audioModes.shouldBeEmpty()
                audioMode.shouldBeNull()
            }
        }

        test("markers survive the transport") {
            val source = PlaybackSource("/video", "video/mp4", previewsUrl = "/previews", markers = markers)
            json.decodeFromString<PlaybackSource>(json.encodeToString(source)) shouldBe source
        }

        test("types of newer servers are left out") {
            val source = json.encodeToString(PlaybackSource("/video", "video/mp4", markers = markers))
            json.decodeFromString<PlaybackSource>(source.replace("CHAPTER", "COMMERCIAL")).markers shouldBe markers.drop(1)
        }
    })
