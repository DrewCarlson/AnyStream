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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createAcquisitionFile
import anystream.library.CommandCoordinator
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobProblem
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.resolveScope
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataEditor
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.ImportStep
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.ReleaseOrigin
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.models.api.MediaField
import anystream.models.api.MediaScanResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import kotlinx.coroutines.delay
import java.nio.file.attribute.FileTime
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

/** Only finds what a test expects, and nothing at all while it can't be reached. */
private class RenameProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.MOVIE, MediaKind.TV)
    val matches = mutableMapOf<String, ProviderMatch>()
    val searches = mutableListOf<String?>()
    var isReachable = true

    /** Runs once while something is searched. */
    var duringSearch: (suspend () -> Unit)? = null

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        searches.add(query.text)
        val match = matches[query.text]
        duringSearch?.also { duringSearch = null }?.invoke()
        return if (isReachable) WorkerOutcome.Success(listOfNotNull(match)) else WorkerOutcome.Failure.ProviderFailure("wire")
    }

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Failure.ProviderFailure("wire")

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()
}

/** Renames files and folders, and processes them like a scan of the library. */
class RenamedFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val wantedTitleDao by bindForTest({ WantedTitleDao(db) })
        val statesDao by bindForTest({ PlaybackStatesDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val fs by bindFileSystem()
        val provider by bindForTest({ RenameProvider() })
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()) })
        val jobDao by bindForTest({ SqliteJobDao(db) })
        val queue by bindForTest({ SqliteJobQueue(jobDao) })
        val identifier by bindForTest({
            Identifier(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                showOrderDao = ShowOrderDao(db),
                queue = queue,
                coordinator = CommandCoordinator(jobDao, PolicyResolver(jobDao, SqliteCommandPolicyDao(db)), stubJobScopeResolver()),
                core = CoreMetadataService(
                    ProviderChain(setOf(provider)),
                    MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))),
                ),
                fs = fs,
                lifecycle = LifecyclePublisher(),
                scanner = scanner,
                music = mockk(),
                audiobooks = mockk(),
                books = mockk(),
            )
        })

        val discoverer by bindForTest({
            Discoverer(
                scanner,
                libraryDao,
                mediaLinkDao,
                queue,
                LifecyclePublisher(),
                fs,
                mockk(relaxed = true),
                testLocalArtwork(db, fs),
                mockk(),
                testNfoFiles(db, fs),
                mockk(),
            )
        })

        beforeTest { libraryDao.insertDefaultLibraries() }

        suspend fun addRoot(kind: MediaKind): Directory {
            val path = if (kind == MediaKind.MOVIE) "/movies" else "/tv"
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        fun write(path: String) {
            val file = fs.getPath(path)
            file.parent.createDirectories()
            file.writeText(path)
            file.setLastModifiedTime(FileTime.fromMillis(path.hashCode().toLong()))
        }

        fun rename(
            path: String,
            newPath: String,
        ) {
            fs.getPath(path).moveTo(fs.getPath(newPath))
        }

        suspend fun setYear(
            id: MetadataId,
            year: Int,
        ) {
            db.execute("UPDATE metadata SET first_available_at = '$year-06-01T00:00:00Z' WHERE id = ?", id.value)
        }

        /** Adds a title, which is found by a search for its name. */
        suspend fun addTitle(
            kind: MediaKind,
            title: String,
            year: Int,
            id: String = title,
        ): MetadataId {
            val metadataId = if (kind == MediaKind.MOVIE) {
                titles.addMovie(id, hasFile = false)
            } else {
                titles.addShow(id, mapOf(1 to 3), hasFile = { _, _ -> false })
            }
            setYear(metadataId, year)
            val remoteId = RemoteId.parseOrThrow(
                "wire:${if (kind == MediaKind.MOVIE) "movie" else "tv"}:${id.hashCode() and Int.MAX_VALUE}",
            )
            db.execute("UPDATE metadata SET title = ?, remote_id = ? WHERE id = ?", title, remoteId.canonical, id)
            provider.matches[title] = ProviderMatch(provider.id, remoteId, kind, title, year)
            return metadataId
        }

        suspend fun find(path: String): MediaLink = mediaLinkDao.findByFilePath(path).shouldNotBeNull()

        suspend fun scan(root: Directory) {
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
        }

        /** Runs a claimed job and stores its result, like a worker that doesn't try again. */
        suspend fun run(
            worker: Worker,
            job: ClaimedJob,
        ): WorkerOutcome<*> =
            worker.run(job).also { outcome ->
                when (outcome) {
                    is WorkerOutcome.Success -> {
                        jobDao.complete(job.row.id, 1, outcome.value)
                    }

                    is WorkerOutcome.Failure -> {
                        jobDao.fail(job.row.id, outcome.describe(), 1, terminal = true, problem = outcome.toProblem(job.row.stage))
                    }
                }
            }

        suspend fun claimAll(stage: Stage): List<ClaimedJob> =
            buildList {
                while (true) add(queue.claimNext(stage, "test") ?: break)
            }

        suspend fun identify(
            id: MediaLinkId,
            payload: JobPayload? = null,
        ): WorkerOutcome<*> {
            queue.submit(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = id.value,
                    targetPath = "/x/${id.value}",
                    payload = payload?.encode(),
                    nextAttemptAt = 0,
                ),
            )
            return run(identifier, queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull())
        }

        /** Scans the library and returns the files that have to be identified. */
        suspend fun discover(root: Directory): List<ClaimedJob> {
            queue.submit(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, root.id.value, "/x/${root.id.value}", nextAttemptAt = 0))
            run(discoverer, claimAll(Stage.DISCOVER).single()).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            return claimAll(Stage.IDENTIFY)
                .map { job ->
                    job to mediaLinkDao.findById(MediaLinkId(job.row.targetId))?.filePath
                }.sortedBy { it.second }
                .map { it.first }
        }

        /** Reads the files that were identified, which makes them playable. */
        suspend fun analyze() {
            (claimAll(Stage.ANALYZE) + claimAll(Stage.ENRICH)).forEach { job ->
                mediaLinkDao.setLifecycleState(MediaLinkId(job.row.targetId), LifecycleState.READY)
                jobDao.complete(job.row.id, 1)
            }
        }

        /** Scans and processes everything that wasn't processed yet, in the given order. */
        suspend fun process(
            root: Directory,
            isReversed: Boolean = false,
        ) {
            val wasReady = mediaLinkDao.all().filter { it.lifecycleState == LifecycleState.READY.name }.map { it.id }

            // The web client only plays files in this state.
            suspend fun checkPlayable() =
                mediaLinkDao
                    .findByIds(wasReady)
                    .filter { it.metadataId != null && it.lifecycleState != LifecycleState.READY.name }
                    .shouldBeEmpty()
            val jobs = discover(root)
            checkPlayable()
            (if (isReversed) jobs.reversed() else jobs).forEach { run(identifier, it) }
            checkPlayable()
            analyze()
        }

        /** Finishes the refreshes of shows without any news, and identifies the files that waited for them. */
        suspend fun finishRefreshes() {
            claimAll(Stage.REFRESH_METADATA).forEach { job ->
                db.execute("UPDATE metadata SET metadata_revision = metadata_revision + 1 WHERE id = ?", job.row.targetId)
                jobDao.complete(job.row.id, 1)
            }
            claimAll(Stage.IDENTIFY).forEach { run(identifier, it) }
        }

        suspend fun problemsOf(path: String): List<ProblemCode> =
            jobDao
                .itemDetail(find(path).id)
                .shouldNotBeNull()
                .summary.problems
                .map { it.code }

        suspend fun isUncertain(path: String) = mediaLinkDao.hasProblem(find(path).id, ProblemCode.UNCERTAIN_MATCH)

        suspend fun choose(
            path: String,
            id: MetadataId,
        ) = mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find(path).id, id, id))

        val renamedMovies = listOf(
            Triple("Dune", 2021, "Dune {tmdb-438631}"),
            Triple("Dune", 2021, "Dune [tmdbid-438631]"),
            Triple("Dune", 2021, "Dune {imdb-tt1160419} 1080p"),
            Triple("Blade Runner", 1982, "Blade Runner {edition-Final Cut}"),
            Triple("Blade Runner", 1982, "Blade Runner Final Cut"),
            Triple("Blade Runner", 1982, "Blade Runner 1982"),
        )

        renamedMovies.forEach { (title, year, newName) ->
            listOf("finds nothing", "fails", "finds something else").forEach { search ->
                test("$title.mkv keeps its title and position as $newName.mkv when the search $search") {
                    val root = addRoot(MediaKind.MOVIE)
                    write("/movies/$title.mkv")
                    write("/movies/Other.mkv")
                    val movie = addTitle(MediaKind.MOVIE, title, year)
                    process(root)
                    val link = find("/movies/$title.mkv")
                    link.metadataId shouldBe movie
                    val user = titles.addUser("user")
                    titles.addPosition(user, movie)
                    provider.matches.clear()
                    when (search) {
                        "fails" -> provider.isReachable = false

                        "finds something else" -> provider.matches[newName] = ProviderMatch(
                            provider.id,
                            RemoteId.parseOrThrow("wire:movie:1"),
                            MediaKind.MOVIE,
                            "Making of the Movie",
                            2000,
                        )
                    }

                    rename("/movies/$title.mkv", "/movies/$newName.mkv")
                    scan(root)
                    find("/movies/$newName.mkv").metadataId shouldBe movie
                    process(root)

                    find("/movies/$newName.mkv").run {
                        id shouldBe link.id
                        metadataId shouldBe movie
                        rootMetadataId shouldBe movie
                    }
                    // Another title was found, and the kept one only fits partly.
                    val isListed = newName == "Blade Runner Final Cut" && search == "finds something else"
                    isUncertain("/movies/$newName.mkv") shouldBe isListed
                    statesDao.findByUserIdAndMetadataId(user, movie, ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe link.id
                }
            }
        }

        listOf("Dark {tvdb-334824}", "Dark [tvdbid-334824]", "Dark - Complete").forEach { newFolder ->
            listOf(true, false).forEach { isReachable ->
                listOf(true, false).forEach { isReversed ->
                    test("the files of Dark keep everything as $newFolder, reachable: $isReachable, last file first: $isReversed") {
                        val root = addRoot(MediaKind.TV)
                        val show = addTitle(MediaKind.TV, "Dark", 2017)
                        write("/tv/Dark/Season 1/S01E01-E02.mkv")
                        write("/tv/Dark/Season 1/S01E03.mkv")
                        process(root)
                        val before = mediaLinkDao.all().associate { it.id to it.metadataId }
                        before.values.toSet() shouldBe setOf(MetadataId("Dark-s1e1"), MetadataId("Dark-s1e3"))
                        val double = find("/tv/Dark/Season 1/S01E01-E02.mkv").id
                        val user = titles.addUser("user")
                        titles.addPosition(user, MetadataId("Dark-s1e1"))
                        if (newFolder == "Dark - Complete") provider.matches.clear()
                        provider.isReachable = isReachable

                        rename("/tv/Dark", "/tv/$newFolder")
                        process(root, isReversed)

                        mediaLinkDao.findByBasePath("/tv/$newFolder").associate { it.id to it.metadataId } shouldBe before
                        mediaLinkDao.all().map { it.rootMetadataId }.toSet() shouldBe setOf(show)
                        mediaLinkDao.findAdditionalEpisodeIds(double) shouldBe listOf(MetadataId("Dark-s1e2"))
                        statesDao.all().single().mediaLinkId shouldBe double
                    }
                }
            }
        }

        listOf(true, false).forEach { isNewFirst ->
            test("a new episode in a renamed folder gets the show of the others, before them: $isNewFirst") {
                val root = addRoot(MediaKind.TV)
                val show = addTitle(MediaKind.TV, "Dark", 2017)
                write("/tv/Dark/S01E02.mkv")
                process(root)
                provider.matches.clear()

                rename("/tv/Dark", "/tv/Dark - Complete")
                write("/tv/Dark - Complete/S01E01.mkv")
                write("/tv/Dark - Complete/S01E03.mkv")
                process(root, isReversed = !isNewFirst)

                mediaLinkDao.findByRootMetadataIds(listOf(show), ContentAccess.All) shouldHaveSize 3
                find("/tv/Dark - Complete/S01E01.mkv").metadataId shouldBe MetadataId("Dark-s1e1")
                mediaLinkDao.all().none { isUncertain(it.filePath!!) } shouldBe true
            }

            test("all episodes get the show whose name their folder gets, new ones before the others: $isNewFirst") {
                val root = addRoot(MediaKind.TV)
                addTitle(MediaKind.TV, "Kingdom", 2012, id = "old")
                write("/tv/Kingdom/S01E02.mkv")
                process(root)
                find("/tv/Kingdom/S01E02.mkv").metadataId shouldBe MetadataId("old-s1e2")
                val show = addTitle(MediaKind.TV, "Kingdom", 2019, id = "new")
                val user = titles.addUser("user")
                titles.addPosition(user, MetadataId("old-s1e2"))

                rename("/tv/Kingdom", "/tv/Kingdom (2019)")
                write("/tv/Kingdom (2019)/S01E01.mkv")
                write("/tv/Kingdom (2019)/S01E03.mkv")
                process(root, isReversed = !isNewFirst)

                mediaLinkDao.all().map { it.rootMetadataId }.toSet() shouldBe setOf(show)
                statesDao.all().single().metadataId shouldBe MetadataId("new-s1e2")
            }
        }

        listOf(
            Triple("Alien" to 1979, "Aliens (1986)", "Aliens" to 1986),
            Triple("Alien" to 1979, "Aliens", "Aliens" to 1986),
            Triple("Dune" to 2021, "Dune (1984)", "Dune" to 1984),
        ).forEach { (old, newName, new) ->
            test("${old.first}.mkv of ${old.second} is corrected as $newName.mkv, also when the search failed first") {
                val root = addRoot(MediaKind.MOVIE)
                write("/movies/${old.first}.mkv")
                write("/movies/Other.mkv")
                val oldMovie = addTitle(MediaKind.MOVIE, old.first, old.second, id = "old")
                process(root)
                titles.addPosition(titles.addUser("user"), oldMovie)
                val newMovie = addTitle(MediaKind.MOVIE, new.first, new.second, id = "new")

                rename("/movies/${old.first}.mkv", "/movies/$newName.mkv")
                provider.isReachable = false
                process(root)
                val link = find("/movies/$newName.mkv")
                link.metadataId shouldBe oldMovie

                provider.isReachable = true
                identify(link.id)

                find("/movies/$newName.mkv").metadataId shouldBe newMovie
                isUncertain("/movies/$newName.mkv") shouldBe false
                statesDao.all().single().metadataId shouldBe newMovie
            }
        }

        test("Alien.mkv, which was matched to Aliens, is corrected as Alien (1979).mkv") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val aliens = addTitle(MediaKind.MOVIE, "Aliens", 1986)
            provider.matches["Alien"] = provider.matches.getValue("Aliens")
            process(root)
            find("/movies/Alien.mkv").metadataId shouldBe aliens
            val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)

            rename("/movies/Alien.mkv", "/movies/Alien (1979).mkv")
            process(root)

            find("/movies/Alien (1979).mkv").metadataId shouldBe alien
        }

        test("a title that was chosen by hand is kept when the search prefers another one of that name") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Dune.mkv")
            write("/movies/xyz.mkv")
            addTitle(MediaKind.MOVIE, "Dune", 1984, id = "old")
            process(root)
            val chosen = titles.addMovie("Dune", hasFile = false)
            setYear(chosen, 2021)
            choose("/movies/Dune.mkv", chosen)
            choose("/movies/xyz.mkv", chosen)
            provider.matches["Dune Extended"] = provider.matches.getValue("Dune")
            provider.matches["zyx"] = provider.matches.getValue("Dune")

            listOf("Dune.mkv" to "Dune {tmdb-438631}.mkv", "Dune {tmdb-438631}.mkv" to "Dune Extended.mkv", "xyz.mkv" to "zyx.mkv")
                .forEach { (name, newName) ->
                    rename("/movies/$name", "/movies/$newName")
                    process(root)
                    find("/movies/$newName").metadataId shouldBe chosen
                }
        }

        test("an edited title keeps its files when they are renamed") {
            val movies = addRoot(MediaKind.MOVIE)
            val tv = addRoot(MediaKind.TV)
            write("/movies/Dune.mkv")
            write("/tv/Dark/Dark S01E01.mkv")
            val movie = addTitle(MediaKind.MOVIE, "Dune", 2021)
            val show = addTitle(MediaKind.TV, "Dark", 2017)
            listOf(movies, tv).forEach { process(it) }
            listOf(movie, show).forEach { id ->
                MetadataEditor(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
                    .edit(
                        metadataDao.find(id).shouldNotBeNull(),
                        mapOf(MediaField.TITLE to "Mine", MediaField.RELEASE_DATE to "1950-01-01"),
                    )
            }
            provider.matches.clear()

            rename("/movies/Dune.mkv", "/movies/Dune (2021).mkv")
            rename("/tv/Dark", "/tv/Dark (2017)")
            write("/tv/Dark (2017)/Dark S01E02.mkv")
            listOf(movies, tv).forEach { process(it) }
            find("/movies/Dune (2021).mkv").metadataId shouldBe movie
            find("/tv/Dark (2017)/Dark S01E02.mkv").rootMetadataId shouldBe show
            listOf("/movies/Dune (2021).mkv", "/tv/Dark (2017)/Dark S01E01.mkv", "/tv/Dark (2017)/Dark S01E02.mkv")
                .filter { isUncertain(it) }
                .shouldBeEmpty()

            rename("/movies/Dune (2021).mkv", "/movies/Mine (1950).mkv")
            process(movies)
            find("/movies/Mine (1950).mkv").metadataId shouldBe movie
            isUncertain("/movies/Mine (1950).mkv") shouldBe false
        }

        test("a title that doesn't fit the new name is kept but listed when nothing is found") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)

            rename("/movies/Alien.mkv", "/movies/Prometheus.mkv")
            process(root)

            find("/movies/Prometheus.mkv").metadataId shouldBe alien
            isUncertain("/movies/Prometheus.mkv") shouldBe true
        }

        listOf(true, false).forEach { isRenamedAgain ->
            test("a job that waits for the metadata of the new title replaces the old one, unless renamed again: $isRenamedAgain") {
                val root = addRoot(MediaKind.MOVIE)
                write("/movies/Alien.mkv")
                write("/movies/Other.mkv")
                val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
                process(root)
                val match = ProviderMatch(provider.id, RemoteId.parseOrThrow("wire:movie:1"), MediaKind.MOVIE, "Aliens", 1986)
                provider.matches["Aliens"] = match
                rename("/movies/Alien.mkv", "/movies/Aliens.mkv")
                process(root)
                // Its metadata has to be fetched first.
                val link = find("/movies/Aliens.mkv")
                link.metadataId shouldBe alien
                val waiting = jobDao.listByTarget(TargetKind.MEDIA_LINK.name, link.id.value).single { it.parentJobId != null }
                val aliens = addTitle(MediaKind.MOVIE, "Aliens", 1986)
                db.execute("UPDATE metadata SET remote_id = 'wire:movie:1' WHERE id = ?", aliens.value)

                if (isRenamedAgain) rename("/movies/Aliens.mkv", "/movies/Alien.mkv")
                scan(root)
                jobDao.enqueue(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = waiting.targetPath,
                        payload = waiting.payload,
                        nextAttemptAt = 0,
                    ),
                )
                identifier.run(queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull())
                process(root)
                mediaLinkDao.findById(link.id).shouldNotBeNull().metadataId shouldBe if (isRenamedAgain) alien else aliens
            }
        }

        listOf(true, false).forEach { isIdentified ->
            test("a copy with a tag gets the title of the deleted original, after it was looked up itself: $isIdentified") {
                val root = addRoot(MediaKind.MOVIE)
                write("/movies/Blade Runner.mkv")
                write("/movies/Other.mkv")
                val movie = addTitle(MediaKind.MOVIE, "Blade Runner", 1982)
                process(root)
                val user = titles.addUser("user")
                titles.addPosition(user, movie)
                val file = fs.getPath("/movies/Blade Runner.mkv")
                val copy = fs.getPath("/movies/Blade Runner Final Cut.mkv")
                file.copyTo(copy)
                copy.setLastModifiedTime(FileTime.fromMillis(file.toString().hashCode().toLong()))
                if (isIdentified) process(root) else scan(root)

                file.deleteExisting()
                process(root)

                mediaLinkDao.findMissing().shouldBeEmpty()
                find(copy.toString()).metadataId shouldBe movie
                statesDao.findByUserIdAndMetadataId(user, movie, ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe
                    find(copy.toString()).id
            }
        }

        test("Alien.mkv is listed as Alien Romulus Extended.mkv when the search finds Alien: Romulus") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val movie = addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)
            addTitle(MediaKind.MOVIE, "Alien: Romulus", 2024)
            provider.matches["Alien Romulus Extended"] = provider.matches.getValue("Alien: Romulus")

            rename("/movies/Alien.mkv", "/movies/Alien Romulus Extended.mkv")
            process(root)

            find("/movies/Alien Romulus Extended.mkv").metadataId shouldBe movie
            isUncertain("/movies/Alien Romulus Extended.mkv") shouldBe true
        }

        test("a movie and its sequel are different, however its number is written") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Mission Impossible.mkv")
            write("/movies/Other.mkv")
            addTitle(MediaKind.MOVIE, "Mission Impossible", 1996)
            process(root)
            val sequel = addTitle(MediaKind.MOVIE, "Mission: Impossible II", 2000)
            provider.matches["Mission Impossible 2"] = provider.matches.getValue("Mission: Impossible II")

            rename("/movies/Mission Impossible.mkv", "/movies/Mission Impossible 2.mkv")
            process(root)
            find("/movies/Mission Impossible 2.mkv").metadataId shouldBe sequel
            isUncertain("/movies/Mission Impossible 2.mkv") shouldBe false

            // The search only finds the sequel.
            provider.matches["Mission Impossible"] = provider.matches.getValue("Mission: Impossible II")
            write("/movies/New/Mission Impossible.mkv")
            process(root)
            find("/movies/New/Mission Impossible.mkv").metadataId shouldBe sequel
            isUncertain("/movies/New/Mission Impossible.mkv") shouldBe true
        }

        listOf(
            Triple("The Office", "The Office US", true),
            Triple("Kingdom", "Kingdom Korean", false),
        ).forEach { (name, firstName, findsOther) ->
            test("the show of $name is looked up again after $firstName, whose search finds something: $findsOther") {
                val root = addRoot(MediaKind.TV)
                val old = addTitle(MediaKind.TV, name, 2001, id = "old")
                write("/tv/$name/S01E01.mkv")
                write("/tv/$name/S01E02.mkv")
                process(root)
                val new = addTitle(MediaKind.TV, name, 2019, id = "new")
                if (findsOther) provider.matches[firstName] = provider.matches.getValue(name)

                rename("/tv/$name", "/tv/$firstName")
                process(root)
                mediaLinkDao.all().map { it.rootMetadataId }.toSet() shouldBe setOf(old)
                mediaLinkDao.all().map { isUncertain(it.filePath!!) } shouldBe listOf(findsOther, findsOther)

                rename("/tv/$firstName", "/tv/$name (2019)")
                process(root)
                mediaLinkDao.all().map { it.rootMetadataId }.toSet() shouldBe setOf(new)
                mediaLinkDao.all().none { isUncertain(it.filePath!!) } shouldBe true
            }
        }

        listOf(
            Triple("The Office", "The Office US", "The.Office.S01E0"),
            Triple("Battlestar Galactica", "Battlestar Galactica 2005", "Battlestar Galactica - S01E0"),
            Triple("Dark", "Money Heist", "Dark S01E0"),
        ).forEach { (name, newName, file) ->
            test("files called $file are listed when the search for their new folder $newName finds another show") {
                val root = addRoot(MediaKind.TV)
                val old = addTitle(MediaKind.TV, name, 2001, id = "old")
                (1..2).forEach { write("/tv/$name/$file$it.mkv") }
                process(root)
                addTitle(MediaKind.TV, name.takeUnless { it == "Dark" } ?: newName, 2005, id = "new")
                provider.matches[newName] = provider.matches.values.last()

                rename("/tv/$name", "/tv/$newName")
                process(root)
                mediaLinkDao.all().map { it.rootMetadataId to isUncertain(it.filePath!!) } shouldBe List(2) { old to true }

                rename("/tv/$newName", "/tv/$name (2001)")
                process(root)
                mediaLinkDao.all().map { it.rootMetadataId to isUncertain(it.filePath!!) } shouldBe List(2) { old to false }
            }
        }

        test("files with the title of their show stay quiet when their folder gets an addition that isn't found") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark", 2017)
            write("/tv/Dark/Dark S01E01.mkv")
            process(root)
            rename("/tv/Dark", "/tv/Dark - Complete")
            process(root)
            find("/tv/Dark - Complete/Dark S01E01.mkv").rootMetadataId shouldBe dark
            isUncertain("/tv/Dark - Complete/Dark S01E01.mkv") shouldBe false
        }

        test("the show of a folder above doesn't hide that another one was found") {
            val root = addRoot(MediaKind.TV)
            val trek = addTitle(MediaKind.TV, "Star Trek", 1966)
            addTitle(MediaKind.TV, "Star Trek Discovery", 2017)
            write("/tv/Star Trek/Original/S01E02.mkv")
            process(root)
            rename("/tv/Star Trek/Original", "/tv/Star Trek/Star Trek Discovery")
            process(root)
            val path = "/tv/Star Trek/Star Trek Discovery/S01E02.mkv"
            (find(path).rootMetadataId != trek || isUncertain(path)) shouldBe true
        }

        listOf(1, 2, 3).forEach { count ->
            listOf(false, true).forEach { isListed ->
                test("$count moved episodes follow the show of a folder with another name, which is listed: $isListed") {
                    val root = addRoot(MediaKind.TV)
                    addTitle(MediaKind.TV, "Dark", 2017)
                    val heist = addTitle(MediaKind.TV, "Money Heist", 2017)
                    if (isListed) {
                        provider.matches["Haus des Geldes"] = provider.matches.getValue("Money Heist")
                        write("/tv/Money Heist/S01E01.mkv")
                    }
                    val resident = "/tv/Haus des Geldes/S01E01.mkv"
                    write(resident)
                    (1..count).forEach { write("/tv/Dark/S01E0$it.mkv") }
                    process(root)
                    mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find(resident).id, MetadataId("Money Heist-s1e1"), heist))
                    // Files are compared by the millisecond in which they were changed.
                    delay(5)

                    (1..count).forEach { rename("/tv/Dark/S01E0$it.mkv", "/tv/Haus des Geldes/1x0$it.mkv") }
                    process(root)
                    (1..count).forEach {
                        find("/tv/Haus des Geldes/1x0$it.mkv").metadataId shouldBe MetadataId("Money Heist-s1e$it")
                        isUncertain("/tv/Haus des Geldes/1x0$it.mkv") shouldBe isListed
                    }

                    write("/tv/Haus des Geldes/S01E02.mp4")
                    process(root)
                    find("/tv/Haus des Geldes/S01E02.mp4").rootMetadataId shouldBe heist
                }
            }
        }

        test("an episode follows the show that was chosen for its new folder, although the old one has the same name") {
            val root = addRoot(MediaKind.TV)
            addTitle(MediaKind.TV, "Kingdom", 2012, id = "old")
            write("/tv/Old/Kingdom (2012)/S01E02.mkv")
            write("/tv/Kingdom/S01E01.mkv")
            process(root)
            val chosen = addTitle(MediaKind.TV, "Kingdom", 2019, id = "new")
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find("/tv/Kingdom/S01E01.mkv").id, MetadataId("new-s1e1"), chosen))
            delay(5)

            rename("/tv/Old/Kingdom (2012)/S01E02.mkv", "/tv/Kingdom/S01E02.mkv")
            process(root)

            find("/tv/Kingdom/S01E02.mkv").metadataId shouldBe MetadataId("new-s1e2")
            isUncertain("/tv/Kingdom/S01E02.mkv") shouldBe false
        }

        test("episodes of a folder that were linked to several shows by hand keep them when it is renamed") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark", 2017)
            val heist = addTitle(MediaKind.TV, "Money Heist", 2017)
            write("/tv/Foo/S01E01.mkv")
            write("/tv/Foo/S01E02.mkv")
            process(root)
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find("/tv/Foo/S01E01.mkv").id, MetadataId("Dark-s1e1"), dark))
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find("/tv/Foo/S01E02.mkv").id, MetadataId("Money Heist-s1e2"), heist))

            rename("/tv/Foo", "/tv/Bar")
            process(root)

            find("/tv/Bar/S01E01.mkv").rootMetadataId shouldBe dark
            find("/tv/Bar/S01E02.mkv").rootMetadataId shouldBe heist
            mediaLinkDao.all().all { isUncertain(it.filePath!!) } shouldBe true
        }

        test("an episode that the show of its new folder doesn't have keeps its title until the show gets it") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark", 2017)
            val kingdom = addTitle(MediaKind.TV, "Kingdom", 2019)
            write("/tv/Kingdom/S01E01.mkv")
            write("/tv/Dark/S01E02.mkv")
            write("/tv/Dark/S01E03.mkv")
            process(root)
            db.execute("UPDATE metadata SET \"index\" = 9 WHERE id = 'Kingdom-s1e3'")

            rename("/tv/Dark/S01E03.mkv", "/tv/Kingdom/S01E03.mkv")
            process(root)
            finishRefreshes()
            val moved = "/tv/Kingdom/S01E03.mkv"
            find(moved).rootMetadataId shouldBe dark
            problemsOf(moved) shouldBe listOf(ProblemCode.NEEDS_EPISODE)
            // Only new metadata can help.
            discover(root).shouldBeEmpty()

            db.execute("UPDATE metadata SET \"index\" = 3 WHERE id = 'Kingdom-s1e3'")
            val retried = mediaLinkDao.findFilesMissingEpisode(kingdom).single()
            retried.filePath shouldBe moved
            identify(retried.id)
            find(moved).metadataId shouldBe MetadataId("Kingdom-s1e3")
            problemsOf(moved).shouldBeEmpty()
        }

        listOf(true, false).forEach { findsMatch ->
            test("a lookup that failed is repeated by the next scans until there is an answer, which is a match: $findsMatch") {
                val root = addRoot(MediaKind.MOVIE)
                write("/movies/Alien.mkv")
                write("/movies/Other.mkv")
                val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
                process(root)
                val aliens = if (findsMatch) addTitle(MediaKind.MOVIE, "Aliens", 1986) else null
                val id = find("/movies/Alien.mkv").id
                provider.isReachable = false
                rename("/movies/Alien.mkv", "/movies/Aliens.mkv")

                // Other scans don't add another job while there is one that tries again.
                discover(root).single().row.targetId shouldBe id.value
                discover(root).shouldBeEmpty()
                jobDao.recoverStaleClaims(1)
                claimAll(Stage.IDENTIFY).forEach { run(identifier, it) }
                repeat(2) {
                    process(root)
                    find("/movies/Aliens.mkv").run {
                        metadataId shouldBe alien
                        lifecycleState shouldBe LifecycleState.READY.name
                    }
                    problemsOf("/movies/Aliens.mkv") shouldBe listOf(ProblemCode.PROVIDER_UNAVAILABLE)
                }

                provider.isReachable = true
                process(root)
                find("/movies/Aliens.mkv").metadataId shouldBe (aliens ?: alien)
                problemsOf("/movies/Aliens.mkv").shouldBeEmpty()
                provider.searches.clear()
                process(root)
                provider.searches.shouldBeEmpty()
                jobDao
                    .itemDetail(id)
                    .shouldNotBeNull()
                    .summary.processing shouldBe false
            }
        }

        test("a renamed show can be played while its provider can't be reached, and is looked up by a later scan") {
            val root = addRoot(MediaKind.TV)
            val old = addTitle(MediaKind.TV, "Kingdom", 2012, id = "old")
            (1..3).forEach { write("/tv/Kingdom/Season 1/S01E0$it.mkv") }
            process(root)
            val new = addTitle(MediaKind.TV, "Kingdom", 2019, id = "new")
            provider.isReachable = false
            rename("/tv/Kingdom", "/tv/Kingdom (2019)")
            process(root)
            mediaLinkDao.all().map { it.rootMetadataId to it.lifecycleState }.toSet() shouldBe setOf(old to LifecycleState.READY.name)

            provider.isReachable = true
            process(root)
            mediaLinkDao.all().map { it.rootMetadataId }.toSet() shouldBe setOf(new)
        }

        test("a title whose metadata can't be fetched doesn't replace the old one, and is tried again by the next scan") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)
            provider.matches["Aliens"] = ProviderMatch(provider.id, RemoteId.parseOrThrow("wire:movie:1"), MediaKind.MOVIE, "Aliens", 1986)
            rename("/movies/Alien.mkv", "/movies/Aliens.mkv")
            process(root)

            val refresh = claimAll(Stage.REFRESH_METADATA).single()
            jobDao.fail(refresh.row.id, "", 1, terminal = true, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE))
            find("/movies/Aliens.mkv").run {
                metadataId shouldBe alien
                lifecycleState shouldBe LifecycleState.READY.name
            }
            discover(root).size shouldBe 1
        }

        test("a renamed file that wasn't ready is processed while the provider can't be reached") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)
            mediaLinkDao.setLifecycleState(find("/movies/Alien.mkv").id, LifecycleState.FAILED)
            provider.isReachable = false

            rename("/movies/Alien.mkv", "/movies/Aliens.mkv")
            process(root)

            find("/movies/Aliens.mkv").run {
                metadataId shouldBe alien
                lifecycleState shouldBe LifecycleState.READY.name
            }
        }

        test("renaming a file back removes the notice, also when the provider can't be reached") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)
            rename("/movies/Alien.mkv", "/movies/Prometheus.mkv")
            process(root)
            isUncertain("/movies/Prometheus.mkv") shouldBe true
            // Not for a name that says nothing new.
            rename("/movies/Prometheus.mkv", "/movies/Prometheus 1080p.mkv")
            process(root)
            isUncertain("/movies/Prometheus 1080p.mkv") shouldBe true

            provider.isReachable = false
            rename("/movies/Prometheus 1080p.mkv", "/movies/Alien.mkv")
            process(root)

            find("/movies/Alien.mkv").metadataId shouldBe alien
            problemsOf("/movies/Alien.mkv").shouldBeEmpty()
        }

        test("renaming the folder of a show back removes the notice of its files, and new ones are certain") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark", 2017)
            write("/tv/Dark/S01E01.mkv")
            write("/tv/Dark/S01E02.mkv")
            process(root)
            rename("/tv/Dark", "/tv/Kingdom")
            process(root)
            mediaLinkDao.all().map { it.rootMetadataId to isUncertain(it.filePath!!) }.toSet() shouldBe setOf(dark to true)

            rename("/tv/Kingdom", "/tv/Dark")
            write("/tv/Dark/S01E03.mkv")
            process(root)

            mediaLinkDao.all().map { it.rootMetadataId to isUncertain(it.filePath!!) } shouldBe List(3) { dark to false }
        }

        test("specials of a show without other files are looked up again when its metadata has them") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark", 2017)
            val kingdom = addTitle(MediaKind.TV, "Kingdom", 2019)
            val path = "/tv/Dark/Specials/Dark S00E01.mkv"
            write(path)
            write("/tv/Kingdom/Specials/Kingdom S00E01.mkv")
            process(root)
            finishRefreshes()
            problemsOf(path) shouldBe listOf(ProblemCode.NEEDS_EPISODE)

            mediaLinkDao.findFilesMissingEpisode(dark).map { it.filePath } shouldBe listOf(path)
            mediaLinkDao.findFilesMissingEpisode(kingdom).map { it.filePath } shouldBe listOf("/tv/Kingdom/Specials/Kingdom S00E01.mkv")
            // Its next refresh needs a folder.
            CommandTarget.Metadata(dark).resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)?.directoryId shouldBe
                find(path).directoryId
        }

        listOf(true, false).forEach { isReachable ->
            test("the result for the old name isn't stored when a file is renamed during the search, reachable: $isReachable") {
                val root = addRoot(MediaKind.MOVIE)
                write("/movies/Alien.mkv")
                write("/movies/Other.mkv")
                val alien = addTitle(MediaKind.MOVIE, "Alien", 1979)
                process(root)
                addTitle(MediaKind.MOVIE, "Aliens", 1986)
                val prometheus = addTitle(MediaKind.MOVIE, "Prometheus", 2012)
                rename("/movies/Alien.mkv", "/movies/Aliens.mkv")
                val running = discover(root).single()
                provider.duringSearch = {
                    provider.isReachable = isReachable
                    rename("/movies/Aliens.mkv", "/movies/Prometheus.mkv")
                    scan(root)
                }
                run(identifier, running)
                find("/movies/Prometheus.mkv").metadataId shouldBe alien
                problemsOf("/movies/Prometheus.mkv").shouldBeEmpty()

                provider.isReachable = true
                process(root)
                find("/movies/Prometheus.mkv").metadataId shouldBe prometheus
            }

            test("the result for an old episode number isn't stored when it is corrected during the search, reachable: $isReachable") {
                val root = addRoot(MediaKind.TV)
                addTitle(MediaKind.TV, "Dark", 2017)
                write("/tv/Dark/S01E01.mkv")
                val running = discover(root).single()
                provider.duringSearch = {
                    provider.isReachable = isReachable
                    rename("/tv/Dark/S01E01.mkv", "/tv/Dark/S01E02.mkv")
                    scan(root)
                }
                run(identifier, running)
                find("/tv/Dark/S01E02.mkv").metadataId.shouldBeNull()

                provider.isReachable = true
                process(root)
                find("/tv/Dark/S01E02.mkv").metadataId shouldBe MetadataId("Dark-s1e2")
                problemsOf("/tv/Dark/S01E02.mkv").shouldBeEmpty()
            }
        }

        test("a waiting result for an old name isn't lost when only a tag is added") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Alien.mkv")
            write("/movies/Other.mkv")
            addTitle(MediaKind.MOVIE, "Alien", 1979)
            process(root)
            val aliens = addTitle(MediaKind.MOVIE, "Aliens", 1986)
            rename("/movies/Alien.mkv", "/movies/Aliens.mkv")
            val running = discover(root).single()
            provider.duringSearch = { rename("/movies/Aliens.mkv", "/movies/Aliens 1080p.mkv").also { scan(root) } }
            run(identifier, running)
            process(root)
            find("/movies/Aliens 1080p.mkv").metadataId shouldBe aliens
        }

        test("the episode that an import told isn't guessed again, until the file is renamed") {
            val root = addRoot(MediaKind.TV)
            val show = addTitle(MediaKind.TV, "Dark", 2017)
            val other = metadataDao.find(addTitle(MediaKind.TV, "Other", 2019)).shouldNotBeNull()
            val episode = MetadataId("Dark-s1e3")
            val path = "/tv/Dark/S01E01.mkv"
            val importId = AcquisitionId("import")
            AcquisitionDao(db).insert(createAcquisition("import", show, state = AcquisitionState.IMPORTING), listOf(episode))
            AcquisitionDao(db).saveFiles(importId, listOf(createAcquisitionFile(importId, 0, listOf(episode), ImportStep.PLACED, path)))
            write(path)
            process(root)

            val link = find(path)
            link.run { listOf(metadataId, rootMetadataId, lifecycleState) } shouldBe listOf(episode, show, LifecycleState.READY.name)
            provider.searches.shouldBeEmpty()

            // The release alone is enough, also at another path.
            db.execute("DELETE FROM acquisition")
            MediaLinkReleaseDao(db).save(MediaLinkReleaseRow(link.id, origin = ReleaseOrigin.IMPORTED))
            val payloads = listOf(
                null,
                JobPayload.Recheck,
                JobPayload.NfoMatch,
                JobPayload.Identify(
                    RemoteId.parseOrThrow(other.remoteId!!),
                    seasonNumber = 1,
                    episodeNumber = 1,
                    filePath = path,
                    replaces = true,
                ),
            )
            payloads.forEach { payload ->
                identify(link.id, payload).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                find(path).run { listOf(metadataId, rootMetadataId) } shouldBe listOf(episode, show)
            }

            // Another number is another episode, so nothing is left of the old title until it's identified.
            rename(path, "/tv/Dark/S01E02.mkv")
            discover(root).forEach { run(identifier, it) }
            find("/tv/Dark/S01E02.mkv").run { id to metadataId } shouldBe (link.id to MetadataId("Dark-s1e2"))
        }
    })
