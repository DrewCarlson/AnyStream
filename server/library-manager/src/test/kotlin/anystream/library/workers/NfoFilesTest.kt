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

import anystream.commands.JobId
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.disc.discType
import anystream.library.CommandCoordinator
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.observability.testNotificationBus
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.nfo.NfoMetadata
import anystream.metadata.nfo.isUnchangedNfo
import anystream.metadata.nfo.parseNfo
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.util.ObjectId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock

fun testNfoMetadata(db: DSLContext) = NfoMetadata(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))

fun testNfoExporter(
    db: DSLContext,
    fs: FileSystem,
) = NfoExporter(LibraryDao(db), MediaLinkDao(db), testNfoMetadata(db), testLocalArtwork(db, fs), mockk(relaxed = true), fs)

fun testNfoFiles(
    db: DSLContext,
    fs: FileSystem,
): NfoFiles {
    val jobDao = SqliteJobDao(db)
    return NfoFiles(
        libraryDao = LibraryDao(db),
        mediaLinkDao = MediaLinkDao(db),
        metadataDao = MetadataDao(db),
        showOrderDao = ShowOrderDao(db),
        nfoMetadata = testNfoMetadata(db),
        exporter = testNfoExporter(db, fs),
        localArtwork = testLocalArtwork(db, fs),
        coordinator = CommandCoordinator(jobDao, PolicyResolver(jobDao, SqliteCommandPolicyDao(db)), stubJobScopeResolver()),
        queue = SqliteJobQueue(jobDao),
        notificationBus = testNotificationBus(),
        fs = fs,
    )
}

/** Knows titles by their ids at other sites, or else by their name. */
private class IdProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.MOVIE, MediaKind.TV)
    val titles = mutableMapOf<ExternalIds, ProviderMatch>()
    val searches = mutableListOf<ProviderQuery>()

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        searches += query
        val ids = query.externalIds
        val match = if (ids != null) titles[ids] else titles.values.firstOrNull { it.title == query.text }
        return WorkerOutcome.Success(listOfNotNull(match?.takeIf { it.mediaKind == query.mediaKind }))
    }

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Failure.ProviderFailure("wire")

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()
}

class NfoFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val nfoMetadata by bindForTest({ testNfoMetadata(db) })
        val nfoFiles by bindForTest({ testNfoFiles(db, fs) })
        val exporter by bindForTest({ testNfoExporter(db, fs) })
        val jobDao by bindForTest({ SqliteJobDao(db) })
        val queue by bindForTest({ SqliteJobQueue(jobDao) })
        val provider by bindForTest({ IdProvider() })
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
                scanner = MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()),
                music = mockk(),
                audiobooks = mockk(),
                books = mockk(),
            )
        })

        beforeTest { libraryDao.insertDefaultLibraries() }

        suspend fun addRoot(kind: MediaKind): Directory {
            val path = if (kind == MediaKind.MOVIE) "/movies" else "/tv"
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        /** Changed files have another size. */
        fun write(
            path: String,
            text: String = "",
        ) {
            val file = fs.getPath(path)
            file.parent.createDirectories()
            file.writeText(text)
            file.setLastModifiedTime(FileTime.fromMillis(1_000))
        }

        suspend fun addFile(
            root: Directory,
            path: String,
            id: MetadataId? = null,
            showId: MetadataId? = null,
        ): MediaLinkId {
            val file = fs.getPath(path)
            if (file.discType == null) write(path) else file.createDirectories()
            val now = Clock.System.now()
            val linkId = MediaLinkId(ObjectId.next())
            mediaLinkDao.insertLink(
                MediaLink(
                    id = linkId,
                    metadataId = id,
                    rootMetadataId = showId ?: id,
                    directoryId = root.id,
                    filePath = path,
                    descriptor = Descriptor.VIDEO,
                    mediaKind = if (path.startsWith("/tv")) MediaKind.TV else MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            mediaLinkDao.setLifecycleState(linkId, if (id == null) LifecycleState.SCANNED else LifecycleState.READY)
            return linkId
        }

        suspend fun setIds(
            id: MetadataId,
            tmdbId: Int,
            kind: String = "movie",
        ) {
            db.execute("UPDATE metadata SET tmdb_id = ?, remote_id = ? WHERE id = ?", tmdbId, "wire:$kind:$tmdbId", id.value)
        }

        suspend fun find(id: MetadataId): Metadata = metadataDao.find(id).shouldNotBeNull()

        suspend fun title(id: String): String? = find(MetadataId(id)).title

        suspend fun scan(root: Directory) {
            val links = mediaLinkDao.findByBasePath(root.filePath)
            nfoFiles.update(links, JobId(1), JobTrigger.AUTO)
            nfoFiles.removeMissing(root.filePath, JobId(1), JobTrigger.AUTO)
        }

        suspend fun jobs(
            kind: TargetKind,
            id: String,
            stage: Stage,
        ): List<JobRow> = jobDao.listByTarget(kind.name, id).filter { it.stage == stage }

        suspend fun identify(
            id: MediaLinkId,
            payload: JobPayload? = null,
        ): WorkerOutcome<*> {
            queue.submit(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = id.value,
                    targetPath = "/${id.value}",
                    nextAttemptAt = 0,
                    payload = payload?.encode(),
                ),
            )
            return identifier.run(queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull())
        }

        fun movieNfo(
            title: String,
            tmdbId: Int? = null,
        ) = "<movie><title>$title</title>${tmdbId?.let { "<uniqueid type=\"tmdb\">$it</uniqueid>" }.orEmpty()}</movie>"

        test("a scan notices new, changed and deleted files") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            setIds(movie, 348)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            scan(root)
            title("Alien") shouldBe "Alien"

            write("/movies/Alien/MOVIE.nfo", movieNfo("One"))
            scan(root)
            title("Alien") shouldBe "One"
            write("/movies/Alien/Alien.nfo", movieNfo("Second"))
            scan(root)
            withClue("the file of the movie itself comes first") { title("Alien") shouldBe "Second" }
            write("/movies/Alien/Alien.nfo", movieNfo("The third"))
            scan(root)
            title("Alien") shouldBe "The third"
            write("/movies/Alien/Alien.nfo", "<movie><title>Broken")
            scan(root)
            title("Alien") shouldBe "The third"
            jobs(TargetKind.METADATA, "Alien", Stage.REFRESH_METADATA).size shouldBe 0

            listOf("Alien.nfo", "MOVIE.nfo").forEach { fs.getPath("/movies/Alien/$it").deleteExisting() }
            scan(root)
            nfoMetadata.findAll(listOf(movie)) shouldBe emptyMap()
            jobs(TargetKind.METADATA, "Alien", Stage.REFRESH_METADATA).size shouldBe 1
        }

        test("a movie.nfo is only for a folder with a single movie") {
            val root = addRoot(MediaKind.MOVIE)
            val (alien, dune) = listOf("Alien", "Dune").map { titles.addMovie(it, hasFile = false) }
            addFile(root, "/movies/Mixed/Alien.mkv", alien)
            addFile(root, "/movies/Mixed/Dune.mkv", dune)
            addFile(root, "/movies/Dune.mkv", dune)
            write("/movies/Mixed/movie.nfo", movieNfo("Wrong"))
            write("/movies/movie.nfo", movieNfo("Wrong"))
            scan(root)
            title("Alien") to title("Dune") shouldBe ("Alien" to "Dune")
        }

        test("shows, seasons and all episodes of a file get their own title") {
            val root = addRoot(MediaKind.TV)
            val show = titles.addShow("Dark", mapOf(1 to 3), hasFile = { _, _ -> false })
            val file = addFile(root, "/tv/Dark/Season 1/Dark S01E01-E02.mkv", MetadataId("Dark-s1e1"), show)
            mediaLinkDao.updateMetadataIds(
                MediaLinkMetadataUpdate(file, MetadataId("Dark-s1e1"), show, listOf(MetadataId("Dark-s1e2"))),
            )
            write("/tv/Dark/tvshow.nfo", "<tvshow><title>Twenty Four</title></tvshow>")
            write("/tv/Dark/Season 1/season.nfo", "<season><title>Day 1</title><seasonnumber>1</seasonnumber></season>")
            write(
                "/tv/Dark/Season 1/Dark S01E01-E02.nfo",
                (1..2).joinToString("") {
                    "<episodedetails><title>Hour $it</title><season>1</season><episode>$it</episode></episodedetails>"
                },
            )
            // The second scan must not forget any of them.
            repeat(2) {
                scan(root)
                listOf("Dark", "Dark-s1", "Dark-s1e1", "Dark-s1e2", "Dark-s1e3").map { title(it) } shouldBe
                    listOf("Twenty Four", "Day 1", "Hour 1", "Hour 2", "Dark-s1e3")
            }
            nfoMetadata.findAll(listOf(MetadataId("Dark-s1e2"))).keys shouldBe setOf(MetadataId("Dark-s1e2"))
        }

        test("files without a title, or with another one than their NFO file, are looked up") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            setIds(movie, 348)
            val wrong = addFile(root, "/movies/A/A.mkv", movie)
            val unknown = addFile(root, "/movies/B/B.mkv")
            val nameless = addFile(root, "/movies/C/C.mkv")
            write("/movies/A/A.nfo", movieNfo("Aliens", 679))
            write("/movies/B/B.nfo", movieNfo("Aliens", 679))
            repeat(2) { scan(root) }
            title("Alien") shouldBe "Alien"
            jobs(TargetKind.MEDIA_LINK, wrong.value, Stage.IDENTIFY).map { it.payload.decodeJobPayload<JobPayload.NfoMatch>() } shouldBe
                listOf(JobPayload.NfoMatch)
            jobs(TargetKind.MEDIA_LINK, unknown.value, Stage.IDENTIFY).map { it.payload } shouldBe listOf(null)
            jobs(TargetKind.MEDIA_LINK, nameless.value, Stage.IDENTIFY) shouldBe emptyList()
        }

        test("ids decide which movie it is, whatever the file is called") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Aliens", hasFile = false)
            setIds(movie, 679)
            val local = addFile(root, "/movies/Nonsense/xyz.mkv")
            write("/movies/Nonsense/movie.nfo", "https://www.themoviedb.org/movie/679-aliens")
            identify(local).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            mediaLinkDao.findById(local)?.metadataId shouldBe movie
            provider.searches shouldBe emptyList()

            val remote = RemoteId.parseOrThrow("wire:movie:1")
            provider.titles[ExternalIds(imdb = "tt0000001")] = ProviderMatch(provider.id, remote, MediaKind.MOVIE, "Else", 2000)
            val imported = addFile(root, "/movies/Other/Other.mkv")
            write("/movies/Other/Other.nfo", "<movie><title>Other name</title><uniqueid type=\"imdb\">tt0000001</uniqueid></movie>")
            identify(imported).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            jobs(TargetKind.METADATA, remote.canonical, Stage.REFRESH_METADATA).size shouldBe 1
        }

        test("a disc only has the movie.nfo next to its folder") {
            val root = addRoot(MediaKind.MOVIE)
            nfoMetadata.setWritten(root.libraryId, true)
            val (dune, alien) = listOf("Dune", "Alien").map { titles.addMovie(it, hasFile = false) }
            setIds(dune, 438631)
            val disc = addFile(root, "/movies/xyz/BDMV")
            write("/movies/xyz/movie.nfo", "https://www.themoviedb.org/movie/438631-dune")
            identify(disc).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            mediaLinkDao.findById(disc)?.metadataId shouldBe dune

            addFile(root, "/movies/Alien (1979)/VIDEO_TS", alien)
            exporter.write(alien)
            fs
                .getPath("/movies/Alien (1979)")
                .listDirectoryEntries()
                .map { it.name }
                .toSet() shouldBe setOf("VIDEO_TS", "movie.nfo")
            fs.getPath("/movies/Alien (1979)/VIDEO_TS").listDirectoryEntries() shouldBe emptyList()
        }

        test("a wrong title is replaced, but not one that the user chose") {
            val root = addRoot(MediaKind.MOVIE)
            val (alien, aliens) = listOf("Alien" to 348, "Aliens" to 679).map { (title, id) ->
                titles.addMovie(title, hasFile = false).also { setIds(it, id) }
            }
            val wrong = addFile(root, "/movies/A/A.mkv", alien)
            val chosen = addFile(root, "/movies/B/B.mkv")
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(chosen, alien, alien, isChosen = true))
            listOf("A", "B").forEach { write("/movies/$it/$it.nfo", movieNfo("Aliens", 679)) }
            listOf(wrong, chosen).forEach { identify(it, JobPayload.NfoMatch) }
            mediaLinkDao.findById(wrong)?.metadataId shouldBe aliens
            mediaLinkDao.findById(chosen)?.metadataId shouldBe alien
        }

        test("a title that the user chose while the one of the NFO file was loaded stays") {
            val root = addRoot(MediaKind.MOVIE)
            val (alien, aliens) = listOf("Alien" to 348, "Aliens" to 679).map { (title, id) ->
                titles.addMovie(title, hasFile = false).also { setIds(it, id) }
            }
            val file = addFile(root, "/movies/A/A.mkv")
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(file, alien, alien, isChosen = true))
            identify(file, JobPayload.Identify(RemoteId.parseOrThrow("wire:movie:679"), replaces = true))
            mediaLinkDao.findById(file)?.metadataId shouldBe alien

            val other = addFile(root, "/movies/B/B.mkv", alien)
            identify(other, JobPayload.Identify(RemoteId.parseOrThrow("wire:movie:679"), replaces = true))
            mediaLinkDao.findById(other)?.metadataId shouldBe aliens
        }

        test("a file can still be played when the title in its NFO file can't be loaded") {
            val root = addRoot(MediaKind.MOVIE)
            val file = addFile(root, "/movies/A/A.mkv", titles.addMovie("Alien", hasFile = false))
            val missing = JobPayload.Identify(RemoteId.parseOrThrow("wire:movie:679"), replaces = true)
            identify(file, missing).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            listOf(JobPayload.NfoMatch, missing).forEach { payload ->
                val job = queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = file.value,
                        targetPath = "/${file.value}",
                        nextAttemptAt = 0,
                        payload = payload.encode(),
                    ),
                )
                queue.fail(job, "offline", terminal = true, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE))
            }
            mediaLinkDao.getLifecycleState(file) shouldBe LifecycleState.READY
        }

        test("an episode gets the number in its NFO file without one of the show") {
            val root = addRoot(MediaKind.TV)
            val show = titles.addShow("Dark", mapOf(1 to 3), hasFile = { _, _ -> false })
            val file = addFile(root, "/tv/Dark/Dark S01E01.mkv", MetadataId("Dark-s1e1"), show)
            write("/tv/Dark/Dark S01E01.nfo", "<episodedetails><season>1</season><episode>3</episode></episodedetails>")
            scan(root)
            jobs(TargetKind.MEDIA_LINK, file.value, Stage.IDENTIFY).size shouldBe 1
            identifier.run(queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull())
            mediaLinkDao.findById(file)?.metadataId shouldBe MetadataId("Dark-s1e3")
        }

        test("episodes belong to the show of their tvshow.nfo and have the numbers in their own file") {
            val root = addRoot(MediaKind.TV)
            val show = titles.addShow("Dark", mapOf(1 to 3), hasFile = { _, _ -> false })
            setIds(show, 70523, "tv")
            write("/tv/xyz/tvshow.nfo", "<tvshow><uniqueid type=\"tmdb\">70523</uniqueid></tvshow>")
            val named = addFile(root, "/tv/xyz/abc S01E02.mkv")
            val numbered = addFile(root, "/tv/xyz/first.mkv")
            write("/tv/xyz/first.nfo", "<episodedetails><season>1</season><episode>3</episode></episodedetails>")
            listOf(named, numbered).forEach { identify(it).shouldBeInstanceOf<WorkerOutcome.Success<*>>() }
            listOf(named, numbered).map { mediaLinkDao.findById(it)?.metadataId } shouldBe
                listOf(MetadataId("Dark-s1e2"), MetadataId("Dark-s1e3"))
        }

        test("nothing is written unless it is turned on") {
            val root = addRoot(MediaKind.MOVIE)
            addFile(root, "/movies/Alien/Alien.mkv", titles.addMovie("Alien", hasFile = false))
            scan(root)
            fs.getPath("/movies/Alien").listDirectoryEntries().map { it.name } shouldBe listOf("Alien.mkv")
        }

        test("a library folder inside of another one follows its own library") {
            val root = addRoot(MediaKind.MOVIE)
            nfoMetadata.setWritten(root.libraryId, true)
            val other = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
            val nested = libraryDao.insertDirectory(null, other.id, "/movies/Kids")
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(nested, "/movies/Kids/Alien/Alien.mkv", movie)
            exporter.write(movie)
            fs.getPath("/movies/Kids/Alien").listDirectoryEntries().map { it.name } shouldBe listOf("Alien.mkv")
        }

        test("own files are written, updated and never read") {
            val root = addRoot(MediaKind.MOVIE)
            nfoMetadata.setWritten(root.libraryId, true)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.1080p.mkv", movie)
            scan(root)
            val file = fs.getPath("/movies/Alien/Alien.1080p.nfo")
            parseNfo(file.readBytes())?.entries?.map { it.title.title } shouldBe listOf("Alien")

            db.execute("UPDATE metadata SET title = 'New' WHERE id = 'Alien'")
            scan(root)
            title("Alien") shouldBe "New"
            exporter.write(movie)
            parseNfo(file.readBytes())?.entries?.map { it.title.title } shouldBe listOf("New")
            isUnchangedNfo(file.readBytes()) shouldBe true
            withClue("no temporary file is left") { file.parent.listDirectoryEntries().size shouldBe 2 }

            file.writeText(file.readText().replace("New", "By hand"))
            exporter.write(movie)
            scan(root)
            title("Alien") shouldBe "By hand"
            exporter.write(movie)
            file.readText().contains("By hand") shouldBe true
        }

        test("files of other programs are never overwritten") {
            val root = addRoot(MediaKind.MOVIE)
            nfoMetadata.setWritten(root.libraryId, true)
            val names = listOf("A", "B", "C", "D")
            val movies = names.map { name -> titles.addMovie(name, hasFile = false).also { addFile(root, "/movies/$name/$name.mkv", it) } }
            write("/movies/A/A.nfo", movieNfo("Foreign"))
            write("/movies/B/b.NFO", "only text")
            write("/movies/C/movie.nfo", movieNfo("Foreign"))
            fs.getPath("/movies/D/D.nfo").createDirectories()
            movies.forEach { exporter.write(it) }
            scan(root)
            movies.forEach { exporter.write(it) }
            names.map { name ->
                fs
                    .getPath("/movies/$name")
                    .listDirectoryEntries()
                    .map { it.name }
                    .toSet()
            } shouldBe listOf(
                setOf("A.mkv", "A.nfo"),
                setOf("B.mkv", "b.NFO"),
                setOf("C.mkv", "movie.nfo"),
                setOf("D.mkv", "D.nfo"),
            )
            fs.getPath("/movies/A/A.nfo").readText() shouldBe movieNfo("Foreign")
            fs.getPath("/movies/B/b.NFO").readText() shouldBe "only text"
        }

        test("nothing is written through links that lead out of the library") {
            val root = addRoot(MediaKind.MOVIE)
            nfoMetadata.setWritten(root.libraryId, true)
            val (linked, file) = listOf("Linked", "File").map { titles.addMovie(it, hasFile = false) }
            fs.getPath("/outside").createDirectories()
            fs.getPath("/movies/Linked").createSymbolicLinkPointingTo(fs.getPath("/outside"))
            fs.getPath("/outside/Linked.mkv").writeBytes(ByteArray(0))
            mediaLinkDao.insertLink(
                mediaLinkDao.findById(addFile(root, "/movies/File/File.mkv", file))!!.copy(
                    id = MediaLinkId("linked"),
                    metadataId = linked,
                    rootMetadataId = linked,
                    filePath = "/movies/Linked/Linked.mkv",
                ),
            )
            val target = fs.getPath("/outside/target.nfo")
            fs.getPath("/movies/File/File.nfo").createSymbolicLinkPointingTo(target)
            listOf(linked, file).forEach { exporter.write(it) }
            fs.getPath("/outside").listDirectoryEntries().map { it.name } shouldBe listOf("Linked.mkv")
            target.exists() shouldBe false
        }

        test("shows are written with their seasons and episodes, an edit only with its own file") {
            val root = addRoot(MediaKind.TV)
            nfoMetadata.setWritten(root.libraryId, true)
            val show = titles.addShow("Dark", mapOf(1 to 1), hasFile = { _, _ -> false })
            addFile(root, "/tv/Dark/Season 1/Dark S01E01.mkv", MetadataId("Dark-s1e1"), show)
            scan(root)
            val files = listOf("tvshow.nfo", "Season 1/season.nfo", "Season 1/Dark S01E01.nfo").map { fs.getPath("/tv/Dark/$it") }

            fun written() =
                files.map { file ->
                    parseNfo(file.readBytes())
                        ?.entries
                        ?.single()
                        ?.title
                        ?.title
                }
            written() shouldBe listOf("Dark", "Dark-s1", "Dark-s1e1")

            db.execute("UPDATE metadata SET title = title || '!'")
            exporter.writeEdited(find(show))
            written() shouldBe listOf("Dark!", "Dark-s1", "Dark-s1e1")
            exporter.write(show)
            written() shouldBe listOf("Dark!", "Dark-s1!", "Dark-s1e1!")
        }
    })
