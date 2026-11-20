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
package anystream.service.stream.subtitle

import anystream.models.AudioTrack
import anystream.models.SubtitleMode
import anystream.models.SubtitleTrack
import anystream.models.TrackPreferences
import anystream.models.isSameLanguage
import anystream.models.languageTag
import anystream.models.normalizeLanguage
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class TrackSelectionTest :
    FunSpec({
        test("language codes of all kinds are the same language") {
            isSameLanguage("de", "ger") shouldBe true
            isSameLanguage("deu", "GER") shouldBe true
            isSameLanguage("pt-BR", "por") shouldBe true
            isSameLanguage("eng", "ger") shouldBe false
            isSameLanguage(null, null) shouldBe false
            isSameLanguage("tlh", "tlh") shouldBe true
            normalizeLanguage("Castilian") shouldBe "spa"
            normalizeLanguage("fre") shouldBe "fra"
            normalizeLanguage("1080p").shouldBeNull()
            normalizeLanguage("Greek") shouldBe "ell"
            normalizeLanguage("Hebrew") shouldBe "heb"
        }

        test("Norwegian is either of its written forms") {
            isSameLanguage("no", "nob") shouldBe true
            isSameLanguage("nn", "nor") shouldBe true
            isSameLanguage("nob", "nno") shouldBe false
        }

        test("players get valid language tags") {
            languageTag("ger") shouldBe "de"
            languageTag("pt-BR") shouldBe "pt"
            languageTag("fil") shouldBe "fil"
            languageTag("en\",URI=\"x").shouldBeNull()
            languageTag(null).shouldBeNull()
        }

        test("labels start with the language") {
            fun label(
                title: String?,
                language: String? = "eng",
                sdh: Boolean = false,
            ) = SubtitleTrack("id", "subrip", language, title, isHearingImpaired = sdh).label

            label(null) shouldBe "English"
            label("SDH", sdh = true) shouldBe "English (SDH)"
            label("English SDH", sdh = true) shouldBe "English SDH"
            label("Signs") shouldBe "English - Signs"
            label("Signs", language = null) shouldBe "Signs"
            label(" ", language = null, sdh = true) shouldBe "Unknown (SDH)"
            SubtitleTrack("id", "subrip", "eng", isForced = true, isExternal = true).label shouldBe "English (Forced, External)"
        }

        test("labels of audio tracks contain the format") {
            AudioTrack(0, "eac3", 6, "eng").label shouldBe "English · 5.1 Dolby Digital Plus"
            AudioTrack(0, "aac", 2, "eng", "Director", isCommentary = true).label shouldBe "English - Director (Commentary) · Stereo AAC"
            AudioTrack(0, "dts", 6, null, "DTS 5.1").label shouldBe "DTS 5.1"
            AudioTrack(0, "unknown").label shouldBe "Unknown"
        }

        test("names of subtitle files are understood") {
            fun describe(name: String) = describeSubtitleFile("id", Path(name), "It.Is.Over.2020").shouldNotBeNull()

            describe("It.Is.Over.2020.srt").language.shouldBeNull()
            describe("It.Is.Over.2020.en.forced.srt").run {
                language shouldBe "eng"
                isForced shouldBe true
                codec shouldBe "subrip"
            }
            describe("it.is.over.2020.ger.sdh.ass").run {
                language shouldBe "deu"
                isHearingImpaired shouldBe true
                label shouldBe "German (SDH, External)"
            }
            describe("2_English.srt").language shouldBe "eng"
            describe("It.Is.Over.2020.hi.srt").run {
                language shouldBe "hin"
                isHearingImpaired shouldBe false
            }
            describe("It.Is.Over.2020.en.hi.srt").run {
                language shouldBe "eng"
                isHearingImpaired shouldBe true
            }
            describe("It.Is.Over.2020.eng.Signs.and.Songs.ass").run {
                language shouldBe "eng"
                isForced shouldBe true
            }
            describe("It.Is.Over.2020.en.commentary.srt").isCommentary shouldBe true
        }

        test("regions in file names are not languages") {
            listOf(
                "pt-BR" to "por",
                "pt_BR.forced" to "por",
                "fr-CA" to "fra",
                "es-AR" to "spa",
                "es-419" to "spa",
                "zh-TW" to "zho",
                "zh-Hant-TW" to "zho",
                "en-hi" to "eng",
            ).forEach { (tag, language) ->
                describeSubtitleFile("id", Path("Movie.$tag.srt"), "Movie")?.language shouldBe language
            }
            listOf(
                "Spanish (Latin America)" to "Spanish (Latin America) (External)",
                "Movie.es.Latin American" to "Spanish - es.Latin American (External)",
                "Movie.English (UK)" to "English (UK) (External)",
                "Movie.pt.br" to "Portuguese - pt.br (External)",
                "Movie.pt-BR" to "Portuguese - pt-BR (External)",
                "Movie.sr.latin" to "Serbian - sr.latin (External)",
                "Movie.uk" to "Ukrainian (External)",
            ).forEach { (name, label) ->
                describeSubtitleFile("id", Path("$name.srt"), "Movie")?.label shouldBe label
            }
        }

        test("pictures are not offered as text") {
            val dir = tempdir().toPath()
            val vobSub = dir.resolve("Movie.sub").apply { writeBytes(byteArrayOf(0, 0, 1, 0xBA.toByte(), 0x44)) }
            val microDvd = dir.resolve("Movie.en.sub").apply { writeText("{1}{2}Hi") }
            describeSubtitleFile("id", vobSub, "Movie").shouldBeNull()
            describeSubtitleFile("id", dir.resolve("Movie.idx"), "Movie").shouldBeNull()
            describeSubtitleFile("id", microDvd, "Movie")?.language shouldBe "eng"
        }

        test("audio follows the preferred languages, then the file") {
            val tracks = listOf(
                AudioTrack(0, "ac3", language = "ger"),
                AudioTrack(1, "aac", language = "eng", isCommentary = true),
                AudioTrack(2, "dts", language = "eng"),
                AudioTrack(3, "aac", language = "fre", isDefault = true),
            )
            selectAudioTrack(tracks, TrackPreferences())?.index shouldBe 3
            selectAudioTrack(tracks, TrackPreferences(listOf("en")))?.index shouldBe 2
            selectAudioTrack(tracks, TrackPreferences(listOf("es", "de")))?.index shouldBe 0
            selectAudioTrack(tracks, TrackPreferences(listOf("es")))?.index shouldBe 3
            selectAudioTrack(emptyList(), TrackPreferences()).shouldBeNull()
        }

        test("subtitles depend on the language of the audio") {
            val tracks = listOf(
                SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true),
                SubtitleTrack("sdh", "subrip", "eng", isHearingImpaired = true),
                SubtitleTrack("full", "subrip", "eng"),
                SubtitleTrack("forced", "subrip", "eng", isForced = true),
                SubtitleTrack("german", "subrip", "ger", isDefault = true),
            )

            fun select(
                mode: SubtitleMode,
                audio: String?,
                sdh: Boolean = false,
            ) = selectSubtitleTrack(tracks, audio, TrackPreferences(listOf("en"), emptyList(), mode, sdh))?.id

            select(SubtitleMode.OFF, "jpn").shouldBeNull()
            select(SubtitleMode.FORCED, "eng") shouldBe "forced"
            select(SubtitleMode.FORCED, "jpn").shouldBeNull()
            select(SubtitleMode.FOREIGN_AUDIO, "eng") shouldBe "forced"
            select(SubtitleMode.FOREIGN_AUDIO, "jpn") shouldBe "full"
            select(SubtitleMode.ALWAYS, "eng", sdh = true) shouldBe "sdh"
            val spanish = TrackPreferences(subtitleLanguages = listOf("es"), subtitleMode = SubtitleMode.ALWAYS)
            // Foreign parts are still translated.
            selectSubtitleTrack(tracks, "eng", spanish)?.id shouldBe "forced"
            selectSubtitleTrack(tracks, "jpn", spanish).shouldBeNull()

            val foreign = TrackPreferences(subtitleLanguages = listOf("en"), subtitleMode = SubtitleMode.FOREIGN_AUDIO)
            selectSubtitleTrack(tracks, "jpn", foreign)?.id shouldBe "full"
            selectSubtitleTrack(tracks, "eng", foreign)?.id shouldBe "forced"
        }

        test("forced subtitles need a hint when the language of the audio is unknown") {
            val tracks = listOf("cze", "ger", "eng").map { SubtitleTrack(it, "subrip", it, isForced = true) }
            selectSubtitleTrack(tracks, null, TrackPreferences()).shouldBeNull()
            selectSubtitleTrack(tracks, null, TrackPreferences(listOf("en")))?.id shouldBe "eng"
            selectSubtitleTrack(tracks, null, TrackPreferences(subtitleLanguages = listOf("es"))).shouldBeNull()
            selectSubtitleTrack(tracks.take(1), null, TrackPreferences())?.id shouldBe "cze"
            selectSubtitleTrack(tracks + tracks[1].copy(id = "default", isDefault = true), null, TrackPreferences())?.id shouldBe "default"
        }

        test("tracks without a language are the last resort") {
            val always = TrackPreferences(listOf("en"), subtitleMode = SubtitleMode.ALWAYS)
            val unknown = SubtitleTrack("unknown", "subrip", isDefault = true)
            val english = SubtitleTrack("english", "subrip", "eng")
            selectSubtitleTrack(listOf(unknown, english), "jpn", always)?.id shouldBe "english"
            selectSubtitleTrack(listOf(unknown), "jpn", always)?.id shouldBe "unknown"

            val forced = listOf(unknown.copy(isForced = true), english.copy(isForced = true))
            selectSubtitleTrack(forced, "eng", TrackPreferences())?.id shouldBe "english"
            selectSubtitleTrack(forced, "jpn", TrackPreferences())?.id shouldBe "unknown"
        }

        test("commentary only wins when there is nothing else") {
            val always = TrackPreferences(listOf("en"), subtitleMode = SubtitleMode.ALWAYS)
            val commentary = SubtitleTrack("commentary", "subrip", "eng", isDefault = true, isCommentary = true)
            val image = SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true)
            selectSubtitleTrack(listOf(commentary, image), "jpn", always)?.id shouldBe "image"
            selectSubtitleTrack(listOf(commentary), "jpn", always)?.id shouldBe "commentary"
        }

        context("images") {
            val image = SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true, isDefault = true)
            val forcedImage = image.copy(id = "forced image", isForced = true)
            val images = listOf(image, forcedImage)
            val english = TrackPreferences(listOf("en"), listOf("en", "de"))

            test("text in any wanted language wins") {
                val german = SubtitleTrack("german", "subrip", "ger", isHearingImpaired = true)
                val french = SubtitleTrack("french", "subrip", "fre")
                val always = english.copy(subtitleMode = SubtitleMode.ALWAYS)
                selectSubtitleTrack(images + german, "eng", always, isVideoEncoded = true)?.id shouldBe "german"
                selectSubtitleTrack(images + french, "eng", always)?.id shouldBe "image"
                val forcedGerman = german.copy(id = "forced german", isForced = true)
                selectSubtitleTrack(images + forcedGerman, null, english, isVideoEncoded = true)?.id shouldBe "forced german"
            }

            test("are selected when full subtitles are wanted") {
                selectSubtitleTrack(images, "eng", english.copy(subtitleMode = SubtitleMode.ALWAYS))?.id shouldBe "image"
                val foreign = english.copy(subtitleMode = SubtitleMode.FOREIGN_AUDIO)
                selectSubtitleTrack(images, "jpn", foreign)?.id shouldBe "image"
                selectSubtitleTrack(images, "eng", foreign).shouldBeNull()
                selectSubtitleTrack(images, "eng", foreign, isVideoEncoded = true)?.id shouldBe "forced image"
            }

            test("of a commentary are never selected") {
                val always = english.copy(subtitleMode = SubtitleMode.ALWAYS)
                val commentary = image.copy(id = "commentary", isCommentary = true)
                val forced = SubtitleTrack("forced", "subrip", "eng", isForced = true)
                listOf(false, true).forEach { isVideoEncoded ->
                    selectSubtitleTrack(listOf(forced, commentary), "eng", always, isVideoEncoded)?.id shouldBe "forced"
                    selectSubtitleTrack(listOf(commentary), "eng", always, isVideoEncoded).shouldBeNull()
                }
            }

            test("for foreign parts need a video that is encoded anyway") {
                selectSubtitleTrack(images, "eng", english).shouldBeNull()
                selectSubtitleTrack(images, "eng", english, isVideoEncoded = true)?.id shouldBe "forced image"
                selectSubtitleTrack(listOf(image), "eng", english, isVideoEncoded = true).shouldBeNull()
                selectSubtitleTrack(images, "eng", english.copy(subtitleMode = SubtitleMode.OFF), isVideoEncoded = true).shouldBeNull()
            }
        }
    })
