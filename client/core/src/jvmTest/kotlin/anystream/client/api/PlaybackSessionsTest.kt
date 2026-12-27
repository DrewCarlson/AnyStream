/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.client.api

import anystream.client.json
import anystream.models.AudioTitle
import anystream.models.DynamicRange
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamDetails
import anystream.models.UserId
import anystream.models.api.PlaybackSessions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlaybackSessionsTest :
    FunSpec({
        val session = PlaybackSession(
            id = PlaybackSessionId("session"),
            state = PlaybackState(
                id = PlaybackStateId("state"),
                mediaLinkId = MediaLinkId("link"),
                metadataId = MetadataId("movie"),
                userId = UserId("user"),
                position = 0.seconds,
                runtime = 1.hours,
                createdAt = Instant.fromEpochSeconds(0),
                updatedAt = Instant.fromEpochSeconds(0),
            ),
            method = PlaybackMethod.HLS_PARTIAL,
            reasons = setOf(PlaybackReason.AUDIO_CODEC, PlaybackReason.KEYFRAMES),
        )
        val encoded = json.encodeToString(PlaybackSessions(listOf(session)))

        test("sessions keep their method and reasons") {
            json.decodeFromString<PlaybackSessions>(encoded).sessions shouldBe listOf(session)
        }

        test("methods and reasons of newer servers are ignored") {
            val newer = encoded.replace("HLS_PARTIAL", "TELEPATHY").replace("KEYFRAMES", "MOON_PHASE")
            json.decodeFromString<PlaybackSessions>(newer).sessions shouldBe
                listOf(session.copy(method = null, reasons = setOf(PlaybackReason.AUDIO_CODEC)))
        }

        test("the details of a stream are optional") {
            val details = StreamDetails("mkv", "hevc", 3840, 2160, DynamicRange.HDR10, "eac3", 6, 24_000_000)
            val detailed = session.copy(
                isPaused = true,
                device = "Living room",
                client = "Android TV",
                audioTitle = AudioTitle("Song", "Artist", MetadataId("album")),
                source = details,
                output = details.copy(container = "hls", videoCodec = "h264"),
                previewsUrl = "/api/image/previews/link",
                isRemote = true,
                isBuffering = false,
                startedAt = Instant.fromEpochSeconds(5),
                bandwidth = 8_100_000,
                group = listOf(UserId("user"), UserId("other")),
                canControl = true,
                replaces = PlaybackSessionId("previous"),
            )
            val text = json.encodeToString(PlaybackSessions(listOf(detailed)))
            json.decodeFromString<PlaybackSessions>(text).sessions shouldBe listOf(detailed)
            json
                .decodeFromString<PlaybackSessions>(text.replace("HDR10", "HDR_NEXT"))
                .sessions
                .single()
                .source shouldBe details.copy(dynamicRange = null)

            val added = "isPaused|device|client|audioTitle|source|output|isOptimized|previewsUrl|" +
                "isRemote|isBuffering|startedAt|bandwidth|group|canControl|replaces"
            val older = json.encodeToString(session).replace(Regex(",\"($added)\":(null|false|\\[\\])"), "")
            json.decodeFromString<PlaybackSession>(older) shouldBe session
        }

        test("the sessions of older servers are not known") {
            val older = """{"playbackStates":[],"transcodeSessions":{},"users":{},"mediaLookups":{}}"""
            json.decodeFromString<PlaybackSessions>(older).sessions shouldBe emptyList()
        }
    })
