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
package anystream.acquisition.decision

import anystream.models.DownloadProtocol
import anystream.models.RefusalReason
import anystream.models.StreamEncoding
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleaseScorePart
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

private const val FILM = "Alien.1979.1080p"
private const val REFUSED = -1
private const val UNSURE = -2

/** The points of a policy with only this [item], or how it's refused. */
private fun rate(
    item: PolicyItem,
    subject: PreferenceSubject,
): Int {
    val part = policyOf(item).scoreOf(subject).parts.single()
    return when {
        part.isRefused -> REFUSED
        part.isUnsure -> UNSURE
        else -> part.points
    }
}

class PolicyScoreTest :
    FunSpec({
        fun check(
            item: PolicyItem,
            vararg names: Pair<String, Int>,
            change: (PreferenceSubject) -> PreferenceSubject = { it },
        ) = names.forEach { (name, points) -> withClue(name) { rate(item, change(subject(name))) shouldBe points } }

        context("points") {
            test("go down evenly from the first choice to the last one") {
                check(
                    item(PolicyType.CODEC, "av1", "hevc", "h264"),
                    "$FILM.WEB-DL.AV1-A" to 1000,
                    "$FILM.WEB-DL.x265-A" to 500,
                    "$FILM.WEB-DL.x264-A" to 0,
                )
                val four = item(PolicyType.AUDIO, "small", "atmos", "dts", "lossless", points = 5)
                check(four, "$FILM.BluRay.DTS.x264-A" to 167, "$FILM.BluRay.FLAC.x264-A" to 0)
            }

            test("are all or nothing for one choice") {
                check(item(PolicyType.CODEC, "hevc"), "$FILM.WEB-DL.x265-A" to 1000, "$FILM.WEB-DL.x264-A" to 0)
            }

            test("don't count those that are never taken") {
                val list = item(PolicyType.CODEC, "!av1", "hevc", "h264")
                check(list, "$FILM.WEB-DL.x265-A" to 1000, "$FILM.WEB-DL.x264-A" to 0, "$FILM.WEB-DL.AV1-A" to REFUSED)
            }

            test("are those of the last choice when nothing is known") {
                check(item(PolicyType.CODEC, "av1", "hevc"), "$FILM.WEB-DL-A" to 0)
                check(item(PolicyType.CODEC, "av1", "!hevc"), "$FILM.WEB-DL-A" to UNSURE)
                check(
                    item(PolicyType.CODEC, "av1", missing = PolicyMissing.REFUSE),
                    "$FILM.WEB-DL-A" to UNSURE,
                    "$FILM.WEB-DL.x264-A" to REFUSED,
                )
            }

            test("a list that only refuses has none") {
                val policy = policyOf(item(PolicyType.GROUP, "!BAD"), item(PolicyType.CODEC, "hevc"))
                policy.scoreOf(subject("$FILM.WEB-DL.x265-GOOD")).percent shouldBe 100
                policy.scoreOf(subject("$FILM.WEB-DL.x265-bad")).refused shouldBe "bad"
            }

            test("an item that is off only refuses what is set to never") {
                val policy = policyOf(item(PolicyType.PICTURE, "1080p", "!2160p", points = 0), item(PolicyType.CODEC, "hevc"))
                policy.scoreOf(subject("Alien.1979.720p.WEB-DL.x265-A")).run { refused to percent } shouldBe (null to 100)
                policy.scoreOf(subject("Alien.1979.2160p.WEB-DL.x265-A")).refused shouldBe "4K"
            }

            test("an item of a newer server doesn't count") {
                val policy = policyOf(item("smell", "roses"), item(PolicyType.CODEC, "hevc").copy(missing = null))
                policy.scoreOf(subject("$FILM.WEB-DL.x264-A")).run { parts.size to percent } shouldBe (0 to 100)
            }
        }

        context("picture") {
            val plain = item(PolicyType.PICTURE, "1080p", "720p", "sd")

            test("a resolution has all usual sources") {
                check(
                    plain,
                    "$FILM.BluRay.x264-A" to 1000,
                    "$FILM.WEBRip.x264-A" to 1000,
                    "$FILM.HDTV.x264-A" to 1000,
                    "Alien.1979.720p.HDTV.x264-A" to 500,
                    "Alien.1979.DVDRip.x264-A" to 0,
                    "Alien.1979.2160p.WEB-DL.x265-A" to REFUSED,
                    "$FILM.BluRay.Remux.AVC-A" to REFUSED,
                )
            }

            test("something finer counts more than the resolution") {
                val fine = item(PolicyType.PICTURE, "1080p/remux", "1080p/bluray", "1080p", "1080p/tv", "720p/web")
                check(
                    fine,
                    "$FILM.BluRay.Remux.AVC-A" to 1000,
                    "$FILM.BluRay.x264-A" to 750,
                    "$FILM.WEB-DL.x264-A" to 500,
                    "$FILM.HDTV.x264-A" to 250,
                    "Alien.1979.720p.WEB-DL.x264-A" to 0,
                    "Alien.1979.720p.BluRay.x264-A" to REFUSED,
                )
                check(item(PolicyType.PICTURE, "1080p", "!1080p/tv"), "$FILM.HDTV.x264-A" to REFUSED, "$FILM.WEB-DL.x264-A" to 1000)
            }

            test("copies from cinemas are never taken") {
                for (policy in listOf(policyOf(plain), policyOf(item(PolicyType.CODEC, "h264")))) {
                    val reasons = decide(movieRelease(nameOf("Alien.1979.1080p.HDCAM.x264-A")), profile = policy).reasons
                    reasons shouldContainExactly listOf(RefusalReason.QUALITY_NOT_WANTED)
                }
            }
        }

        context("languages") {
            val both = item(PolicyType.LANGUAGE, "original+server", "original", "server")

            fun rateFrench(
                name: String,
                item: PolicyItem = both,
                multi: Set<String> = emptySet(),
                original: String? = "fra",
            ) = rate(item, subject(name, original = original, multi = multi))

            test("the best choice of a title in another language") {
                rateFrench("$FILM.WEB-DL.DUAL.x264-A") shouldBe 1000
                rateFrench("$FILM.WEB-DL.x264-A") shouldBe 500
                rateFrench("$FILM.FRENCH.WEB-DL.x264-A") shouldBe 500
                rateFrench("$FILM.ENGLISH.WEB-DL.x264-A") shouldBe 0
                rateFrench("$FILM.GERMAN.WEB-DL.x264-A") shouldBe REFUSED
            }

            test("several only have what the site says") {
                val name = "$FILM.MULTi.WEB-DL.x264-A"
                rateFrench(name) shouldBe 500
                rateFrench(name, multi = setOf("fra", "deu")) shouldBe 500
                rateFrench(name, multi = setOf("fra", "eng")) shouldBe 1000
                rateFrench(name, item(PolicyType.LANGUAGE, "original+server", missing = PolicyMissing.REFUSE)) shouldBe UNSURE
                rateFrench(name, item(PolicyType.LANGUAGE, "deu")) shouldBe UNSURE
            }

            test("all choices are the same for a title in the language of the server") {
                check(both, "$FILM.WEB-DL.x264-A" to 1000, "$FILM.DUAL.WEB-DL.x264-A" to 1000, "$FILM.FRENCH.WEB-DL.x264-A" to REFUSED)
                val withoutServer = item(PolicyType.LANGUAGE, "original+server", "original", "!server")
                check(withoutServer, "$FILM.WEB-DL.x264-A" to 1000)
                rateFrench("$FILM.ENGLISH.WEB-DL.x264-A", withoutServer) shouldBe REFUSED
            }

            test("chosen ones, alone and in pairs") {
                val list = item(PolicyType.LANGUAGE, "original+deu", "deu", "any", "!spa")
                rateFrench("$FILM.German.DL.WEB-DL.x264-A", list) shouldBe 1000
                rateFrench("$FILM.German.WEB-DL.x264-A", list) shouldBe 500
                rateFrench("$FILM.Italian.WEB-DL.x264-A", list) shouldBe 0
                rateFrench("$FILM.Spanish.WEB-DL.x264-A", list) shouldBe REFUSED
            }

            test("nobody knows what the original one is") {
                rateFrench("$FILM.WEB-DL.x264-A", original = null) shouldBe 500
                rateFrench("$FILM.WEB-DL.x264-A", item(PolicyType.LANGUAGE, "deu"), original = null) shouldBe UNSURE
            }

            test("extra ones are those that no choice has") {
                val list = item(PolicyType.EXTRA_LANGUAGES, "none", "some")

                fun rateExtra(
                    name: String,
                    streams: List<StreamEncoding> = emptyList(),
                ) = policyOf(both, list).scoreOf(subject(name, original = "fra", streams = streams)).parts.last()
                rateExtra("$FILM.DUAL.WEB-DL.x264-A").value shouldBe "Only my languages"
                rateExtra("$FILM.German.WEB-DL.x264-A").value shouldBe "More languages"
                rateExtra("$FILM.MULTi.WEB-DL.x264-A").value.shouldBeNull()
                rateExtra("$FILM.WEB-DL.x264-A", listOf(sound("fra"), sound("eng"), sound("deu"))).value shouldBe "More languages"
                rateExtra("$FILM.WEB-DL.x264-A", listOf(sound("fra"), sound("deu", title = "Commentary by the director"))).points shouldBe
                    1000
            }
        }

        context("other items") {
            test("the group before") {
                val list = item(PolicyType.GROUP_BEFORE, "same", "other")
                check(list, "$FILM.WEB-DL.x264-FOX" to 1000, "$FILM.WEB-DL.x264-OWL" to 0) { it.copy(isShow = true, followedGroup = "fox") }
                check(list, "$FILM.WEB-DL.x264-OWL" to 1000) { it.copy(isShow = true) }
                policyOf(list).scoreOf(subject("$FILM.WEB-DL.x264-OWL", followedGroup = "FOX")).parts.shouldBeEmpty()
            }

            test("texts, with all others behind the last one") {
                val groups = item(PolicyType.GROUP, "FOX", "OWL")
                check(groups, "$FILM.WEB-DL.x264-fox" to 1000, "$FILM.WEB-DL.x264-OWL" to 500, "$FILM.WEB-DL.x264-LYNX" to 0)
                check(item(PolicyType.SERVICE, "NF"), "$FILM.NF.WEB-DL.x264-A" to 1000, "$FILM.AMZN.WEB-DL.x264-A" to 0)
                val words = item(PolicyType.WORDS, "directors cut", "!open matte")
                check(
                    words,
                    "Alien.1979.Directors.Cut.1080p.WEB-DL.x264-A" to 1000,
                    "$FILM.WEB-DL.x264-A" to 0,
                    "$FILM.Open.Matte.WEB-DL.x264-A" to REFUSED,
                )
            }

            test("HDR") {
                val list = item(PolicyType.HDR, "dv", "hdr10plus", "hdr10", "none", "!dv_only")
                check(
                    list,
                    "Alien.1979.2160p.WEB-DL.DV.HDR10.x265-A" to 1000,
                    "Alien.1979.2160p.WEB-DL.HDR10+.x265-A" to 667,
                    "Alien.1979.2160p.WEB-DL.HDR10.x265-A" to 333,
                    "Alien.1979.2160p.WEB-DL.x265-A" to 0,
                    "Alien.1979.2160p.WEB-DL.DV.x265-A" to REFUSED,
                )
                // It has that as well.
                check(item(PolicyType.HDR, "hdr10", "none"), "Alien.1979.2160p.WEB-DL.DV.HDR10.x265-A" to 1000)
            }

            test("sound") {
                val small = item(PolicyType.AUDIO, "small", "atmos", "lossless")
                check(
                    small,
                    "$FILM.WEB-DL.DDP5.1.Atmos.x264-A" to 1000,
                    "$FILM.BluRay.TrueHD.7.1.Atmos.x264-A" to 500,
                    "$FILM.BluRay.DTS-HD.MA.5.1.x264-A" to 0,
                )
                check(
                    item(PolicyType.AUDIO, "atmos", "!small"),
                    "$FILM.WEB-DL.DDP5.1.Atmos.x264-A" to 1000,
                    "$FILM.WEB-DL.DDP5.1.x264-A" to REFUSED,
                )
                val speakers = item(PolicyType.SPEAKERS, "7.1", "5.1", "stereo")
                check(
                    speakers,
                    "$FILM.BluRay.TrueHD.7.1.x264-A" to 1000,
                    "$FILM.WEB-DL.DDP5.1.x264-A" to 500,
                    "$FILM.WEB-DL.AAC2.0.x264-A" to 0,
                )
            }

            test("color depth, subtitles, size and where it's from") {
                check(item(PolicyType.BIT_DEPTH, "10", "8"), "$FILM.WEB-DL.10bit.x265-A" to 1000, "$FILM.WEB-DL.HDR10.x265-A" to 1000)
                check(
                    item(PolicyType.SUBTITLES, "server"),
                    "$FILM.WEB-DL.x264-A" to 1000,
                ) { it.copy(streams = listOf(video(), subtitle("en"))) }
                val size = item(PolicyType.SIZE, "small", "large")
                check(size, "$FILM.WEB-DL.x264-A" to 1000) { it.copy(sizeBytes = 2 * GB, runtime = 100.minutes) }
                check(size, "$FILM.WEB-DL.x264-A" to 0) { it.copy(sizeBytes = 9 * GB, runtime = 100.minutes) }
                val usenet = ReleaseOffer(DownloadProtocol.USENET, "news")
                check(item(PolicyType.PROTOCOL, "usenet", "torrent"), "$FILM.WEB-DL.x264-A" to 1000) { it.copy(source = usenet) }
                check(item(PolicyType.SITE, "site"), "$FILM.WEB-DL.x264-A" to 1000)
            }
        }

        context("the example of the settings") {
            fun rateEpisode(
                name: String,
                multi: Set<String> = emptySet(),
            ) = showPolicy.scoreOf(subject("Winter.Bakery.S02E05.$name", "fra", multi, followedGroup = "FOX", isShow = true))
            val fox = rateEpisode("1080p.WEB-DL.DUAL.DDP5.1.H.264-FOX")
            val owl = rateEpisode("1080p.WEB.AV1.AAC5.1-OWL")
            val smallFox = rateEpisode("720p.WEB-DL.DUAL.DDP5.1.H.264-FOX")
            val heron = rateEpisode("2160p.WEB-DL.DDP5.1.HEVC-HERON")
            val several = setOf("fra", "eng", "deu", "spa")

            test("has these scores") {
                listOf(fox, owl, smallFox).map { it.percent to it.refused } shouldBe listOf(89 to null, 64 to null, 54 to null)
                heron.refused shouldBe "4K"
            }

            test("Atmos in a small format has all points for the sound") {
                rateEpisode("MULTi.1080p.WEB-DL.DDP5.1.Atmos.HEVC-LYNX", several).percent shouldBe 73
                rateEpisode("MULTi.1080p.WEB-DL.TrueHD.5.1.Atmos.HEVC-LYNX", several).percent shouldBe 71
            }

            test("each part can be explained") {
                fox.toModel().parts shouldContainExactly listOf(
                    ReleaseScorePart("picture", "Picture quality", 10.0, 10, "1080p"),
                    ReleaseScorePart("language", "Language", 5.0, 5, "Original and English"),
                    ReleaseScorePart("group_before", "Same group as before", 5.0, 5, "FOX"),
                    ReleaseScorePart("codec", "Video codec", 0.0, 3, "H.264"),
                    ReleaseScorePart("speakers", "Speakers", 3.0, 3, "5.1"),
                    ReleaseScorePart("audio", "Audio format", 1.0, 1, "Small"),
                    ReleaseScorePart("extra_languages", "No extra languages", 1.0, 1, "Only my languages"),
                )
                rateEpisode("1080p.WEB-DL.FRENCH-OWL").toModel().parts shouldContain ReleaseScorePart("codec", "Video codec", 0.0, 3, null)
            }

            test("the labels") {
                fun labels(
                    name: String,
                    multi: Set<String> = emptySet(),
                ) = describe(subject("Winter.Bakery.S02E05.$name", "fra", multi))
                labels("1080p.WEB-DL.DUAL.DDP5.1.H.264-FOX") shouldBe listOf("1080p WEB", "French + English", "H.264", "5.1")
                labels("MULTi.1080p.WEB-DL.DDP5.1.Atmos.HEVC-LYNX", several) shouldBe
                    listOf("1080p WEB", "French + English + 2", "HEVC", "Atmos 5.1")
                labels("2160p.BluRay.Remux.DV.HDR10.DTS-HD.MA.7.1.HEVC-A") shouldBe
                    listOf("4K Blu-ray Remux", "French", "HEVC", "Dolby Vision", "DTS-HD MA 7.1")
            }
        }

        context("what was measured counts more than the name") {
            val policy = policyOf(
                item(PolicyType.PICTURE, "1080p", "720p"),
                item(PolicyType.LANGUAGE, "original+server", "original"),
                item(PolicyType.CODEC, "hevc", "h264"),
                item(PolicyType.SPEAKERS, "5.1", "stereo"),
                item(PolicyType.HDR, "dv", "hdr10", "none"),
                item(PolicyType.BIT_DEPTH, "10", "8"),
            )

            fun values(
                name: String,
                vararg streams: StreamEncoding,
            ) = policy.scoreOf(subject(name, "fra", streams = streams.toList())).parts.map { it.value }

            test("in everything that streams tell") {
                val name = "$FILM.WEB-DL.DUAL.DDP5.1.HDR10.x265-A"
                values(name) shouldBe listOf("1080p", "Original and English", "HEVC", "5.1", "HDR10", "10-bit")
                values(name, video(height = 720), sound("fre", channels = 2)) shouldBe
                    listOf("720p", "Original", "H.264", "Stereo", "No HDR", "8-bit")
            }

            test("Dolby Vision is only known from the name") {
                val hdr = video("hevc", pixFmt = "yuv420p10le", transfer = "smpte2084", colorSpace = "bt2020nc")
                values("$FILM.WEB-DL.DV.x265-A", hdr, sound("fre"))[4] shouldBe "Dolby Vision"
                values("$FILM.WEB-DL.DV.x265-A", hdr.copy(colorSpace = null), sound("fre"))[4] shouldBe "Only Dolby Vision"
                values("$FILM.WEB-DL.x265-A", hdr, sound("fre"))[4] shouldBe "HDR10"
            }

            test("tracks without a language say nothing") {
                values("$FILM.WEB-DL.DUAL.x265-A", video(), sound("und"))[1] shouldBe "Original and English"
                policy.scoreOf(subject("$FILM.WEB-DL.x265-A", "fra", streams = listOf(sound("fre"), sound(null)))).parts[1].run {
                    place to possiblePlace
                } shouldBe (1 to 0)
            }
        }

        test("an item that is off refuses nothing, whatever it did before") {
            val policy = policyOf(item(PolicyType.CODEC, "hevc", points = 0, missing = PolicyMissing.REFUSE))
            for (name in listOf("Winter.Bakery.S02E05.1080p.WEB-DL.x264-FOX", "Winter.Bakery.S02E05.1080p.WEB-DL-FOX")) {
                val score = policy.scoreOf(subject(name))
                score.refused.shouldBeNull()
                score.parts.none { it.isUnsure } shouldBe true
            }
        }
    })
