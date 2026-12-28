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
package anystream.service.imports.programs

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSelection
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.hours

/** The rules that are the same for movies and shows, with what differs in the texts. */
private enum class Kind(
    val program: ImportProgram,
    val record: ImportRecordKind,
    val title: String,
    /** What a file is. */
    val item: String,
    val year: Int,
) {
    MOVIE(ImportProgram.RADARR, ImportRecordKind.MOVIE, "movie", "movie", 2000),
    SHOW(ImportProgram.SONARR, ImportRecordKind.SHOW, "show", "episode", 2010),
}

/** A movie or show of the other program. Its file is the one of the first episode. */
private data class Remote(
    val id: Int,
    val isMonitored: Boolean = true,
    val profileId: Int = 1,
    /** Below the folder of the program, unless it starts with a slash. */
    val folder: String = "Title $id",
    val file: String? = null,
    val fileSize: Long = 1_000,
    /** False when the program only says that there is a file. */
    val hasDetails: Boolean = true,
)

private val TALES = season(1, 3)

private class Titles(
    val server: ImportServer,
    val kind: Kind,
) {
    private val isMovie = kind == Kind.MOVIE
    val root: String = if (isMovie) "/media/movies" else "/media/shows"
    private val remoteRoot = if (isMovie) "/movies" else "/tv"
    var folders = listOf(ImportFolder(remoteRoot, root))
    val programName: String = kind.program.label
    val library get() = if (isMovie) server.movies else server.shows

    var remote: List<Remote> = emptyList()
        set(value) {
            field = value
            if (isMovie) server.radarr.movies = value.map { it.toMovie() } else server.sonarr.shows = value.map { it.toShow() }
        }

    var profiles: Map<Int, List<Int>>
        get() = if (isMovie) server.radarr.profiles else server.sonarr.profiles
        set(value) {
            val all = if (isMovie) server.radarr.profiles else server.sonarr.profiles
            all.clear()
            all += value
        }

    val answers get() = if (isMovie) server.radarr.answers else server.sonarr.answers

    private val Remote.path get() = if (folder.startsWith("/")) folder else "$remoteRoot/$folder"

    private fun Remote.toFile() = file?.let { FakeFile(id + 100, "$path/$it", fileSize, isEmbedded = hasDetails) }

    private fun Remote.toMovie() =
        FakeMovie(id, "Title $id", isMonitored = isMonitored, profileId = profileId, path = path, file = toFile())

    private fun Remote.toShow(): FakeShow {
        val show = FakeShow(
            tvdbId = id,
            title = "Title $id",
            episodes = TALES,
            files = listOfNotNull(toFile().takeIf { hasDetails }),
            isMonitored = isMonitored,
            profileId = profileId,
            path = path,
        )
        return if (file == null) show else show.change(1, 1) { it.copy(fileId = id + 100) }
    }

    fun change(
        id: Int,
        change: (Remote) -> Remote,
    ) {
        remote = remote.map { if (it.id == id) change(it) else it }
    }

    suspend fun add(vararg ids: Int) = ids.forEach { if (isMovie) server.addMovie(it) else server.addShow(it, TALES) }

    fun idOf(id: Int): MetadataId = if (isMovie) addedMovie(id) else addedShow(id)

    /** What the file is, and what has the state of it. */
    fun itemOf(id: Int): MetadataId = if (isMovie) addedMovie(id) else addedEpisode(id, 1, 1)

    /** @param path below the folder of the library. */
    suspend fun addFile(
        path: String,
        id: Int,
        size: Long = 1_000,
        root: String = this.root,
    ): MediaLinkId =
        if (isMovie) {
            server.addFile("$root/$path", addedMovie(id), size)
        } else {
            server.addEpisodeFile("$root/$path", addedShow(id), addedEpisode(id, 1, 1), size = size)
        }

    suspend fun preview(): ProgramPreview = server.preview(kind.program, folders).also { it.problem.shouldBeNull() }

    fun find(id: Any): ProgramPreviewItem = server.previewItems().single { it.key == "${kind.title}:$id" }

    suspend fun store(vararg selected: Int): ProgramImportRun =
        server.store(ProgramSelection(selected = selected.mapTo(mutableSetOf()) { "${kind.title}:$it" })).also { it.problem.shouldBeNull() }

    suspend fun import(vararg selected: Int): ProgramImportRun {
        preview()
        return store(*selected)
    }

    suspend fun source() = server.sources.findAll().single()

    suspend fun version(id: Int): WantedVersionRow = if (isMovie) server.versionOf(id) else server.versionOfShow(id)

    private suspend fun records(): List<ImportRecordRow> = server.sources.findRecords(source().id)

    suspend fun record(id: Any): ImportRecordRow? = records().find { it.kind == kind.record && it.remoteKey == "$id" }

    suspend fun fileRecord(id: Int): ImportRecordRow? =
        records().find { it.kind == ImportRecordKind.FILE && it.remoteKey == if (isMovie) "$id" else "$id:1x1" }

    fun hasValues(row: ImportRecordRow): Boolean =
        if (isMovie) {
            row.read<MovieRecord>()?.values != null
        } else {
            row.read<ShowRecord>()?.values !=
                null
        }

    /** By the titles in the list of problems. */
    suspend fun problems(ofFiles: Boolean = false): Map<String, String> =
        server.imports
            .findProblems(source().id)
            .shouldNotBeNull()
            .problems
            .filter { it.kind == if (ofFiles) ImportRecordKind.FILE else kind.record }
            .associate { it.title.removeSuffix(" S01E01") to it.problem }

    suspend fun addOwn(
        id: Int,
        index: Int = 1,
        change: (WantedVersionRow) -> WantedVersionRow = { it },
    ): WantedVersionRow {
        val version = change(createWantedVersion(idOf(id), library.libraryId, index))
        server.wanted.addVersion(server.wanted.find(idOf(id))?.title ?: createWantedTitle(idOf(id)), version)
        return version
    }

    /** Like a scan that has only found out to which version a file belongs. */
    suspend fun bind(
        file: MediaLinkId,
        version: WantedVersionId,
    ) = MediaLinkReleaseRow(file, version, origin = ReleaseOrigin.FILE_NAME).also { server.releases.save(it) }
}

