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
package anystream.presentation.server

import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.MetadataId
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionFile
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class FileAssignmentsTest :
    FunSpec({
        fun id(
            season: Int,
            number: Int,
        ) = MetadataId("s${season}e$number")

        val movie = MetadataId("movie")
        val episodes = listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 0 to 1).map { (season, number) ->
            AcquisitionEpisode(id(season, number), season, number, state = AcquisitionItemState.WANTED.takeIf { season == 1 })
        }

        fun file(
            index: Int,
            path: String,
            ids: List<MetadataId> = emptyList(),
            kind: AcquisitionFileKind = AcquisitionFileKind.VIDEO,
            problem: AcquisitionReason? = null,
            canAssign: Boolean = true,
        ) = AcquisitionFile(index, path, sizeBytes = 1, kind = kind, metadataIds = ids, problem = problem, canAssign = canAssign)

        fun show(vararg files: AcquisitionFile) = FileAssignments(files.toList(), episodes, MetadataId("show"))

        test("only videos that can still be changed are shown, numbers are sorted by their value") {
            show(
                file(0, "Part 10.mkv"),
                file(1, "Part 2.mkv"),
                file(2, "Part 2.srt", kind = AcquisitionFileKind.SUBTITLE),
                file(3, "Part 1.mkv", canAssign = false),
            ).files.map { it.index } shouldContainExactly listOf(1, 0)
        }

        test("filling goes on after the episode of the file before") {
            val filled = show(
                file(0, "a.mkv"),
                file(1, "b.mkv", ids = listOf(id(1, 2))),
                file(2, "c.mkv"),
            ).fill()
            (0..2).map { filled.idsOf(it).single() } shouldContainExactly listOf(id(1, 1), id(1, 2), id(1, 3))
            filled.canFill shouldBe false
        }

        test("filling stops at the end of the season and leaves out samples") {
            val filled = show(
                file(0, "a.mkv", ids = listOf(id(1, 3))),
                file(1, "b.mkv"),
                file(2, "c-sample.mkv", problem = AcquisitionReason.SAMPLE),
            ).fill()
            filled.idsOf(1).shouldBeEmpty()
            filled.idsOf(2).shouldBeEmpty()
        }

        test("a smaller copy and extras are left out, which doesn't keep anybody from saving") {
            val assignments = show(
                file(0, "a.mkv", ids = listOf(id(1, 1))),
                file(1, "b-small.mkv", ids = listOf(id(1, 1)), problem = AcquisitionReason.DUPLICATE),
                file(2, "trailer.mkv", problem = AcquisitionReason.EXTRA),
            )
            assignments.duplicates.shouldBeEmpty()
            assignments.canSave shouldBe true
            assignments.fill().toList().map { it.metadataIds.size } shouldContainExactly listOf(1, 0, 0)
        }

        test("an episode that is already used isn't given to another file") {
            val filled = show(file(0, "a.mkv"), file(1, "b.mkv", ids = listOf(id(1, 1)))).fill()
            filled.idsOf(0).shouldBeEmpty()
            filled.duplicates.shouldBeEmpty()
        }

        test("two files with the same episode can't be saved") {
            val assignments = show(file(0, "a.mkv"), file(1, "b.mkv"))
                .with(0, listOf(id(1, 1)))
                .with(1, listOf(id(1, 1), id(1, 2)))
            assignments.duplicates.map { it.metadataId } shouldContainExactly listOf(id(1, 1))
            assignments.canSave shouldBe false
            assignments.with(1, listOf(id(1, 2))).canSave shouldBe true
        }

        test("an episode that is imported already isn't free") {
            show(
                file(0, "a.mkv", ids = listOf(id(1, 1)), canAssign = false),
                file(1, "b.mkv", ids = listOf(id(1, 1))),
            ).canSave shouldBe false
        }

        test("a file with several episodes gets the next one of its season") {
            val assignments = show(file(0, "a.mkv", ids = listOf(id(1, 2))))
            assignments.nextEpisodeOf(0)?.metadataId shouldBe id(1, 3)
            assignments.with(0, listOf(id(1, 3))).nextEpisodeOf(0).shouldBeNull()
            assignments.with(0, emptyList()).nextEpisodeOf(0).shouldBeNull()
        }

        test("only one file is the movie, all others are left out") {
            val assignments = FileAssignments(
                files = listOf(file(0, "movie.mkv", ids = listOf(movie)), file(1, "bonus.mkv")),
                episodes = emptyList(),
                movieId = movie,
            )
            assignments.movieFile shouldBe 0
            val changed = assignments.withMovieFile(1)
            changed.movieFile shouldBe 1
            changed.toList().associate { it.index to it.metadataIds } shouldBe mapOf(1 to listOf(movie), 0 to emptyList())
        }

        test("what the server found out is sent as well, saving confirms it") {
            show(file(0, "a.mkv", ids = listOf(id(1, 1)))).toList().single().metadataIds shouldContainExactly listOf(id(1, 1))
        }

        test("nothing can be saved when all files are left out") {
            show(file(0, "a.mkv")).canSave shouldBe false
        }
    })
