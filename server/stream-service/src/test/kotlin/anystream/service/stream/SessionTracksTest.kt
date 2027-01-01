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
package anystream.service.stream

import anystream.db.TitleTracks
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.SubtitleMode
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.service.stream.subtitle.belongsTo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path

class SessionTracksTest :
    FunSpec({
        val audio = listOf(
            AudioTrack(0, "aac", language = "eng", isDefault = true),
            AudioTrack(1, "aac", language = "jpn"),
            AudioTrack(2, "aac", language = "eng", isCommentary = true),
        )
        val subtitles = listOf(
            SubtitleTrack("pictures", "hdmv_pgs_subtitle", language = "eng", isImage = true),
            SubtitleTrack("signs", "ass", language = "eng", isForced = true),
            SubtitleTrack("full", "ass", language = "eng"),
            SubtitleTrack("german", "subrip", language = "deu"),
        )

        val file = MediaLinkId("file")

        fun wishes(
            choice: TrackChoice = TrackChoice(),
            remembered: TitleTracks = TitleTracks(),
            preferences: TrackPreferences = TrackPreferences(),
            originalLanguage: String? = null,
        ) = TrackWishes(file, choice, remembered, preferences, originalLanguage)

        fun TrackWishes.choose(
            tracks: List<SubtitleTrack> = subtitles.filterNot { it.isImage },
            isVideoEncoded: Boolean = false,
        ): Pair<Int?, String?> {
            val chosen = chooseAudio(audio)
            return chosen?.index to chooseSubtitle(tracks, chosen, isVideoEncoded)?.id
        }

        test("the choice in the player wins over remembered tracks, and those over languages") {
            val preferences = TrackPreferences(listOf("deu"), subtitleMode = SubtitleMode.ALWAYS)
            // From another episode, where the order is different.
            val remembered = TitleTracks(
                audio = AudioTrack(4, "ac3", language = "ja"),
                subtitle = SubtitleTrack("other", "subrip", language = "en"),
            )
            wishes(preferences = preferences).choose() shouldBe (0 to "german")
            wishes(remembered = remembered, preferences = preferences).choose() shouldBe (1 to "full")
            wishes(TrackChoice(2, "german"), remembered, preferences).choose() shouldBe (2 to "german")
        }

        test("the original language is the one of the title") {
            val original = TrackPreferences(listOf(ORIGINAL_LANGUAGE, "deu"), listOf("eng"), SubtitleMode.FOREIGN_AUDIO)
            // Somebody who wants to hear Japanese doesn't have to understand it.
            wishes(preferences = original, originalLanguage = "ja").choose() shouldBe (1 to "full")
            wishes(preferences = original).choose().first shouldBe 0
            wishes(preferences = original, originalLanguage = "fr").choose().first shouldBe 0
        }

        test("hidden subtitles stay hidden until others are chosen") {
            val always = TrackPreferences(subtitleMode = SubtitleMode.ALWAYS)
            wishes(remembered = TitleTracks(hidesSubtitles = true), preferences = always).choose().second shouldBe null
            wishes(TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES), preferences = always).choose().second shouldBe null
            wishes(TrackChoice(subtitleTrack = "full"), TitleTracks(hidesSubtitles = true)).choose().second shouldBe "full"
        }

        test("tracks that don't exist or can't be shown fall back to the languages") {
            wishes(TrackChoice(7, "pictures"), TitleTracks(audio = AudioTrack(0, "aac", language = "fra"))).choose() shouldBe
                (0 to "signs")
        }

        test("only what was chosen is remembered") {
            val tracks = SessionTracks(audio, subtitles, subtitle = null, subtitleFiles = emptyMap())
            val withAudio = tracks.remember(TrackChoice(audioTrack = 1), TitleTracks(), file)
            withAudio shouldBe TitleTracks(audio = audio[1])
            val hidden = tracks.remember(TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES), withAudio, file)
            hidden shouldBe TitleTracks(audio = audio[1], hidesSubtitles = true)
            tracks.remember(TrackChoice(audioTrack = 0), hidden, file) shouldBe TitleTracks(audio[0], hidesSubtitles = true)
            tracks.remember(TrackChoice(subtitleTrack = "full"), hidden, file) shouldBe TitleTracks(audio[1], subtitles[2])
            tracks.remember(TrackChoice(9, "unknown"), hidden, file) shouldBe hidden
        }

        test("a chosen image is remembered for its file, others rather show text") {
            val pictures = subtitles[0]
            val tracks = SessionTracks(audio, subtitles, subtitle = null, subtitleFiles = emptyMap())
            val remembered = tracks.remember(TrackChoice(subtitleTrack = "pictures"), TitleTracks(hidesSubtitles = true), file)
            remembered shouldBe TitleTracks(subtitle = pictures, imageSubtitleFile = file)
            tracks.remember(TrackChoice(audioTrack = 1), remembered, MediaLinkId("other")) shouldBe remembered.copy(audio = audio[1])
            tracks.remember(TrackChoice(subtitleTrack = "full"), remembered, file) shouldBe TitleTracks(subtitle = subtitles[2])

            wishes(TrackChoice(subtitleTrack = "pictures")).choose(subtitles).second shouldBe "pictures"
            wishes(remembered = remembered).choose(subtitles).second shouldBe "pictures"
            val otherFile = remembered.copy(imageSubtitleFile = MediaLinkId("other"))
            wishes(remembered = otherFile).choose(subtitles).second shouldBe "full"
            wishes(remembered = otherFile).choose(listOf(pictures, subtitles[3])).second shouldBe "pictures"
            // Text for another purpose is no replacement.
            wishes(remembered = otherFile).choose(subtitles.take(2)).second shouldBe "pictures"
        }

        test("remembered text is only replaced by an image when the video is encoded anyway") {
            val remembered = TitleTracks(subtitle = SubtitleTrack("other", "subrip", language = "en"))
            val tracks = listOf(subtitles[0], subtitles[3])
            wishes(remembered = remembered).choose(tracks).second shouldBe null
            wishes(remembered = remembered).choose(tracks, isVideoEncoded = true).second shouldBe "pictures"
            wishes(remembered = remembered).choose(subtitles, isVideoEncoded = true).second shouldBe "full"
        }

        test("the remembered language wins when an image is drawn anyway") {
            val remembered = TitleTracks(subtitle = SubtitleTrack("other", "subrip", language = "en"))
            val german = TrackPreferences(subtitleLanguages = listOf("de"), subtitleMode = SubtitleMode.ALWAYS)
            val germanPictures = subtitles[0].copy(id = "german pictures", language = "deu")
            val wishes = wishes(remembered = remembered, preferences = german)
            wishes.choose(listOf(germanPictures, subtitles[0])).second shouldBe "pictures"
            wishes.choose(listOf(germanPictures)).second shouldBe "german pictures"
            // Text needs no encoding.
            wishes.choose(listOf(subtitles[3], subtitles[0])).second shouldBe "german"
        }

        test("subtitles belong to the closest video") {
            val video = Path("/movies/Alien/Alien.mkv")

            fun belongs(
                subtitle: String,
                vararg others: String,
            ) = belongsTo(Path(subtitle), video, others.map(::Path))

            belongs("/movies/Alien/Alien.en.srt") shouldBe true
            belongs("/movies/Alien/Subs/2_English.srt") shouldBe true
            belongs("/movies/Alien 4K/Alien.en.srt") shouldBe false
            belongs("/movies/Alien/Alien.Extended.en.srt", "/movies/Alien/Alien.Extended.mkv") shouldBe false
            belongs("/movies/Alien/Alien.en.srt", "/movies/Alien/Alien.Extended.mkv") shouldBe true
            belongs("/movies/Alien/English.srt", "/movies/Alien/Alien.Extended.mkv") shouldBe true
            belongs("/movies/Alien/4K/English.srt", "/movies/Alien/4K/Alien.mkv") shouldBe false
            belongs("/movies/Alien/4K/Alien.en.srt", "/movies/Alien/4K/Alien.mkv") shouldBe false
            // The name tells more than the folder, and only one of them can have it.
            val film = Path("/movies/Alien/4K/Film.mkv")
            belongs("/movies/Alien/4K/Alien.en.srt", "$film") shouldBe true
            belongsTo(Path("/movies/Alien/4K/Alien.en.srt"), film, listOf(video)) shouldBe false
        }
    })
