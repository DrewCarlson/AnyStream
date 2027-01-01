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
package anystream.library.files

import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.DownloadedSubtitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaLinkVersion
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.RecycledFileDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createAcquisitionFile
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.watcher.FileSystemWatcher
import anystream.library.workers.LifecyclePublisher
import anystream.media.scanner.MediaFileScanner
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
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.ReleaseOrigin
import anystream.models.Stage
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.DownloadedSubtitle
import anystream.util.RECYCLE_BIN
import anystream.util.createTemporaryName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.createLinkPointingTo
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.notExists
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private val IMPORT = AcquisitionId("import")

class DiskLibraryFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val statesDao by bindForTest({ PlaybackStatesDao(db) })
        val releaseDao by bindForTest({ MediaLinkReleaseDao(db) })
        val recycledFileDao by bindForTest({ RecycledFileDao(db) })
        val acquisitionDao by bindForTest({ AcquisitionDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val fs by bindFileSystem()
        val queue by bindForTest({ SqliteJobQueue(SqliteJobDao(db)) })
        val clock = object : Clock {
            override fun now() = ACQUISITION_TIME
        }

        /** Folders with a disk of their own. */
        val mounts = mutableSetOf<String>()

        /** Like the ones of a server that was just started. */
        fun createScanner() =
            MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()).apply {
                isOnOtherDisk = { path, _ -> path.toString() in mounts }
            }

        fun createFiles(scanner: MediaFileScanner): DiskLibraryFiles {
            val watcher = mockk<FileSystemWatcher> { every { hold(any()) } returns AutoCloseable {} }
            return DiskLibraryFiles(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                recycledFileDao = recycledFileDao,
                releaseDao = releaseDao,
                scanner = scanner,
                watcher = watcher,
                analyzer = mockk(),
                queue = queue,
                lifecycle = LifecyclePublisher(),
                mediaChangeNotifier = testMediaChangeNotifier(),
                fs = fs,
                clock = clock,
            )
        }
        val scanner by bindForTest({ createScanner() })
        val files by bindForTest({ createFiles(scanner) })

        suspend fun addRoot(
            path: String = "/movies",
            kind: MediaKind = MediaKind.MOVIE,
        ): Directory {
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        fun write(
            path: String,
            content: String = path,
        ): Path =
            fs.getPath(path).apply {
                parent.createDirectories()
                writeText(content)
                setLastModifiedTime(FileTime.fromMillis(1_000_000L + (content.hashCode() and 0xFFFFFF)))
            }

        suspend fun find(path: String): MediaLink? = mediaLinkDao.findByFilePath(path)

        /** A file with a title that [user] has watched for 50 minutes. */
        suspend fun match(
            path: String,
            title: MetadataId,
            user: UserId? = null,
        ): MediaLink {
            val link = find(path).shouldNotBeNull()
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, title, title))
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.READY)
            if (user != null) titles.addPosition(user, title)
            return find(path).shouldNotBeNull()
        }

        suspend fun startImport(
            title: MetadataId,
            step: ImportStep,
            target: String,
            episodes: List<MetadataId> = listOf(title),
        ) {
            acquisitionDao.insert(createAcquisition(IMPORT.value, title, state = AcquisitionState.IMPORTING), episodes)
            acquisitionDao.saveFiles(IMPORT, listOf(createAcquisitionFile(IMPORT, 0, episodes, step, target)))
        }

        suspend fun moveStep(
            from: ImportStep,
            to: ImportStep,
        ) = acquisitionDao.changeFile(IMPORT, 0, from) { it.copy(step = to) }.shouldNotBeNull()

        fun createRelease(name: String = "Release") =
            MediaLinkReleaseRow(
                mediaLinkId = MediaLinkId("unknown"),
                versionId = WantedVersionId("version"),
                acquisitionId = IMPORT,
                releaseTitle = name,
                origin = ReleaseOrigin.IMPORTED,
                tier = 1,
                points = 5,
            )

        /** As if the server had imported these subtitles. */
        suspend fun markImported(path: String) =
            releaseDao.save(createRelease().copy(mediaLinkId = find(path).shouldNotBeNull().id, versionId = null))

        fun known(
            path: String,
            root: Directory,
            titleIds: List<MetadataId>,
            release: MediaLinkReleaseRow? = createRelease(),
        ) = KnownFile(fs.getPath(path), root.libraryId, titleIds, release, IMPORT, 0)

        fun request(
            link: MediaLink,
            keepsRecord: Boolean,
            replacedBy: MediaLinkId? = null,
            titleIds: List<MetadataId> = listOfNotNull(link.metadataId),
        ) = RecycleRequest(link, titleIds, "Title", keepsRecord, replacedBy)

        suspend fun DiskLibraryFiles.recycleOrFail(request: RecycleRequest): RecycledFileRow =
            recycle(request).shouldBeInstanceOf<RecycleResult.Moved>().file

        suspend fun positionOf(
            user: UserId,
            title: MetadataId,
        ) = statesDao.findByUserIdAndMetadataId(user, title, ContentAccess.All)?.run { mediaLinkId to position }

        suspend fun claimAll(stage: Stage): List<String> =
            buildList {
                while (true) add((queue.claimNext(stage, "test") ?: break).row.targetId)
            }

        fun bin(folder: String = "/movies"): Path = fs.getPath(folder, RECYCLE_BIN)

        beforeTest {
            mounts.clear()
            libraryDao.insertDefaultLibraries()
        }

        test("a new file gets its title, folders and analysis without a scan") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            startImport(movie, ImportStep.PLACED, "/movies/Some/Folder/Release.mkv")
            write("/movies/Some/Folder/Release.mkv")

            val link = files.register(known("/movies/Some/Folder/Release.mkv", root, listOf(movie)))

            link.run { listOf(metadataId, rootMetadataId) } shouldBe listOf(movie, movie)
            link.lifecycleState shouldBe LifecycleState.MATCHED.name
            link.chosenAt.shouldBeNull()
            val folder = libraryDao.fetchDirectory(link.directoryId).shouldNotBeNull()
            folder.filePath shouldBe "/movies/Some/Folder"
            libraryDao.fetchDirectory(folder.parentId!!).shouldNotBeNull().parentId shouldBe root.id
            releaseDao.find(link.id)?.releaseTitle shouldBe "Release"
            claimAll(Stage.ANALYZE) shouldContainExactly listOf(link.id.value)

            // The scan afterwards has nothing to do.
            scanner.scan(root)
            find("/movies/Some/Folder/Release.mkv") shouldBe link
        }

        listOf(ImportStep.TRANSFERRING, ImportStep.PLACED).forEach { step ->
            test("a scan that finds a new file at the step $step already knows its episodes") {
                val root = addRoot("/tv", MediaKind.TV)
                val show = titles.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
                val episodes = listOf(MetadataId("show-s1e2"), MetadataId("show-s1e3"))
                // By its name, it would be another episode.
                val path = "/tv/Show/Other S01E01.mkv"
                startImport(show, step, path, episodes)
                write(path)
                scanner.scan(root)

                val found = find(path).shouldNotBeNull()
                found.run { listOf(metadataId, rootMetadataId) } shouldBe listOf(episodes[0], show)
                mediaLinkDao.findAdditionalEpisodeIds(found.id) shouldContainExactly episodes.drop(1)
                found.chosenAt.shouldBeNull()

                files.register(known(path, root, episodes)).id shouldBe found.id
                mediaLinkDao.all() shouldHaveSize 1
                releaseDao.find(found.id).shouldNotBeNull()
                acquisitionDao.findFiles(IMPORT).single().run { this.step to mediaLinkId } shouldBe (ImportStep.REGISTERED to found.id)
            }
        }

        test("a movie that is called like a trailer stays a movie") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val path = "/movies/Movie (2020)/Movie (2020)-trailer.mkv"
            startImport(movie, ImportStep.PLACED, path)
            write(path)
            scanner.scan(root)
            find(path).shouldNotBeNull().run { metadataId to extraType } shouldBe (movie to null)
            files.register(known(path, root, listOf(movie)))
            scanner.scan(root)
            find(path).shouldNotBeNull().run { metadataId to extraType } shouldBe (movie to null)
        }

        test("files outside of the library, without a title or of another type aren't added") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/other/A.mkv")
            write("/movies/A.exe")
            write("/movies/A.mkv")
            listOf(
                known("/other/A.mkv", root, listOf(movie)),
                known("/movies/../other/A.mkv", root, listOf(movie)),
                known("/movies/A.exe", root, listOf(movie)),
                known("/movies/A.mkv", root, listOf(MetadataId("unknown"))),
            ).forEach { runCatching { files.register(it) }.exceptionOrNull().shouldBeInstanceOf<IllegalArgumentException>() }
            mediaLinkDao.all().shouldBeEmpty()
        }

        /** Each true is a scan before the step of that number. The last one is after everything. */
        val scans = listOf(List(5) { false }, List(5) { true }) + List(5) { step -> List(5) { it == step } }
        scans.forEachIndexed { index, scanBefore ->
            listOf(false, true).forEach { isRestarted ->
                val name = if (isRestarted) "a restart and a scan" else "a scan"
                test("a file is replaced at the same path with $name in between, variant $index") {
                    val root = addRoot()
                    val path = "/movies/A/A.mkv"
                    write(path, "old")
                    val movie = titles.addMovie("movie", hasFile = false)
                    val user = titles.addUser("user")
                    scanner.scan(root)
                    // Another version, which must not get the positions, and another file, so that the library is never empty.
                    write("/movies/A/A 4K.mkv")
                    write("/movies/B/B.mkv")
                    scanner.scan(root)
                    val old = match(path, movie, user)
                    match("/movies/A/A 4K.mkv", movie)

                    var current = files to scanner

                    suspend fun beforeStep(number: Int) {
                        if (isRestarted) {
                            val newScanner = createScanner()
                            current = createFiles(newScanner) to newScanner
                            current.first.finishInterrupted()
                        }
                        if (scanBefore[number]) current.second.scan(root)
                    }

                    startImport(movie, ImportStep.PLACED_TEMPORARY, path)
                    val temporary = write("/movies/A/${createTemporaryName()}", "new content")
                    beforeStep(0)
                    moveStep(ImportStep.PLACED_TEMPORARY, ImportStep.OLD_IN_BIN)
                    val recycled = current.first.recycleOrFail(request(old, keepsRecord = true))
                    beforeStep(1)
                    // The server doesn't know anymore that this is done.
                    current.first.recycleOrFail(request(old, keepsRecord = true)).id shouldBe recycled.id
                    moveStep(ImportStep.OLD_IN_BIN, ImportStep.RENAMED)
                    beforeStep(2)
                    temporary.moveTo(fs.getPath(path), ATOMIC_MOVE)
                    beforeStep(3)
                    val new = current.first.register(known(path, root, listOf(movie)))
                    beforeStep(4)

                    new.id shouldBe old.id
                    val stored = find(path).shouldNotBeNull()
                    stored.run { listOf(id, metadataId, missingSince) } shouldBe listOf(old.id, movie, null)
                    stored.sizeBytes shouldBe "new content".length.toLong()
                    positionOf(user, movie) shouldBe (old.id to 50.minutes)
                    releaseDao.find(old.id)?.releaseTitle shouldBe "Release"
                    fs.getPath(recycled.path).readText() shouldBe "old"
                    fs.getPath(path).readText() shouldBe "new content"
                    mediaLinkDao.all().map { it.filePath }.toSet() shouldBe setOf(path, "/movies/A/A 4K.mkv", "/movies/B/B.mkv")
                }
            }
        }

        test("the only file of a library can be replaced at the same path") {
            val root = addRoot()
            val path = "/movies/A.mkv"
            write(path, "old")
            scanner.scan(root)
            val movie = titles.addMovie("movie", hasFile = false)
            val old = match(path, movie)
            startImport(movie, ImportStep.OLD_IN_BIN, path)
            files.recycleOrFail(request(old, keepsRecord = true))

            files.isConnected(fs.getPath(path)) shouldBe true
            scanner.scan(root)
            find(path)?.missingSince.shouldBeNull()
            write(path, "new")
            files.register(known(path, root, listOf(movie))).id shouldBe old.id
        }

        test("what was made from the old content is deleted once, and only when it's another file") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv", "old")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie)
            files.recycleOrFail(request(old, keepsRecord = true))
            write("/movies/A.mkv", "new")
            coroutineScope {
                val replaced = async(start = CoroutineStart.UNDISPATCHED) { scanner.removedLinks.first() }
                files.register(known("/movies/A.mkv", root, listOf(movie)))
                replaced.await() shouldBe old.id

                val again = async(start = CoroutineStart.UNDISPATCHED) { scanner.removedLinks.first() }
                files.register(known("/movies/A.mkv", root, listOf(movie)))
                again.isCompleted shouldBe false
                again.cancel()
            }
        }

        test("a scan that started before a file was registered doesn't take its release away") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv", "old")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie)
            write("/movies/A.mkv", "new")
            files.register(known("/movies/A.mkv", root, listOf(movie)))
            val current = find("/movies/A.mkv").shouldNotBeNull()
            // What such a scan does with the version it read.
            val version = MediaLinkVersion(old.id, current.sizeBytes!!, current.modifiedAt!!)
            mediaLinkDao.replaceFile(version) shouldBe false
            find("/movies/A.mkv") shouldBe current
            releaseDao.find(old.id).shouldNotBeNull()
        }

        test("a file with another path takes the positions, and the old one goes with its subtitles and folder") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val user = titles.addUser("user")
            write("/movies/Old/A.mkv")
            write("/movies/Old/A.en.srt")
            write("/movies/B/B.mkv")
            scanner.scan(root)
            val old = match("/movies/Old/A.mkv", movie, user)
            releaseDao.save(createRelease("Old release").copy(mediaLinkId = old.id))
            markImported("/movies/Old/A.en.srt")
            write("/movies/New/A.mkv", "new")
            val new = files.register(known("/movies/New/A.mkv", root, listOf(movie)))

            val file = files.recycleOrFail(request(old, keepsRecord = false, replacedBy = new.id))

            file.run { listOf(originalPath, mediaLinkId, rootMetadataId, metadataIds, title, libraryId) } shouldBe
                listOf("/movies/Old/A.mkv", old.id, movie, listOf(movie), "Title", root.libraryId)
            file.run { listOf(movedAt, deleteAt) } shouldBe listOf(ACQUISITION_TIME, ACQUISITION_TIME + 7.days)
            file.path shouldBe bin().resolve("${file.id.value}.mkv").toString()
            recycledFileDao.find(file.id) shouldBe file
            recycledFileDao.findSubtitles(file.id).single().originalPath shouldBe "/movies/Old/A.en.srt"
            fs.getPath("/movies/Old").notExists() shouldBe true
            libraryDao.fetchDirectoryByPath("/movies/Old").shouldBeNull()
            positionOf(user, movie) shouldBe (new.id to 50.minutes)
            mediaLinkDao.all().map { it.filePath }.toSet() shouldBe setOf("/movies/New/A.mkv", "/movies/B/B.mkv")

            // The server was stopped before the importer could store it.
            files.recycleOrFail(request(old, keepsRecord = false, replacedBy = new.id)).id shouldBe file.id
            recycledFileDao.findAll(ContentAccess.All) shouldHaveSize 1

            val restored = files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>().link
            restored.run { listOf(id, metadataId, filePath) } shouldBe listOf(old.id, movie, "/movies/Old/A.mkv")
            fs.getPath("/movies/Old/A.en.srt").exists() shouldBe true
            find("/movies/Old/A.en.srt").shouldNotBeNull().run {
                metadataId shouldBe movie
                releaseDao.find(id)?.origin shouldBe ReleaseOrigin.IMPORTED
            }
            releaseDao.find(old.id).shouldNotBeNull().run { releaseTitle to versionId } shouldBe ("Old release" to null)
            recycledFileDao.find(file.id).shouldBeNull()
            bin().notExists() shouldBe true
        }

        test("subtitles that only fit to the old file go with it when the new one takes its path") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            write("/movies/A.de.srt")
            write("/movies/A.en.srt")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie)
            markImported("/movies/A.de.srt")
            val german = find("/movies/A.de.srt").shouldNotBeNull()
            val request = RecycleRequest(old, listOf(movie), "Title", keepsRecord = true, subtitles = listOf(german))

            val file = files.recycleOrFail(request)
            recycledFileDao.findSubtitles(file.id).single().originalPath shouldBe "/movies/A.de.srt"
            find("/movies/A.de.srt").shouldBeNull()
            find("/movies/A.en.srt").shouldNotBeNull()

            files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>()
            fs.getPath("/movies/A.de.srt").exists() shouldBe true
            find("/movies/A.de.srt")?.metadataId shouldBe movie
        }

        for (keepsRecord in listOf(true, false)) {
            val place = if (keepsRecord) "at the same path" else "at another path"
            test("subtitles that somebody has added or changed stay when their video is replaced $place") {
                val root = addRoot()
                val movie = titles.addMovie("movie", hasFile = false)
                val names = listOf("own", "same", "scanned", "unscanned", "touched").associateWith { "/movies/A/A.$it.srt" }
                write("/movies/A/A.mkv")
                names.values.forEach { write(it, "00:01:02") }
                scanner.scan(root)
                val old = match("/movies/A/A.mkv", movie)
                (names - "own").values.forEach { markImported(it) }
                // Another time in the subtitles doesn't change their size.
                write(names.getValue("scanned"), "00:01:07")
                scanner.scan(root)
                val subtitles = names.values.map { find(it).shouldNotBeNull() }
                write(names.getValue("unscanned"), "00:01:09")
                fs.getPath(names.getValue("touched")).setLastModifiedTime(FileTime.fromMillis(5))

                val file = files.recycleOrFail(RecycleRequest(old, listOf(movie), "Title", keepsRecord, subtitles = subtitles))
                recycledFileDao.findSubtitles(file.id).map { it.originalPath } shouldBe listOf(names.getValue("same"))
                (names - "same").values.all { fs.getPath(it).exists() && find(it) != null } shouldBe true
                fs.getPath(names.getValue("scanned")).readText() shouldBe "00:01:07"
                fs.getPath(names.getValue("unscanned")).readText() shouldBe "00:01:09"
            }
        }

        test("subtitles of other files stay when one of them is replaced") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            listOf("A.mkv", "A.mp4", "A.en.srt").forEach { write("/movies/A/$it") }
            scanner.scan(root)
            val old = match("/movies/A/A.mkv", movie)
            markImported("/movies/A/A.en.srt")
            val file = files.recycleOrFail(request(old, keepsRecord = false))
            recycledFileDao.findSubtitles(file.id).shouldBeEmpty()
            fs.getPath("/movies/A/A.en.srt").exists() shouldBe true
        }

        test("a file with several episodes can be replaced and restored") {
            val root = addRoot("/tv", MediaKind.TV)
            val show = titles.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
            val episodes = listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"))
            write("/tv/Show/S01E01-E02.mkv", "old")
            write("/tv/Show/S01E03.mkv")
            val old = files.register(known("/tv/Show/S01E01-E02.mkv", root, episodes, release = null))
            val file = files.recycleOrFail(request(old, keepsRecord = false, titleIds = episodes))
            file.run { rootMetadataId to metadataIds } shouldBe (show to episodes)

            val link = files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>().link
            link.metadataId shouldBe episodes[0]
            mediaLinkDao.findAdditionalEpisodeIds(link.id) shouldContainExactly episodes.drop(1)
        }

        test("nothing is moved when the file isn't the one that the library knows") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv", "old")
            write("/movies/B.mkv")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie)
            write("/movies/A.mkv", "changed by somebody")

            files
                .recycle(request(old, keepsRecord = true))
                .shouldBeInstanceOf<RecycleResult.Refused>()
                .reason shouldBe RecycleRefusal.CHANGED
            files
                .recycle(request(old.copy(filePath = "/movies/../movies/A.mkv"), keepsRecord = false))
                .shouldBeInstanceOf<RecycleResult.Refused>()
                .reason shouldBe RecycleRefusal.CHANGED
            fs.getPath("/movies/A.mkv").readText() shouldBe "changed by somebody"
            recycledFileDao.findUnfinished().shouldBeEmpty()
            bin().notExists() shouldBe true
        }

        test("a file that another record leads to as well stays, but one that is still seeded is moved") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A/A.mkv")
            fs.getPath("/movies/B").createSymbolicLinkPointingTo(fs.getPath("/movies/A"))
            write("/downloads/C.mkv")
            fs.getPath("/movies/C.mkv").createLinkPointingTo(fs.getPath("/downloads/C.mkv"))
            scanner.scan(root)
            files
                .recycle(request(match("/movies/A/A.mkv", movie), keepsRecord = false))
                .shouldBeInstanceOf<RecycleResult.Refused>()
                .reason shouldBe RecycleRefusal.USED_BY_OTHERS

            files.recycleOrFail(request(match("/movies/C.mkv", movie), keepsRecord = false))
            fs.getPath("/downloads/C.mkv").exists() shouldBe true
        }

        test("a link is moved instead of the file it leads to") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val outside = write("/outside/A.mkv")
            fs.getPath("/movies/A.mkv").createSymbolicLinkPointingTo(outside)
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A.mkv", movie), keepsRecord = false))
            outside.exists() shouldBe true
            files.deleteRecycled(file.id)
            outside.exists() shouldBe true
        }

        test("nothing changes while the disk is disconnected") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A/A.mkv")
            write("/movies/B/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A/A.mkv", movie), keepsRecord = false))
            val other = match("/movies/B/B.mkv", movie)

            fs.getPath("/movies").moveTo(fs.getPath("/elsewhere"))
            fs.getPath("/movies").createDirectories()
            files.isConnected(fs.getPath("/movies/B/B.mkv")) shouldBe false
            files
                .recycle(request(other, keepsRecord = false))
                .shouldBeInstanceOf<RecycleResult.Refused>()
                .reason shouldBe RecycleRefusal.DISCONNECTED
            files.restore(file.id) shouldBe RestoreResult.Disconnected
            files.deleteRecycled(file.id)
            files.finishInterrupted()

            recycledFileDao.find(file.id).shouldNotBeNull()
            find("/movies/B/B.mkv") shouldBe other
            fs.getPath("/movies").listDirectoryEntries().shouldBeEmpty()

            fs.getPath("/movies").deleteExisting()
            files.isConnected(fs.getPath("/movies/B/B.mkv")) shouldBe false
            fs.getPath("/elsewhere").moveTo(fs.getPath("/movies"))
            files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>()
        }

        test("a new library folder is connected, and one outside of the libraries never") {
            addRoot()
            files.isConnected(fs.getPath("/movies/A/A.mkv")) shouldBe true
            files.isConnected(fs.getPath("/other/A.mkv")) shouldBe false
            files.isConnected(fs.getPath("/movies/../other/A.mkv")) shouldBe false
        }

        test("a file on a disk in a library folder is moved to a recycle bin on that disk") {
            mounts += "/movies/usb"
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/usb/Set/A/A.mkv")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/usb/Set/A/A.mkv", movie), keepsRecord = false))
            fs.getPath(file.path).parent shouldBe bin("/movies/usb")
            fs.getPath("/movies/usb/Set").notExists() shouldBe true
            bin().notExists() shouldBe true
            scanner.scan(root)
            mediaLinkDao.all().map { it.filePath } shouldBe listOf("/movies/B.mkv")

            mounts.clear()
            files.isConnected(fs.getPath("/movies/usb/Set/A/A.mkv")) shouldBe false
            files.isConnected(fs.getPath("/movies/B.mkv")) shouldBe true
            files.restore(file.id) shouldBe RestoreResult.Disconnected
            mounts += "/movies/usb"
            files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>()
        }

        test("a new folder on another disk is known as such") {
            mounts += "/movies/usb"
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/usb/A.mkv")
            files.register(known("/movies/usb/A.mkv", root, listOf(movie), release = null))
            libraryDao.fetchDirectoryByPath("/movies/usb")?.isMounted shouldBe true
        }

        test("scans never find files in the recycle bin or unfinished ones") {
            val root = addRoot()
            write("/movies/A.mkv")
            write("/movies/$RECYCLE_BIN/B.mkv")
            write("/movies/Folder/.ANYSTREAM-BIN/C.mkv")
            write("/movies/Folder/${createTemporaryName()}")
            write("/movies/Folder/.anystream-1.mkv")
            write("/movies/Folder/D.mkv.tmp")
            scanner.scan(root)
            scanner.scan(fs.getPath("/movies/$RECYCLE_BIN"))
            scanner.scan(fs.getPath("/movies/$RECYCLE_BIN/B.mkv"))
            mediaLinkDao.all().map { it.filePath } shouldBe listOf("/movies/A.mkv")
            libraryDao.fetchDirectoryByPath("/movies/$RECYCLE_BIN").shouldBeNull()
        }

        test("a file that is gone already loses its record, unless a new one takes it") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            listOf("A", "B", "C").forEach { write("/movies/$it.mkv") }
            scanner.scan(root)
            val first = match("/movies/A.mkv", movie)
            val second = match("/movies/B.mkv", movie)
            listOf("A", "B").forEach { fs.getPath("/movies/$it.mkv").deleteExisting() }

            files.recycle(request(first, keepsRecord = false)) shouldBe RecycleResult.NotFound
            find("/movies/A.mkv").shouldBeNull()
            files.recycle(request(second, keepsRecord = true)) shouldBe RecycleResult.NotFound
            scanner.scan(root)
            find("/movies/B.mkv") shouldBe second
        }

        test("a disc is moved as a whole") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A/VIDEO_TS/VTS_01_0.IFO")
            write("/movies/A/VIDEO_TS/VTS_01_1.VOB")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A/VIDEO_TS", movie), keepsRecord = false))
            fs.getPath("/movies/A").notExists() shouldBe true
            fs.getPath(file.path).listDirectoryEntries() shouldHaveSize 2

            files
                .restore(file.id)
                .shouldBeInstanceOf<RestoreResult.Restored>()
                .link.filePath shouldBe "/movies/A/VIDEO_TS"
            val again = files.recycleOrFail(request(find("/movies/A/VIDEO_TS")!!, keepsRecord = false))
            files.deleteRecycled(again.id)
            fs.getPath(again.path).notExists() shouldBe true
            bin().notExists() shouldBe true
        }

        test("a file is restored to the path of the one that replaced it, with the same record") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val user = titles.addUser("user")
            write("/movies/A.mkv", "old")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie, user)
            val first = files.recycleOrFail(request(old, keepsRecord = true))
            write("/movies/A.mkv", "new")
            val new = files.register(known("/movies/A.mkv", root, listOf(movie)))
            files.restore(first.id) shouldBe RestoreResult.PathTaken
            fs.getPath("/movies/A.mkv").readText() shouldBe "new"

            val second = files.recycleOrFail(request(new, keepsRecord = true))
            scanner.scan(root)
            files
                .restore(first.id)
                .shouldBeInstanceOf<RestoreResult.Restored>()
                .link.id shouldBe old.id
            fs.getPath("/movies/A.mkv").readText() shouldBe "old"
            fs.getPath(second.path).readText() shouldBe "new"
            positionOf(user, movie) shouldBe (old.id to 50.minutes)
        }

        test("a restore that was stopped in between is finished") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv", "old")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A.mkv", movie), keepsRecord = false))
            // It has its old name again, but still the other one.
            fs.getPath("/movies/A.mkv").createLinkPointingTo(fs.getPath(file.path))
            files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>()
            fs.getPath("/movies/A.mkv").readText() shouldBe "old"
            fs.getPath(file.path).notExists() shouldBe true
        }

        test("a file that isn't in the recycle bin anymore can't be restored") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A.mkv", movie), keepsRecord = false))
            fs.getPath(file.path).deleteExisting()
            files.restore(file.id) shouldBe RestoreResult.NotFound
            files.restore(file.id) shouldBe RestoreResult.NotFound
            recycledFileDao.find(file.id).shouldBeNull()
        }

        test("a file whose title was removed is restored like a new one") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A/A.mkv")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A/A.mkv", movie), keepsRecord = false))
            db.execute("DELETE FROM metadata WHERE id = 'movie'")
            val link = files.restore(file.id).shouldBeInstanceOf<RestoreResult.Restored>().link
            link.metadataId.shouldBeNull()
            claimAll(Stage.IDENTIFY) shouldContainExactly listOf(link.id.value)
        }

        test("deleting removes the file, its subtitles and nothing else") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            listOf("A/A.mkv", "A/A.en.srt", "B.mkv", "C.mkv").forEach { write("/movies/$it") }
            scanner.scan(root)
            markImported("/movies/A/A.en.srt")
            val first = files.recycleOrFail(request(match("/movies/A/A.mkv", movie), keepsRecord = false))
            val second = files.recycleOrFail(request(match("/movies/B.mkv", movie), keepsRecord = false))
            bin().listDirectoryEntries() shouldHaveSize 3

            files.deleteRecycled(first.id)
            bin().listDirectoryEntries().map { it.name } shouldBe listOf(fs.getPath(second.path).name)
            recycledFileDao.findSubtitles(first.id).shouldBeEmpty()
            files.deleteRecycled(second.id)
            files.deleteRecycled(second.id)
            bin().notExists() shouldBe true

            // Only what is in a recycle bin is ever deleted.
            val wrong = second.copy(id = RecycledFileId("wrong"), path = "/movies/C.mkv")
            recycledFileDao.insert(wrong)
            files.deleteRecycled(wrong.id)
            fs.getPath("/movies/C.mkv").exists() shouldBe true
        }

        suspend fun planMove(link: MediaLink): RecycledFileRow =
            RecycledFileRow(
                id = RecycledFileId("planned"),
                libraryId = libraryDao.fetchLibraryForDirectory(link.directoryId)!!.id,
                path = bin().resolve("planned.mkv").toString(),
                originalPath = link.filePath!!,
                mediaLinkId = link.id,
                rootMetadataId = link.metadataId,
                metadataIds = listOfNotNull(link.metadataId),
                title = "Title",
                sizeBytes = link.sizeBytes!!,
                plannedAt = ACQUISITION_TIME,
            ).also {
                bin().createDirectories()
                recycledFileDao.insert(it)
            }

        test("a move that was interrupted before it started is done again") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            scanner.scan(root)
            val link = match("/movies/A.mkv", movie)
            planMove(link)
            files.finishInterrupted()
            recycledFileDao.findUnfinished().shouldBeEmpty()
            fs.getPath("/movies/A.mkv").exists() shouldBe true
            files.recycleOrFail(request(link, keepsRecord = true)).id shouldNotBe RecycledFileId("planned")
        }

        listOf(true, false).forEach { isFinishedAtStart ->
            val name = if (isFinishedAtStart) "at the start of the server" else "by the importer"
            test("a move that was interrupted before it was stored is finished $name") {
                val root = addRoot()
                val movie = titles.addMovie("movie", hasFile = false)
                write("/movies/A.mkv")
                write("/movies/B.mkv")
                scanner.scan(root)
                val link = match("/movies/A.mkv", movie)
                val row = planMove(link)
                fs.getPath("/movies/A.mkv").moveTo(fs.getPath(row.path))
                if (isFinishedAtStart) {
                    files.finishInterrupted()
                    recycledFileDao.find(row.id)?.deleteAt shouldBe ACQUISITION_TIME + 7.days
                }
                files.recycleOrFail(request(link, keepsRecord = false)).id shouldBe row.id
                find("/movies/A.mkv").shouldBeNull()
                recycledFileDao.findUnfinished().shouldBeEmpty()
            }
        }

        test("an interrupted move is kept while neither place can be read") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            scanner.scan(root)
            val row = planMove(match("/movies/A.mkv", movie))
            fs.getPath("/movies").deleteRecursively()
            files.finishInterrupted()
            recycledFileDao.find(row.id).shouldNotBeNull()
        }

        test("a file that was restored right before the server stopped gets its title back") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/Some name.mkv")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/Some name.mkv", movie), keepsRecord = false))
            fs.getPath(file.path).moveTo(fs.getPath("/movies/Some name.mkv"))
            files.finishInterrupted()
            find("/movies/Some name.mkv")?.metadataId shouldBe movie
            recycledFileDao.find(file.id).shouldBeNull()
        }

        test("a file that was moved back is recognized by its size when its time isn't known") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A.mkv", movie), keepsRecord = false))
            db.execute("UPDATE recycled_file SET modified_at = NULL")
            fs.getPath(file.path).moveTo(fs.getPath("/movies/A.mkv"))
            files.finishInterrupted()
            find("/movies/A.mkv")?.metadataId shouldBe movie
        }

        test("another file of the same size at the old path doesn't get the title of the recycled one") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv", "old")
            write("/movies/B.mkv")
            scanner.scan(root)
            val file = files.recycleOrFail(request(match("/movies/A.mkv", movie), keepsRecord = false))
            fs.getPath(file.path).deleteExisting()
            write("/movies/A.mkv", "new")

            files.finishInterrupted()
            find("/movies/A.mkv").shouldBeNull()

            files.restore(file.id) shouldBe RestoreResult.NotFound
            fs.getPath("/movies/A.mkv").readText() shouldBe "new"
            recycledFileDao.find(file.id).shouldBeNull()
        }

        test("an imported file is analyzed when the server stopped before the job was stored") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            startImport(movie, ImportStep.PLACED, "/movies/A.mkv")
            write("/movies/A.mkv")
            val link = files.register(known("/movies/A.mkv", root, listOf(movie)))
            files.finishInterrupted()
            claimAll(Stage.ANALYZE) shouldBe listOf(link.id.value)

            db.execute("DELETE FROM job")
            files.finishInterrupted()
            claimAll(Stage.ANALYZE) shouldBe listOf(link.id.value)
        }

        test("a recycle bin that is a link isn't used") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val outside = fs.getPath("/outside").createDirectories()
            write("/movies/A.mkv")
            scanner.scan(root)
            bin().createSymbolicLinkPointingTo(outside)
            files
                .recycle(request(match("/movies/A.mkv", movie), keepsRecord = true))
                .shouldBeInstanceOf<RecycleResult.Refused>()
                .reason shouldBe RecycleRefusal.NOT_WRITABLE
            outside.listDirectoryEntries().shouldBeEmpty()
            fs.getPath("/movies/A.mkv").exists() shouldBe true

            // Its record isn't protected anymore.
            write("/movies/B.mkv")
            fs.getPath("/movies/A.mkv").deleteExisting()
            scanner.scan(root)
            find("/movies/A.mkv").shouldNotBeNull().missingSince.shouldNotBeNull()
        }

        test("downloaded subtitles and the choice of a person survive a replacement and a restore") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            write("/movies/A.mkv")
            scanner.scan(root)
            val id = match("/movies/A.mkv", movie).id
            val subtitles = DownloadedSubtitleDao(db)
            subtitles.insert(id, DownloadedSubtitle("subtitle", "provider", "1", "en", createdAt = ACQUISITION_TIME))
            mediaLinkDao.setChosen(id, 42, isNumberFromName = true)
            val old = find("/movies/A.mkv").shouldNotBeNull()
            write("/movies/B.mkv", "new")
            val new = files.register(known("/movies/B.mkv", root, listOf(movie)))

            val recycled = files.recycleOrFail(request(old, keepsRecord = false, replacedBy = new.id))
            subtitles.find(new.id) shouldHaveSize 1

            val restored = files.restore(recycled.id).shouldBeInstanceOf<RestoreResult.Restored>().link
            find("/movies/A.mkv")?.run { chosenAt to isNumberFromName } shouldBe (42L to true)
            files.recycleOrFail(request(new, keepsRecord = false, replacedBy = restored.id))
            subtitles.find(restored.id) shouldHaveSize 1
        }

        test("a file with another title at the same path gets a record of its own") {
            val root = addRoot()
            val movie = titles.addMovie("movie", hasFile = false)
            val other = titles.addMovie("other", hasFile = false)
            val user = titles.addUser("user")
            write("/movies/A.mkv", "old")
            scanner.scan(root)
            val old = match("/movies/A.mkv", movie, user)
            val recycled = files.recycleOrFail(request(old, keepsRecord = true))
            write("/movies/A.mkv", "new")
            val new = files.register(known("/movies/A.mkv", root, listOf(other)))
            new.run { metadataId shouldBe other }
            (new.id == old.id) shouldBe false
            positionOf(user, other).shouldBeNull()

            files.recycleOrFail(request(new, keepsRecord = true))
            val restored = files.restore(recycled.id).shouldBeInstanceOf<RestoreResult.Restored>().link
            restored.run { id to metadataId } shouldBe (old.id to movie)
        }
    })
