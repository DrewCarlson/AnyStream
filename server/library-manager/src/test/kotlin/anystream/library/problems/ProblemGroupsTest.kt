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
package anystream.library.problems

import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.JOB
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.library.CommandCoordinator
import anystream.library.jobs.JobPayload
import anystream.library.jobs.OperationKind
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.Library
import anystream.models.LibraryTarget
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.models.UserId
import anystream.models.api.ProblemFileEpisode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.impl.DSL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant

private val CREATED_AT = Instant.parse("2024-01-01T00:00:00Z")
private const val MISSING = "S1E1 not present in wire:tv:7 metadata"

class ProblemGroupsTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val queryCount = AtomicInteger()
        val counted by bindForTest({
            val listener = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    queryCount.incrementAndGet()
                }
            }
            DSL.using(db.configuration().derive(listener))
        })
        val libraries by bindForTest({ LibraryDao(db) })
        val jobDao by bindForTest({ SqliteJobDao(db) })
        val queries by bindForTest({ ProblemGroupQueries(counted, LibraryDao(counted)) })
        val actions by bindForTest({ ProblemGroupActions(db, queries, jobDao) })

        suspend fun addRoot(kind: MediaKind): Pair<Library, Directory> {
            val library = libraries.insertLibrary(kind)
            return library to libraries.insertDirectory(null, library.id, "/${kind.name.lowercase()}")
        }

        suspend fun Directory.add(name: String): Directory = libraries.insertDirectory(id, libraryId, "$filePath/$name")

        suspend fun addTitle(
            id: String,
            remoteId: String,
            kind: MediaKind = MediaKind.TV,
        ) = MetadataDao(db).insertMetadata(
            Metadata(
                id = MetadataId(id),
                title = id,
                remoteId = remoteId,
                firstAvailableAt = CREATED_AT,
                createdAt = CREATED_AT,
                updatedAt = CREATED_AT,
                mediaKind = kind,
                mediaType = if (kind == MediaKind.TV) MediaType.TV_SHOW else MediaType.MOVIE,
            ),
        )

        fun addProblem(
            file: String,
            code: ProblemCode,
            message: String? = null,
            stage: Stage = Stage.IDENTIFY,
        ) = db.execute(
            "INSERT INTO media_link_problem (media_link_id, stage, target, code, message, first_at, last_at, cause) " +
                "VALUES (?, ?, ?, ?, ?, 1, 1, 'SYSTEM')",
            file,
            stage.name,
            code.name,
            code.name,
            message,
        )

        fun addFile(
            directory: Directory,
            name: String,
            problem: ProblemCode? = null,
            titleId: String? = null,
        ): MediaLinkId {
            val id = "${directory.id.value}-$name"
            db.execute(
                "INSERT INTO media_link (id, directory_id, root_metadata_id, created_at, updated_at, media_kind, type, file_path, " +
                    "descriptor) VALUES (?, ?, ?, ?, ?, 'TV', 'LOCAL', ?, ?)",
                id,
                directory.id.value,
                titleId,
                "$CREATED_AT",
                "$CREATED_AT",
                "${directory.filePath}/$name",
                Descriptor.VIDEO.ordinal,
            )
            if (problem != null) addProblem(id, problem, MISSING.takeIf { problem == ProblemCode.NEEDS_EPISODE })
            return MediaLinkId(id)
        }

        /** Shows with three seasons of 25 episodes each. */
        suspend fun addShows(
            root: Directory,
            count: Int,
        ) = repeat(count) { show ->
            val folder = root.add("Show $show")
            (1..3).forEach { season ->
                val seasonFolder = folder.add("Season $season")
                db.execute(
                    "WITH RECURSIVE n (i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 25) " +
                        "INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor) " +
                        "SELECT ? || '-' || i, ?, ?, ?, 'TV', 'LOCAL', ? || '/Episode ' || i || '.mkv', ? FROM n",
                    seasonFolder.id.value,
                    seasonFolder.id.value,
                    "$CREATED_AT",
                    "$CREATED_AT",
                    seasonFolder.filePath,
                    Descriptor.VIDEO.ordinal,
                )
            }
        }

        test("thousands of files are listed by show with a few queries") {
            val (library, root) = addRoot(MediaKind.TV)
            addShows(root, 40)
            db.execute(
                "INSERT INTO media_link_problem (media_link_id, stage, code, first_at, last_at, cause) " +
                    "SELECT id, 'IDENTIFY', 'NO_MATCH', 1, 1, 'SYSTEM' FROM media_link WHERE file_path NOT LIKE '/tv/Show 1/Season 3/%'",
            )
            queryCount.set(0)
            val first = queries.list(limit = 25)
            queryCount.get() shouldBeLessThan 8
            first.total shouldBe 40
            first.files shouldBe 2975
            first.nextOffset shouldBe 25
            first.groups.first().run {
                name shouldBe "Show 0"
                libraryId shouldBe library.id
                libraryName shouldBe library.name
                files shouldBe 75
                problems shouldBe mapOf(ProblemCode.NO_MATCH to 75)
                seasons shouldBe listOf(1, 2, 3)
                title.shouldBeNull()
                mediaLinkId.shouldBeNull()
            }
            val second = queries.list(limit = 25, offset = 25)
            second.nextOffset.shouldBeNull()
            second.groups.last().run {
                name shouldBe "Show 1"
                files shouldBe 50
                seasons shouldBe listOf(1, 2)
            }
            (first.groups + second.groups).map { it.directoryId }.distinct().size shouldBe 40
        }

        test("files next to the folders of a library are on their own, and lists can be limited") {
            val (tvLibrary, tv) = addRoot(MediaKind.TV)
            val (_, movies) = addRoot(MediaKind.MOVIE)
            val show = tv.add("Dark")
            addFile(show.add("Season 1"), "a.mkv", ProblemCode.NO_MATCH)
            addFile(show.add("Season 2"), "b.mkv", ProblemCode.UNCERTAIN_MATCH)
            val single = addFile(movies, "Alien.mkv", ProblemCode.NO_MATCH)
            val other = addFile(movies, "Heat.mkv", ProblemCode.PROBE_FAILED)
            addFile(movies, "Memento.mkv")
            val inFolder = addFile(movies.add("Arrival (2016)"), "Arrival.mkv", ProblemCode.NO_MATCH)
            db.execute("UPDATE media_link SET missing_since = 1 WHERE id = ?", other.value)

            val all = queries.list()
            all.groups.map { it.name } shouldContainExactly listOf("Dark", "Alien.mkv", "Arrival (2016)")
            all.groups[1].run {
                directoryId.shouldBeNull()
                mediaLinkId shouldBe single
            }
            all.groups[2].mediaLinkId shouldBe inFolder
            queries.list(libraryId = tvLibrary.id).groups.map { it.name } shouldBe listOf("Dark")
            queries.list(rootId = movies.id).total shouldBe 2
            queries
                .list(problem = ProblemCode.UNCERTAIN_MATCH)
                .groups
                .single()
                .problems shouldBe mapOf(ProblemCode.UNCERTAIN_MATCH to 1)
        }

        test("the show is the one of most files, or the one whose episodes are missing") {
            val (_, root) = addRoot(MediaKind.TV)
            addTitle("Justice League", "wire:tv:7")
            addTitle("Dark", "wire:tv:8")
            val missing = root.add("Justice League")
            addFile(missing.add("Season 3"), "a.mkv", ProblemCode.NEEDS_EPISODE)
            val matched = root.add("Dark").add("Season 1")
            addFile(matched, "b.mkv", ProblemCode.NEEDS_EPISODE)
            repeat(3) { addFile(matched, "$it.mkv", titleId = "Dark") }
            val mixed = root.add("Mixed")
            addFile(mixed.add("One"), "a.mkv", ProblemCode.UNCERTAIN_MATCH, "Dark")
            addFile(mixed.add("Two"), "a.mkv", ProblemCode.UNCERTAIN_MATCH, "Justice League")

            val titles = queries.list().groups.associate { it.name to it.title }
            titles["Justice League"].shouldNotBeNull().run {
                metadataId shouldBe MetadataId("Justice League")
                year shouldBe 2024
                remoteId shouldBe "wire:tv:7"
            }
            titles["Dark"]?.title shouldBe "Dark"
            titles["Mixed"].shouldBeNull()
            queries
                .detail(queries.findFolder(missing.id).shouldNotBeNull())
                .group.title
                ?.title shouldBe "Justice League"
        }

        test("the files of a show are listed by season") {
            val (_, root) = addRoot(MediaKind.TV)
            val show = root.add("Dark")
            addFile(show, "Dark S02E01.mkv", ProblemCode.NO_MATCH)
            addFile(show, "Trailer.mkv", ProblemCode.NO_MATCH)
            val season = show.add("Season 1")
            val uncertain = addFile(season, "a.mkv", ProblemCode.UNCERTAIN_MATCH)
            MetadataDao(db).insertMetadata(
                Metadata(
                    id = MetadataId("lies"),
                    title = "Lies",
                    parentIndex = 1,
                    index = 2,
                    createdAt = CREATED_AT,
                    updatedAt = CREATED_AT,
                    mediaKind = MediaKind.TV,
                    mediaType = MediaType.TV_EPISODE,
                ),
            )
            db.execute("UPDATE media_link SET metadata_id = 'lies' WHERE id = ?", uncertain.value)
            addFile(season, "b.mkv")
            addFile(show.add("Season 3"), "c.mkv")
            addFile(root.add("Dark Matter"), "Dark Matter S01E01.mkv", ProblemCode.NO_MATCH)

            val folder = queries.findFolder(show.id).shouldNotBeNull()
            val detail = queries.detail(folder)
            detail.group.files shouldBe 3
            detail.filesTotal shouldBe 5
            detail.path shouldBe "/tv/Dark"
            detail.sections.map { it.name } shouldBe listOf("Season 1", "Season 2", "Files")
            detail.sections.first().run {
                files shouldBe 1
                filesTotal shouldBe 2
                unfinished shouldBe 0
            }
            queries.files(folder, detail.sections.first().key).single().run {
                mediaLinkId shouldBe uncertain
                fileName shouldBe "a.mkv"
                problems shouldBe listOf(ProblemCode.UNCERTAIN_MATCH)
                episode shouldBe ProblemFileEpisode(1, 2, "Lies")
            }
            queries.files(folder, section = null).map { it.episode?.title } shouldBe listOf(null, "Lies", null)
            queries.findFolder(root.id).shouldBeNull()
            queries.findFolder(DirectoryId("gone")).shouldBeNull()
        }

        test("a folder only has its own files, also with the paths of Windows") {
            val library = libraries.insertLibrary(MediaKind.MOVIE)
            addTitle("Alien", "wire:movie:1", MediaKind.MOVIE)
            addTitle("Aliens", "wire:movie:2", MediaKind.MOVIE)
            listOf("/movies" to '/', "D:\\Movies" to '\\').forEach { (path, separator) ->
                val root = libraries.insertDirectory(null, library.id, path)
                val (folder, file) = listOf("Alien", "Aliens")
                    .map { name ->
                        val directory = libraries.insertDirectory(root.id, library.id, "$path$separator$name")
                        val id = addFile(directory, "$name.mkv", ProblemCode.NO_MATCH, name)
                        val filePath = "${directory.filePath}$separator$name.mkv"
                        db.execute("UPDATE media_link SET file_path = ? WHERE id = ?", filePath, id.value)
                        directory to id
                    }.first()
                jobDao.listItems(directoryId = folder.id).map { it.mediaLinkId } shouldBe listOf(file)
                jobDao.problemCounts(library.id, folder.id) shouldBe mapOf(ProblemCode.NO_MATCH to 1)
                queries
                    .detail(queries.findFolder(folder.id).shouldNotBeNull())
                    .group.title
                    ?.title shouldBe "Alien"
            }
        }

        test("the files of another library folder in a folder don't belong to it") {
            val (_, tv) = addRoot(MediaKind.TV)
            val show = tv.add("Show")
            val first = addFile(show.add("Movies 2"), "S01E01.mkv", ProblemCode.NO_MATCH)
            val second = addFile(show, "S01E02.mkv", ProblemCode.NO_MATCH)
            val movies = libraries.insertDirectory(null, libraries.insertLibrary(MediaKind.MOVIE).id, "/tv/Show/Movies")
            val movie = addFile(movies, "Alien.mkv", ProblemCode.NO_MATCH)
            val folder = queries.findFolder(show.id).shouldNotBeNull()

            suspend fun targets(root: Directory) =
                jobDao
                    .activeOperations()
                    .filter { it.directoryId == root.id }
                    .flatMap { jobDao.scanTasksPage(it.rootJobId, 10) }
                    .map { it.targetId }
                    .toSet()

            queries.detail(folder).run {
                group.files shouldBe 2
                filesTotal shouldBe 2
            }
            queries.files(folder, section = null).map { it.mediaLinkId } shouldBe listOf(first, second)
            actions.match(folder, section = null, RemoteId("wire:tv:7"), includesAllFiles = true, null)?.files shouldBe 2
            actions.retry(folder, section = null, userId = null).skipped shouldBe 2
            targets(tv) shouldBe setOf(first.value, second.value)
            targets(movies) shouldBe emptySet()

            actions.retryAll(ProblemCode.NO_MATCH, libraryId = null, rootId = null, userId = null).files shouldBe 1
            targets(tv) shouldBe setOf(first.value, second.value)
            targets(movies) shouldBe setOf(movie.value)
        }

        test("a title is chosen for thousands of files with one run, which is safe to repeat") {
            val (_, root) = addRoot(MediaKind.TV)
            addShows(root, 1)
            val show = libraries.fetchDirectoryByPath("/tv/Show 0").shouldNotBeNull()
            val extra = show.add("Season 4")
            db.execute(
                "WITH RECURSIVE n (i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1100) " +
                    "INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor) " +
                    "SELECT 'x' || i, ?, ?, ?, 'TV', 'LOCAL', '/tv/Show 0/Season 4/' || i || '.mkv', ? FROM n",
                extra.id.value,
                "$CREATED_AT",
                "$CREATED_AT",
                Descriptor.VIDEO.ordinal,
            )
            db.execute(
                "INSERT INTO media_link_problem (media_link_id, stage, code, first_at, last_at, cause) " +
                    "SELECT id, 'IDENTIFY', 'NO_MATCH', 1, 1, 'SYSTEM' FROM media_link WHERE directory_id = ?",
                extra.id.value,
            )
            val waiting = jobDao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "x1", "/x1", Long.MAX_VALUE / 2))
            val folder = queries.findFolder(show.id).shouldNotBeNull()
            val season = RemoteId("wire:tv:7-1")

            actions.match(folder, "Season 4/", season, includesAllFiles = false, UserId("user")).shouldNotBeNull().run {
                files shouldBe 1100
                skipped shouldBe 0
            }
            jobDao.operationSummary(waiting).shouldNotBeNull().run {
                pendingCount shouldBe 0
                cancelledCount shouldBe 1
            }
            val run = jobDao.activeOperations().single()
            run.kind shouldBe OperationKind.IDENTIFY
            run.targetPath shouldBe "/tv/Show 0"
            run.directoryId shouldBe root.id
            run.filesTotal shouldBe 1100
            run.pendingCount shouldBe 1100
            run.requestedBy shouldBe UserId("user")
            db.fetchCount(JOB, JOB.STATE.eq("PENDING"), JOB.NEXT_ATTEMPT_AT.gt(System.currentTimeMillis())) shouldBe 0
            jobDao.scanTasksPage(run.rootJobId, 1).single().run {
                payload.decodeJobPayload<JobPayload.ManualMatch>()?.remoteId shouldBe season
                targetPath.endsWith("/${show.id.value}/${extra.id.value}/$targetId") shouldBe true
            }

            actions.match(folder, "Season 4/", season, includesAllFiles = false, null)?.files shouldBe 1100
            jobDao
                .activeOperations()
                .single()
                .pendingCount shouldBe 1100

            // One of them is already being identified.
            jobDao.claim(Stage.IDENTIFY, "worker", System.currentTimeMillis()).shouldNotBeNull()
            actions.match(folder, null, RemoteId("wire:tv:8"), includesAllFiles = true, null).shouldNotBeNull().run {
                files shouldBe 1174
                skipped shouldBe 1
            }
        }

        test("a season is only chosen for files that belong to one") {
            val (_, root) = addRoot(MediaKind.TV)
            val show = root.add("Justice League")
            val series = show.add("Complete Series")
            (1..3).forEach { addFile(series.add("Season $it"), "Justice League S0${it}E05.mkv", ProblemCode.NEEDS_EPISODE) }
            addFile(show.add("Season 1-3"), "S01E01.mkv", ProblemCode.NEEDS_EPISODE)
            addFile(show.add("Season 4"), "05.mkv", ProblemCode.NEEDS_EPISODE)
            val unnumbered = show.add("Unlimited")
            repeat(2) { addFile(unnumbered, "0$it.mkv", ProblemCode.NEEDS_EPISODE) }
            addFile(show.add("Both"), "S01E02.mkv", ProblemCode.NEEDS_EPISODE)
            addFile(show.add("Both 2"), "S01E03.mkv", ProblemCode.NEEDS_EPISODE)
            val folder = queries.findFolder(show.id).shouldNotBeNull()

            queries.detail(folder).sections.associate { it.name to it.isOneSeason } shouldBe mapOf(
                "Complete Series" to false,
                "Season 1-3" to true,
                "Season 4" to true,
                "Unlimited" to true,
                "Both" to true,
                "Both 2" to true,
            )
            val season = RemoteId("wire:tv:7-1")
            actions.match(folder, "Complete Series/", season, includesAllFiles = false, null).shouldBeNull()
            actions.match(folder, section = null, season, includesAllFiles = false, null).shouldBeNull()
            db.fetchCount(JOB) shouldBe 0
            actions.match(folder, "Complete Series/", RemoteId("wire:tv:7"), includesAllFiles = false, null)?.files shouldBe 3
        }

        test("all files with a problem are tried again with a run for each library folder") {
            val (tvLibrary, tv) = addRoot(MediaKind.TV)
            val (_, movies) = addRoot(MediaKind.MOVIE)
            addTitle("Dark", "wire:tv:8")
            val season = tv.add("Dark").add("Season 1")
            val files = (1..250).map { addFile(season, "S01E$it.mkv", ProblemCode.PROBE_FAILED) }
            // Only its information is missing, the other problem stays.
            val complete = addFile(season, "S02E01.mkv", ProblemCode.PROBE_FAILED, "Dark")
            addProblem(complete.value, ProblemCode.PROVIDER_UNAVAILABLE, stage = Stage.REFRESH_METADATA)
            addFile(season, "S02E02.mkv", ProblemCode.NO_MATCH)
            val movie = addFile(movies, "Heat.mkv", ProblemCode.PROBE_FAILED)

            suspend fun targets() = jobDao.activeOperations().flatMap { jobDao.scanTasksPage(it.rootJobId, 500) }.map { it.targetId }

            queryCount.set(0)
            actions.retryAll(ProblemCode.PROVIDER_UNAVAILABLE, tvLibrary.id, rootId = null, userId = null).files shouldBe 1
            queryCount.get() shouldBeLessThan 5
            targets() shouldBe listOf("Dark")
            actions.retryAll(ProblemCode.PROBE_FAILED, libraryId = null, tv.id, UserId("user")).files shouldBe 251
            jobDao.activeOperations().size shouldBe 2
            actions.retryAll(ProblemCode.PROBE_FAILED, libraryId = null, rootId = null, userId = null).run {
                this.files shouldBe 1
                skipped shouldBe 251
            }
            targets().sorted() shouldBe (files.map { it.value } + complete.value + movie.value + "Dark").sorted()
            actions.retryAll(ProblemCode.UNCERTAIN_MATCH, libraryId = null, rootId = null, userId = null).files shouldBe 0
        }

        test("trying again leaves uncertain matches alone, and starts what waits for its next attempt") {
            val (_, root) = addRoot(MediaKind.TV)
            addTitle("Dark", "wire:tv:8")
            val show = root.add("Dark")
            val unmatched = addFile(show, "Dark S01E01.mkv", ProblemCode.NO_MATCH)
            val waiting = addFile(show, "Dark S01E02.mkv", ProblemCode.PROVIDER_UNAVAILABLE)
            addFile(show, "Dark S01E03.mkv", ProblemCode.UNCERTAIN_MATCH, "Dark")
            repeat(2) {
                val file = addFile(show, "Dark S01E1$it.mkv", titleId = "Dark")
                addProblem(file.value, ProblemCode.PROVIDER_UNAVAILABLE, stage = Stage.REFRESH_METADATA)
            }
            val later = System.currentTimeMillis() + 3_600_000
            val waitingJob = jobDao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, waiting.value, "/x", later))
            val folder = queries.findFolder(show.id).shouldNotBeNull()

            actions.retry(folder, section = null, userId = null).run {
                files shouldBe 4
                skipped shouldBe 0
            }
            (jobDao.get(waitingJob).shouldNotBeNull().nextAttemptAt < later) shouldBe true
            val tasks = jobDao.activeOperations().filter { it.rootJobId != waitingJob }.flatMap { jobDao.scanTasksPage(it.rootJobId, 10) }
            tasks.map { it.stage to it.targetId }.sortedBy { it.first } shouldBe
                listOf(Stage.IDENTIFY to unmatched.value, Stage.REFRESH_METADATA to "Dark")
            tasks.map { it.rootJobId }.distinct().size shouldBe 1

            queries
                .list()
                .groups
                .single()
                .processing shouldBe 4
            actions.retry(folder, section = null, userId = null).run {
                files shouldBe 0
                skipped shouldBe 4
            }
            jobDao.activeOperations().size shouldBe 2
        }

        test("trying a file again keeps what a user chose while the provider can't be reached") {
            val (_, root) = addRoot(MediaKind.MOVIE)
            val folder = root.add("Alien")
            val file = addFile(folder, "Alien.mkv", ProblemCode.PROVIDER_UNAVAILABLE)
            val choice = JobPayload.ManualMatch(RemoteId.parseOrThrow("wire:movie:1")).encode()
            db.execute("UPDATE media_link_problem SET payload = ?", choice)

            suspend fun claimPayload(): String? {
                val job = jobDao.claim(Stage.IDENTIFY, "test", System.currentTimeMillis()).shouldNotBeNull().row
                jobDao.cancel(job.id, 1)
                return job.payload
            }
            actions.retry(queries.findFolder(folder.id).shouldNotBeNull(), section = null, userId = null).files shouldBe 1
            claimPayload() shouldBe choice

            val policies = PolicyResolver(jobDao, SqliteCommandPolicyDao(db))
            val coordinator = CommandCoordinator(jobDao, policies, stubJobScopeResolver())
            coordinator.submit(LibraryCommand.IdentifyTarget(LibraryTarget.MediaLink(file)))
            claimPayload() shouldBe choice
        }

        test("uncertain matches are kept together") {
            val (_, root) = addRoot(MediaKind.MOVIE)
            val folder = root.add("A")
            val files = (1..3).map { addFile(folder, "$it.mkv", ProblemCode.UNCERTAIN_MATCH) }
            addFile(folder, "4.mkv", ProblemCode.NO_MATCH)

            actions.keepMatches(queries.findFolder(folder.id).shouldNotBeNull(), null, UserId("user")).files shouldBe 3
            db.fetchCount(MEDIA_LINK_PROBLEM) shouldBe 1
            jobDao.itemDetail(files.first())?.lastChange.shouldNotBeNull().run {
                kind shouldBe ItemChangeKind.RESOLVED
                userId shouldBe UserId("user")
            }
            actions.keepMatches(queries.findFolder(folder.id).shouldNotBeNull(), null, UserId("user")).files shouldBe 0
        }

        test("accepted matches count as chosen by the user") {
            val (_, root) = addRoot(MediaKind.MOVIE)
            addTitle("Alien", "wire:movie:1", MediaKind.MOVIE)
            val folder = root.add("Alien")
            val kept = addFile(folder, "1.mkv", ProblemCode.UNCERTAIN_MATCH, "Alien")
            val single = addFile(root, "2.mkv", ProblemCode.UNCERTAIN_MATCH, "Alien")
            val other = addFile(folder, "3.mkv", titleId = "Alien")
            val withoutArtwork = addFile(folder, "4.mkv", ProblemCode.IMAGE_FAILED, "Alien")
            db.execute("UPDATE media_link SET metadata_id = root_metadata_id")

            suspend fun dismiss(file: MediaLinkId) =
                jobDao.dismissProblem(
                    jobDao
                        .findItemSummary(file)
                        .shouldNotBeNull()
                        .problems
                        .single()
                        .id,
                    UserId("user"),
                    1,
                )

            actions.keepMatches(queries.findFolder(folder.id).shouldNotBeNull(), null, UserId("user")).files shouldBe 1
            dismiss(single) shouldBe true
            dismiss(withoutArtwork) shouldBe true
            val links = MediaLinkDao(db)
            listOf(kept, single, other, withoutArtwork).map { links.findById(it)?.chosenAt != null } shouldBe
                listOf(true, true, false, false)
        }
    })
