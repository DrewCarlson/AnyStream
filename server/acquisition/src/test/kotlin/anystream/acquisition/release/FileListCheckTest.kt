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
package anystream.acquisition.release

import anystream.acquisition.download.ClientFile
import anystream.models.AcquisitionReason
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private const val MB = 1_000_000L

class FileListCheckTest :
    FunSpec({
        fun files(vararg files: Pair<String, Long>): List<ClientFile> =
            files.mapIndexed { index, (path, megabytes) -> ClientFile(index, path, megabytes * MB) }

        fun check(
            files: List<ClientFile>,
            expected: ExpectedContent,
        ): FileListResult = FileListCheck(TEST_PARSER).check(files, expected)

        fun checkMovie(
            vararg files: Pair<String, Long>,
            protocol: DownloadProtocol = DownloadProtocol.TORRENT,
            isFinished: Boolean = false,
        ): FileListResult = check(files(*files), ExpectedContent(protocol, runtimeMinutes = 100, isFinished = isFinished))

        /** A show with two seasons of 12 episodes, called e1 to e24. */
        val numbers = EpisodeNumbers(
            listOf(
                NumberedOrder("default", (1..24).map { NumberedEpisode(MetadataId("e$it"), (it - 1) / 12 + 1, (it - 1) % 12 + 1) }),
            ),
        )

        fun ids(vararg numbers: Int): List<MetadataId> = numbers.map { MetadataId("e$it") }

        fun checkEpisodes(
            release: String,
            expected: List<MetadataId>,
            vararg files: Pair<String, Long>,
        ): FileListResult {
            val episodes = ExpectedEpisodes(expected.toSet(), numbers, TEST_PARSER.parse(release).shouldNotBeNull())
            return check(files(*files), ExpectedContent(DownloadProtocol.TORRENT, episodes, runtimeMinutes = 45))
        }

        fun FileListResult.kinds(): List<FileKind> = files.map { it.kind }

        fun FileListResult.usable(): List<String> = files.filter { it.isUsable }.map { it.file.path }

        test("accepts a movie and tells what the other files are") {
            val result = checkMovie(
                "Quiet.River.2020/quiet.river.2020.1080p.mkv" to 8000,
                "Quiet.River.2020/Sample/quiet.river.sample.mkv" to 60,
                "Quiet.River.2020/Subs/English.srt" to 0,
                "Quiet.River.2020/Featurettes/Making the River.mkv" to 900,
                "Quiet.River.2020/quiet.river.2020.nfo" to 0,
                "Quiet.River.2020/poster.jpg" to 1,
            )
            result.problem.shouldBeNull()
            result.kinds() shouldContainExactly
                listOf(FileKind.VIDEO, FileKind.SAMPLE, FileKind.SUBTITLE, FileKind.EXTRA, FileKind.TEXT, FileKind.IMAGE)
            result.usable() shouldContainExactly listOf("Quiet.River.2020/quiet.river.2020.1080p.mkv")
        }

        test("a file that SABnzbd started again after it was killed isn't a second movie") {
            val files = files("river.mkv" to 8000, "river.1.mkv" to 8000, "river.2.mkv" to 8000, "river.nfo" to 0)
            val usenet = check(files, ExpectedContent(DownloadProtocol.USENET, isFinished = true))
            usenet.problem.shouldBeNull()
            usenet.usable() shouldContainExactly listOf("river.2.mkv")
            // Then both are something else.
            check(files, ExpectedContent(DownloadProtocol.TORRENT, isFinished = true)).problem.shouldNotBeNull()
            val different = files("river.mkv" to 8000, "river.1.mkv" to 7000)
            check(different, ExpectedContent(DownloadProtocol.USENET, isFinished = true)).problem.shouldNotBeNull()
        }

        test("refuses programs and scripts, also next to a real video") {
            for (name in listOf("setup.exe", "play.bat", "codec.msi", "Quiet River.lnk", "run.PS1", "open.scr", "install.sh", "a.js")) {
                val result = checkMovie("quiet.river.2020.mkv" to 8000, name to 1)
                result.problem shouldBe FileProblem.PROGRAM
                result.problem?.reason shouldBe AcquisitionReason.DANGEROUS_FILE
                result.causes.map { it.file.path } shouldContainExactly listOf(name)
            }
        }

        test("finds programs that pretend to be videos") {
            val names = listOf(
                "quiet.river.2020.mkv.exe",
                "quiet.river.2020.mp4 .scr",
                "river.srt.vbs",
                "quiet.river.mkv.exe ",
                "river\u202Evkm.exe",
            )
            for (name in names) {
                val result = checkMovie(name to 1500)
                result.problem shouldBe FileProblem.HIDDEN_PROGRAM
                result.files.single().kind shouldBe FileKind.DANGEROUS
            }
        }

        test("refuses paths that lead out of the folder") {
            for (path in listOf("../quiet.river.mkv", "/etc/quiet.river.mkv", "river/..\\..\\quiet.river.mkv", "C:\\quiet.river.mkv")) {
                checkMovie(path to 8000).problem shouldBe FileProblem.UNSAFE_PATH
            }
        }

        test("a file with the address of a site isn't a program") {
            val files = listOf(ClientFile(0, "quiet.river.2020.mkv", 8000 * MB), ClientFile(1, "www.example.com", 0))
            check(files, ExpectedContent(DownloadProtocol.TORRENT)).problem.shouldBeNull()
        }

        test("archives are only normal on Usenet, until the client is done") {
            val archives = arrayOf("river.part01.rar" to 500L, "river.part02.rar" to 500L, "river.vol00+01.par2" to 50L)
            checkMovie(*archives).problem shouldBe FileProblem.ARCHIVE_IN_TORRENT
            val packed = checkMovie(*archives, protocol = DownloadProtocol.USENET)
            packed.problem.shouldBeNull()
            packed.isPacked shouldBe true
            packed.kinds().last() shouldBe FileKind.REPAIR
            val nested = checkMovie("river.rar" to 1000, protocol = DownloadProtocol.USENET, isFinished = true)
            nested.problem shouldBe FileProblem.NESTED_ARCHIVE
            nested.problem?.reason shouldBe AcquisitionReason.ARCHIVE
            checkMovie("river.r00" to 500, "river.r01" to 500).problem shouldBe FileProblem.ARCHIVE_IN_TORRENT
            checkMovie("river.ace" to 1000, protocol = DownloadProtocol.USENET).problem shouldBe FileProblem.UNUSUAL_ARCHIVE
        }

        test("a small archive next to the video doesn't matter") {
            val result = checkMovie("quiet.river.2020.mkv" to 8000, "Subs/river.subs.rar" to 5)
            result.problem.shouldBeNull()
            result.kinds() shouldContainExactly listOf(FileKind.VIDEO, FileKind.ARCHIVE)
        }

        test("a note about a password means that nobody can open it") {
            val files = arrayOf("river.rar" to 1000L, "PASSWORD - read me.txt" to 0L)
            checkMovie(*files).problem shouldBe FileProblem.PASSWORD
            checkMovie(*files, protocol = DownloadProtocol.USENET).problem?.reason shouldBe AcquisitionReason.NEEDS_PASSWORD
        }

        test("refuses discs") {
            checkMovie("River/BDMV/STREAM/00001.m2ts" to 30_000, "River/BDMV/index.bdmv" to 0).problem shouldBe FileProblem.DISC
            checkMovie("River/VIDEO_TS/VTS_01_1.VOB" to 1000).problem shouldBe FileProblem.DISC
            checkMovie("River.iso" to 30_000).problem shouldBe FileProblem.DISC
            // Nobody can accept it like another quality.
            FileProblem.DISC.reason shouldBe AcquisitionReason.DISC_IMAGE
        }

        test("refuses a movie in several files") {
            checkMovie("river.cd1.avi" to 700, "river.cd2.avi" to 700).problem shouldBe FileProblem.MOVIE_IN_PARTS
            checkMovie("river-a.avi" to 700, "river-b.avi" to 700).problem shouldBe FileProblem.MOVIE_IN_PARTS
            checkMovie("River Part 1.mkv" to 4000, "River Part 2.mkv" to 4100).problem shouldBe FileProblem.MOVIE_IN_PARTS
        }

        test("a person has to choose between several movies") {
            val result = checkMovie("Quiet.River.2020.mkv" to 8000, "Harbor.Lights.2019.mkv" to 7000)
            result.problem shouldBe FileProblem.SEVERAL_MOVIES
            result.problem?.reason shouldBe AcquisitionReason.FILES_UNCLEAR
        }

        test("a smaller video that could be another movie isn't bonus material") {
            val result = checkMovie(
                "Quiet.River.2020.mkv" to 10_000,
                "Harbor.Lights.2019.mkv" to 3_900,
                "site.mp4" to 20,
                "Dune.2021.Making.Of.1080p.mkv" to 900,
            )
            result.problem.shouldBeNull()
            result.usable() shouldContainExactly listOf("Quiet.River.2020.mkv")
            result.kinds() shouldContainExactly listOf(FileKind.VIDEO, FileKind.VIDEO, FileKind.EXTRA, FileKind.EXTRA)
            result.files.map { it.problem } shouldContainExactly listOf(null, FileProblem.SEVERAL_MOVIES, null, null)
        }

        test("refuses videos that are too small, and samples without a movie") {
            checkMovie("quiet.river.2020.1080p.mkv" to 40).problem shouldBe FileProblem.TOO_SMALL
            checkMovie("quiet.river.2020.sample.mkv" to 40).problem shouldBe FileProblem.SAMPLE
            checkMovie("quiet.river.2020.nfo" to 0).problem shouldBe FileProblem.NO_VIDEO
            checkMovie("Sample.2020.1080p.mkv" to 8000).problem.shouldBeNull()
        }

        test("an episode isn't a movie") {
            checkMovie("quiet.river.s01e02.mkv" to 800).problem shouldBe FileProblem.OTHER_CONTENT
        }

        test("bonus material isn't a movie, whatever its size") {
            listOf("Dune-trailer.mkv", "Trailer.mkv", "Dune.2021.Making.Of.1080p.mkv").forEach { name ->
                checkMovie(name to 8000).problem shouldBe FileProblem.OTHER_CONTENT
            }
            checkMovie("Trailer.Park.2006.1080p.mkv" to 8000).problem.shouldBeNull()
        }

        test("knows the programs of all systems") {
            listOf("msc", "docm", "xll", "desktop", "appref-ms", "settingcontent-ms", "vhdx", "scpt").forEach { extension ->
                checkMovie("quiet.river.2020.mkv" to 8000, "open-me.$extension" to 0).problem shouldBe FileProblem.PROGRAM
                checkMovie("quiet.river.2020.mkv.$extension" to 8000).problem shouldBe FileProblem.HIDDEN_PROGRAM
            }
        }

        test("a file with several episodes has all of them, or stays unclear") {
            val release = "Silver.Coast.S02.1080p.WEB.H264-FOX"
            val result = checkEpisodes(
                release,
                ids(*(13..24).toList().toIntArray()),
                "Silver Coast S02E01+02.mkv" to 1800,
                "Silver Coast S02E03+07.mkv" to 1700,
            )
            result.files.map { it.episodes } shouldContainExactly listOf(ids(13, 14), emptyList())
            result.files.last().problem shouldBe FileProblem.UNCLEAR_EPISODE
        }

        test("finds the episodes of a season") {
            val result = checkEpisodes(
                "Silver.Coast.S02.1080p.WEB.H264-FOX",
                ids(*(13..24).toList().toIntArray()),
                "Silver.Coast.S02E01.mkv" to 900,
                "Silver.Coast.S02E02E03.mkv" to 1800,
                "Silver.Coast.S01E04.mkv" to 900,
                "Extras/Gag Reel.mkv" to 100,
            )
            result.problem.shouldBeNull()
            result.files.map { it.episodes } shouldContainExactly listOf(ids(13), ids(14, 15), emptyList(), emptyList())
            result.files[2].problem shouldBe FileProblem.OTHER_CONTENT
            result.files[3].kind shouldBe FileKind.EXTRA
            result.missingEpisodes shouldBe ids(*(16..24).toList().toIntArray()).toSet()
        }

        test("takes the season from the folder or the release") {
            val fromRelease = checkEpisodes(
                "Silver.Coast.S02.1080p.WEB.H264-FOX",
                ids(13, 14),
                "Silver Coast/01 - Ashes.mkv" to 900,
                "Silver Coast/02 - No Signal.mkv" to 900,
            )
            fromRelease.files.map { it.episodes } shouldContainExactly listOf(ids(13), ids(14))
            val fromFolder = checkEpisodes(
                "Silver.Coast.S01-S02.1080p.WEB.H264-FOX",
                ids(*(1..24).toList().toIntArray()),
                "Season 1/01.mkv" to 900,
                "Season 2/01.mkv" to 900,
                "Season 2/14.mkv" to 900,
            )
            fromFolder.files.map { it.episodes } shouldContainExactly listOf(ids(1), ids(13), ids(14))
        }

        test("refuses a release with another episode than it says") {
            val result = checkEpisodes("Silver.Coast.S01E05.1080p.WEB.H264-FOX", ids(5), "Silver.Coast.S01E06.1080p.mkv" to 900)
            result.problem shouldBe FileProblem.OTHER_CONTENT
            result.problem?.reason shouldBe AcquisitionReason.WRONG_CONTENT
            result.usable().shouldBeEmpty()
        }

        test("a single file without a number is what the release says") {
            val result = checkEpisodes("Silver.Coast.S01E05.1080p.WEB.H264-FOX", ids(5), "a8f3b2c1d4e5f607.mkv" to 900)
            result.problem.shouldBeNull()
            result.files.single().episodes shouldBe ids(5)
            val season = checkEpisodes(
                "Silver.Coast.S01.1080p.WEB.H264-FOX",
                ids(*(1..12).toList().toIntArray()),
                "Silver.Coast.S01.1080p.mkv" to 9000,
            )
            season.problem shouldBe FileProblem.UNCLEAR_EPISODE
        }

        test("only takes the largest file of an episode") {
            val result = checkEpisodes(
                "Silver.Coast.S01E05.1080p.WEB.H264-FOX",
                ids(5),
                "Silver.Coast.S01E05.720p.mkv" to 500,
                "Silver.Coast.S01E05.1080p.mkv" to 900,
            )
            result.problem.shouldBeNull()
            result.files.map { it.problem } shouldContainExactly listOf(FileProblem.DUPLICATE, null)
        }

        test("reads the files of anime by their absolute number") {
            val result = checkEpisodes(
                "[Foxes] Silver Coast - 13-14 [1080p]",
                ids(13, 14),
                "[Foxes] Silver Coast - 13 [1080p].mkv" to 900,
                "[Foxes] Silver Coast - 14v2 [1080p].mkv" to 900,
                "[Foxes] Silver Coast - NCOP 1 [1080p].mkv" to 80,
            )
            result.problem.shouldBeNull()
            result.files.map { it.episodes } shouldContainExactly listOf(ids(13), ids(14), emptyList())
            result.kinds().last() shouldBe FileKind.EXTRA
        }

        test("names of releases that are programs") {
            val programs = listOf("Quiet.River.2024.1080p.mkv.exe", "Quiet.River.2024.avi.scr ", "Quiet.River.2024.mp4.com")
            programs.filterNot(::isNameOfProgram) shouldBe emptyList()
            val releases = listOf("Quiet.River.2024.1080p.WEB-DL.x264-GROUP", "Quiet.River.2024.SCR", "Quiet.River.2024.x264-site.com")
            releases.filter(::isNameOfProgram) shouldBe emptyList()
        }
    })