/** What has to be the same whether movies are imported from Radarr or shows from Sonarr. */
class TitleImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        fun testBoth(
            name: String,
            block: suspend Titles.() -> Unit,
        ) = Kind.entries.forEach { kind ->
            test("${kind.title}: $name") {
                ImportServer(db, fs).use { Titles(it.prepare(), kind).block() }
            }
        }

        testBoth("what was taken over stays known while it isn't possible anymore") {
            add(1)
            addFile("Title 1/a.mkv", 1)
            remote = listOf(Remote(1, file = "a.mkv"))
            import()
            val version = version(1)
            val known = record(1).shouldNotBeNull()
            val file = fileRecord(1).shouldNotBeNull()
            profiles = profiles + (2 to listOf(0))
            val problems = mapOf<String, (Remote) -> Remote>(
                "Its folder isn't in a library: /elsewhere/Title 1" to { it.copy(folder = "/elsewhere/Title 1") },
                "$programName doesn't have its quality profile anymore." to { it.copy(profileId = 9) },
                "None of the qualities of its profile are known. Choose another profile for it." to { it.copy(profileId = 2) },
            )
            for ((problem, change) in problems) {
                remote = listOf(change(Remote(1, file = "a.mkv")))
                preview()
                find(1).let { item ->
                    item.group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    item.kind shouldBe kind.record
                    item.title shouldBe "Title 1"
                    item.year shouldBe kind.year
                    item.metadataId shouldBe idOf(1)
                    item.fileName shouldBe "a.mkv".takeIf { kind == Kind.MOVIE }
                    item.problem shouldBe problem
                    item.values.shouldBeEmpty()
                }
                store(1).counts.none { it.kind == kind.record } shouldBe true
                version(1) shouldBe version
                record(1).shouldNotBeNull().let {
                    it.localId shouldBe known.localId
                    it.value shouldBe known.value
                    it.problem shouldBe problem
                }
                fileRecord(1) shouldBe file
                problems() shouldBe mapOf("Title 1" to problem)
                val before = db.dump()
                import(1)
                db.dump() shouldBe before
            }
            remote = listOf(Remote(1, file = "a.mkv"))
            preview()
            find(1).group shouldBe ProgramPreviewGroup.UNCHANGED
            store()
            record(1).shouldNotBeNull().run {
                value shouldBe known.value
                problem.shouldBeNull()
            }
        }

        testBoth("one without an id has a problem, and its record another key") {
            remote = listOf(Remote(0, folder = "Nothing"))
            val key = if (kind == Kind.MOVIE) "id-1000" else "id-2000"
            import()
            preview()
            find(key).problem shouldBe if (kind == Kind.MOVIE) "Radarr has no TMDB id for it." else "Sonarr has no TheTVDB id for it."
            record(key).shouldNotBeNull().run {
                localId.shouldBeNull()
                hasValues(this) shouldBe false
            }
        }

        testBoth("a file is only taken over when nothing speaks against it") {
            add(1, 2, 3, 4, 5, 6, 7)
            val files = (1..5).map { addFile("Title $it/a.mkv", it, size = if (it == 4) 7 else 1_000) }
            db.execute("UPDATE media_link SET missing_since = '2026-01-01T00:00:00Z' WHERE id = ?", files[0].value)
            db.execute("UPDATE media_link SET metadata_id = NULL, root_metadata_id = NULL WHERE id = ?", files[1].value)
            db.execute(
                "UPDATE media_link SET metadata_id = ?, root_metadata_id = ? WHERE id = ?",
                itemOf(5).value,
                idOf(5).value,
                files[2].value,
            )
            remote = (1..7).map { Remote(it, file = "a.mkv", hasDetails = it != 7) }
            if (kind == Kind.MOVIE) answers["moviefile"] = "[]"
            val problems = mapOf(
                "Title 1" to "AnyStream doesn't have its file. Scan the library and import again.",
                "Title 2" to "AnyStream doesn't know yet which ${kind.item} its file is.",
                "Title 3" to "Its file belongs to another ${kind.title} in AnyStream.",
                "Title 4" to "Its file has another size than in $programName. Scan the library and import again.",
                "Title 6" to "AnyStream doesn't have its file. Scan the library and import again.",
                "Title 7" to "$programName doesn't say which file it has.",
            )
            preview()
            for (id in 1..7) {
                val item = find(id)
                item.group shouldBe ProgramPreviewGroup.NEW
                val problem = problems["Title $id"]
                // A movie has only one file, a show lists them.
                when {
                    kind == Kind.SHOW -> item.notes shouldBe listOfNotNull(problem?.let { "S01E01: $it" })
                    id != 7 -> item.problem shouldBe problem
                    else -> item.problem.shouldBeNull()
                }
            }
            store().countOf(ImportRecordKind.FILE) shouldBe 1
            problems(ofFiles = true) shouldBe problems
            files.map { server.releases.find(it) != null } shouldBe listOf(false, false, false, false, true)
            (1..7).map { fileRecord(it).shouldNotBeNull().localId } shouldBe listOf(null, null, null, null, files[4].value, null, null)
        }

        testBoth("one that is in another library there stays in its library") {
            val more = server.libraries.insertLibrary(if (kind == Kind.MOVIE) MediaKind.MOVIE else MediaKind.TV, "More")
            server.libraries.insertDirectory(null, more.id, "/media/more")
            folders = folders + ImportFolder("/more", "/media/more")
            add(1, 2)
            remote = listOf(Remote(1), Remote(2))
            import()
            val versions = listOf(version(1), version(2))
            val file = addFile("Title 2/a.mkv", 2, root = "/media/more")
            remote = listOf(Remote(1, folder = "/more/Title 1"), Remote(2, folder = "/more/Title 2", file = "a.mkv"))
            preview()
            val stays = "$programName has it in another library now. It stays in this one."
            val ofFile = "Its file is in another library than the ${kind.title}."
            find(1).group shouldBe ProgramPreviewGroup.UNCHANGED
            find(1).problem shouldBe stays
            find(2).problem shouldBe if (kind == Kind.MOVIE) ofFile else stays
            store(1, 2)
            listOf(version(1), version(2)) shouldBe versions
            problems(ofFiles = true) shouldBe mapOf("Title 2" to ofFile)
            server.releases.find(file).shouldBeNull()
        }

        testBoth("one that a person has in another library stays there, with its folder") {
            val more = server.libraries.insertLibrary(if (kind == Kind.MOVIE) MediaKind.MOVIE else MediaKind.TV, "More")
            server.libraries.insertDirectory(null, more.id, "/media/more")
            add(1)
            val own = addOwn(1) { it.copy(libraryId = more.id, folder = "Mine") }
            remote = listOf(Remote(1))
            preview()
            // It's the only one there, but not in the folder of the program.
            find(1).problem.shouldBeNull()
            store()
            val versions = server.wanted
                .find(idOf(1))
                .shouldNotBeNull()
                .versions
            versions.size shouldBe 2
            versions.single { it.id == own.id } shouldBe own
            versions.single { it.id != own.id }.managedBy shouldBe source().id
        }

        testBoth("a file that a person has given to another version stays there") {
            add(1)
            remote = listOf(Remote(1))
            import()
            val first = version(1)
            val second = addOwn(1, index = 2)
            val bound = bind(addFile("Title 1/a.mkv", 1), second.id)
            change(1) { it.copy(file = "a.mkv") }
            import()
            problems(ofFiles = true) shouldBe mapOf("Title 1" to "Its file belongs to another version of the ${kind.title} in AnyStream.")
            server.releases.find(bound.mediaLinkId) shouldBe bound

            // Without that version, it's free again.
            server.wanted.saveVersions(idOf(1), listOf(first))
            import()
            problems(ofFiles = true) shouldBe emptyMap()
            server.releases.find(bound.mediaLinkId)?.versionId shouldBe first.id
        }

        testBoth("the file that a person has chosen isn't joined by another one") {
            add(1)
            remote = listOf(Remote(1))
            import()
            val chosen = bind(addFile("Title 1/a.mkv", 1), version(1).id)
            val other = addFile("Title 1/b.mkv", 1)
            server.items.update(version(1).id, itemOf(1)) { it.copy(keepsFile = true) }
            change(1) { it.copy(file = "b.mkv") }
            import()
            problems(ofFiles = true) shouldBe
                mapOf("Title 1" to "Another file was chosen for ${if (kind == Kind.MOVIE) "the movie" else "it"} in AnyStream.")
            server.releases.find(other).shouldBeNull()
            server.releases.find(chosen.mediaLinkId) shouldBe chosen

            // What is known about the chosen one can still be taken over.
            change(1) { it.copy(file = "a.mkv") }
            import()
            problems(ofFiles = true) shouldBe emptyMap()
            server.releases.find(chosen.mediaLinkId)?.run {
                versionId shouldBe chosen.versionId
                origin shouldNotBe chosen.origin
            }
        }

        testBoth("of several versions, only one that is certain is taken over") {
            add(1, 2, 3)
            for (id in 1..3) (1..2).forEach { index -> addOwn(id, index) }
            // Its file says which.
            bind(addFile("Title 2/a.mkv", 2), WantedVersionId("${idOf(2)}-version2"))
            // Its folder does.
            server.wanted.saveVersions(
                idOf(3),
                (1..2).map { index ->
                    createWantedVersion(idOf(3), library.libraryId, index).copy(folder = if (index == 2) "Title 3" else "Other")
                },
            )
            remote = listOf(Remote(1), Remote(2, file = "a.mkv"), Remote(3))
            preview()
            val unclear = "It has several versions in AnyStream, and it isn't clear which one is in $programName's folder."
            find(1).group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
            find(1).problem shouldBe unclear
            store(1)
            problems() shouldBe mapOf("Title 1" to unclear)
            server.sources.findManaged(source().id).map { "${it.id}" } shouldBe
                listOf(2, 3).map { "${idOf(it)}-version2" }
        }

        testBoth("one that has changed here since the preview is skipped, and what was taken over stays known") {
            add(1, 2, 3)
            remote = listOf(Remote(1), Remote(3))
            import()
            val known = record(1).shouldNotBeNull()
            change(1) { it.copy(folder = "New") }
            change(3) { it.copy(folder = "New 3") }
            remote = remote + Remote(2)
            preview()
            server.wanted.saveVersions(idOf(1), listOf(version(1).copy(folder = "Here")))
            val own = addOwn(2)
            store().run {
                skippedCount shouldBe 2
                countOf(kind.record) shouldBe 1
            }
            version(1).folder shouldBe "Here"
            version(2) shouldBe own
            version(3).folder shouldBe "New 3"
            val problem = "It was changed in AnyStream since the preview. Import it again."
            problems() shouldBe mapOf("Title 1" to problem, "Title 2" to problem)
            record(1).shouldNotBeNull().run {
                localId shouldBe known.localId
                value shouldBe known.value
            }
            record(2).shouldNotBeNull().run {
                localId.shouldBeNull()
                hasValues(this) shouldBe false
            }
        }

        testBoth("a version or folder that is gone since the preview is skipped") {
            add(1, 2)
            remote = listOf(Remote(1), Remote(2))
            import()
            change(1) { it.copy(isMonitored = false) }
            server.libraries.insertDirectory(null, library.libraryId, "/media/large").also { large ->
                folders = folders + ImportFolder("/large", "/media/large")
                change(2) { it.copy(folder = "/large/Title 2") }
                preview()
                find(2).group shouldBe ProgramPreviewGroup.CHANGED
                db.execute("DELETE FROM directory WHERE id = ?", large.id.value)
            }
            server.wanted.delete(idOf(1))
            store().skippedCount shouldBe 2
            server.wanted.find(idOf(1)).shouldBeNull()
            version(2).run {
                directoryId shouldBe library.id
                folder shouldBe "Title 2"
            }
        }

        testBoth("one whose profile is gone since the preview is skipped") {
            add(1, 2)
            remote = listOf(Remote(1), Remote(2, profileId = 2))
            profiles = profiles + (2 to listOf(3))
            import()
            val profile = version(2).qualityProfileId
            server.wanted.delete(idOf(2))
            preview()
            server.profiles.delete(profile) shouldBe true
            store(2).skippedCount shouldBe 1
            server.wanted.find(idOf(2)).shouldBeNull()
            problems() shouldBe mapOf("Title 2" to CHANGED_HERE)
            version(1).isMonitored shouldBe true
        }

        testBoth("the time of monitoring only changes when it's turned on") {
            add(1, 2, 3)
            remote = listOf(Remote(1, isMonitored = false, file = "a.mkv"), Remote(2), Remote(3))
            import()
            val start = server.clock.now()
            version(1).run {
                isMonitored shouldBe false
                monitoredAt.shouldBeNull()
                createdAt shouldBe start
            }
            version(2).monitoredAt shouldBe start
            server.clock.advance(1.hours)
            change(1) { it.copy(isMonitored = true) }
            change(2) { it.copy(folder = "New") }
            change(3) { it.copy(isMonitored = false) }
            import()
            version(1).monitoredAt shouldBe start + 1.hours
            version(2).run {
                folder shouldBe "New"
                monitoredAt shouldBe start
            }
            version(3).run {
                isMonitored shouldBe false
                monitoredAt shouldBe start
            }
            (1..3).map { version(it).managedBy }.toSet() shouldBe setOf(source().id)
        }

        testBoth("after switching over, the program only takes care of what is added from it again") {
            add(1, 2)
            remote = listOf(Remote(1), Remote(2))
            import()
            server.handover.handOver(source().id, HandOverBody(isTurnedOff = true)) shouldBe true
            server.clock.advance(1.hours)
            change(1) { it.copy(folder = "New") }
            import(1)
            version(1).run {
                folder shouldBe "New"
                managedBy.shouldBeNull()
            }
            source().handedOverAt.shouldNotBeNull()

            // Another version than the one that was taken over.
            server.wanted.delete(idOf(2))
            val own = addOwn(2, index = 2)
            preview()
            find(2).group shouldBe ProgramPreviewGroup.REMOVED_HERE
            store()
            version(2) shouldBe own
            import(2)
            version(2) shouldBe own.copy(managedBy = source().id)
            version(1).managedBy.shouldBeNull()
            source().handedOverAt.shouldBeNull()
        }

        testBoth("a profile that a person has deleted is no change there") {
            add(1, 2)
            remote = listOf(Remote(1), Remote(2, profileId = 2))
            profiles = profiles + (2 to listOf(3))
            import()
            val taken = version(1).qualityProfileId
            val other = version(2).qualityProfileId
            server.wanted.saveVersions(idOf(1), listOf(version(1).copy(qualityProfileId = other)))
            server.profiles.delete(taken) shouldBe true
            val known = record(1)
            preview()
            find(1).group shouldBe ProgramPreviewGroup.UNCHANGED
            store(1)
            version(1).qualityProfileId shouldBe other
            record(1) shouldBe known
        }

        testBoth("nothing is known of one anymore that is gone there and isn't monitored anymore") {
            (1..12).forEach { add(it) }
            addFile("Title 2/a.mkv", 2)
            remote = (1..12).map { Remote(it, file = "a.mkv".takeIf { _ -> it == 2 }) }
            import()
            remote = remote.filter { it.id != 2 }
            preview()
            val expected = kind
            find(2).run {
                group shouldBe ProgramPreviewGroup.REMOVED_THERE
                kind shouldBe expected.record
                title shouldBe "Title 2"
                year shouldBe expected.year
                metadataId shouldBe idOf(2)
                values.map { Triple(it.name, it.value, it.present) } shouldBe listOf(Triple("Monitored", "No", "Yes"))
                problem.shouldBeNull()
            }
            store()
            record(2).shouldNotBeNull()
            fileRecord(2).shouldNotBeNull()
            import(2).countOf(kind.record) shouldBe 1
            version(2).run {
                isMonitored shouldBe false
                managedBy.shouldBeNull()
            }
            record(2).shouldBeNull()
            fileRecord(2).shouldBeNull()
        }

        testBoth("the problems of what is gone there are forgotten, also without selecting anything") {
            add(1, 2, 3)
            remote = listOf(Remote(1), Remote(2, folder = "/elsewhere/a"), Remote(3, folder = "/elsewhere/b"))
            import()
            problems().keys shouldBe setOf("Title 2", "Title 3")
            // One is deleted there, and nobody wants the other one anymore.
            remote = listOf(Remote(1), Remote(3, folder = "/elsewhere/b", isMonitored = false))
            preview().ignoredCount shouldBe 1
            store()
            problems() shouldBe emptyMap()
            record(1).shouldNotBeNull()
        }

        testBoth("what isn't selected is only remembered when there is nothing to decide") {
            add(1, 2)
            remote = listOf(Remote(1), Remote(2, folder = "/elsewhere/a"))
            preview()
            server.store(ProgramSelection(deselected = setOf("${kind.title}:1")))
            record(1).shouldBeNull()
            record(2).shouldNotBeNull()
            server.wanted.find(idOf(1)).shouldBeNull()
        }

        testBoth("the preview tells what isn't imported") {
            answers["releaseprofile"] = """[{"id": 1, "enabled": true}]"""
            remote = listOf(Remote(1, isMonitored = false))
            preview().run {
                ignoredCount shouldBe 1
                warnings shouldBe listOf("$programName uses release profiles. They aren't imported.")
                others.map { it.kind } shouldContain ImportRecordKind.SITE
            }
            store()
            val chosen = folders
            source().run {
                name shouldBe if (kind == Kind.MOVIE) "Movies" else "Shows"
                program shouldBe kind.program
                folders shouldBe chosen
            }
        }
    })
