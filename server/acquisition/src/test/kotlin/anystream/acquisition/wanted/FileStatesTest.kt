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
package anystream.acquisition.wanted

import anystream.acquisition.importing.ImportFixture
import anystream.acquisition.importing.TitleLocks
import anystream.db.DeletedTitleDao
import anystream.db.ImportSourceDao
import anystream.db.MediaRequestDao
import anystream.db.MonitoringChoiceDao
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.replaceReleaseDates
import anystream.db.replaceTitleSearch
import anystream.library.observability.NotificationBus
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.ReleaseDateType
import anystream.models.ReleaseOrigin
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedFileState.BELOW_TARGET
import anystream.models.WantedFileState.COMPLETE
import anystream.models.WantedFileState.GONE
import anystream.models.WantedFileState.NONE
import anystream.models.WantedFileState.UNCLEAR
import anystream.models.WantedFileState.UNKNOWN_SOURCE
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import org.jooq.DSLContext
import java.nio.file.FileSystem
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** @property newStates by [Place], for an item that isn't there yet and whose file isn't seen. */
private enum class Kind(
    val titleId: String,
    val itemId: String,
    val folder: String,
    val otherFolder: String,
    val release: String,
    val unknownRelease: String,
    val newStates: List<WantedFileState>,
) {
    MOVIE(
        titleId = "movie",
        itemId = "movie",
        folder = "/movies",
        otherFolder = "/tv",
        release = "Quiet.River.2024",
        unknownRelease = "Quiet River (2024) 720p",
        // Whoever adds a movie wants it, also when it was deleted before.
        newStates = listOf(NONE, NONE, NONE, UNCLEAR, NONE, UNCLEAR),
    ),
    EPISODE(
        titleId = "show",
        itemId = "e1",
        folder = "/tv",
        otherFolder = "/movies",
        release = "Dark.Harbor.S01E01",
        unknownRelease = "Dark Harbor S01E01 720p",
        // A show is added with all episodes, also those that were deleted long ago.
        newStates = listOf(NONE, NONE, GONE, UNCLEAR, GONE, UNCLEAR),
    ),
}

/** Why no file is seen. */
private enum class Place(
    val hasRecord: Boolean,
    val isLibraryAway: Boolean,
    val isFileAway: Boolean,
) {
    FORGOTTEN(false, false, false),
    FORGOTTEN_LIBRARY_AWAY(false, true, false),
    DELETED(true, false, false),
    FILE_AWAY(true, false, true),
    LIBRARY_AWAY(true, true, false),
    BOTH_AWAY(true, true, true),
}

/** By [Place], for an item that is there already and whose file isn't seen. The same for movies and episodes. */
private val STATES_WITHOUT_FILE = mapOf(
    NONE to listOf(NONE, NONE, NONE, NONE, NONE, NONE),
    BELOW_TARGET to listOf(GONE, BELOW_TARGET, GONE, BELOW_TARGET, BELOW_TARGET, BELOW_TARGET),
    COMPLETE to listOf(GONE, COMPLETE, GONE, COMPLETE, COMPLETE, COMPLETE),
    UNKNOWN_SOURCE to listOf(GONE, UNKNOWN_SOURCE, GONE, UNKNOWN_SOURCE, UNKNOWN_SOURCE, UNKNOWN_SOURCE),
    UNCLEAR to listOf(GONE, UNCLEAR, GONE, UNCLEAR, UNCLEAR, UNCLEAR),
    GONE to listOf(GONE, GONE, GONE, GONE, GONE, GONE),
)

/** @property chosenState when a person has chosen the file, which is never replaced then. */
private enum class Seen(
    val state: WantedFileState,
    val chosenState: WantedFileState = state,
    val isImported: Boolean = true,
) {
    LOWER(BELOW_TARGET),
    LOWER_FROM_ELSEWHERE(BELOW_TARGET, isImported = false),
    BEST(COMPLETE),
    UNKNOWN(UNKNOWN_SOURCE),
    TWO_WITHOUT_VERSION(UNCLEAR),
    SECOND_WITHOUT_VERSION(UNCLEAR, chosenState = BELOW_TARGET),
}

/** What a version or its item can be, so that nothing is searched. */
private enum class Obstacle { NOT_MONITORED, ITEM_NOT_MONITORED, MANAGED }

private class FileStateFixture(
    private val db: DSLContext,
    private val fs: FileSystem,
    val kind: Kind,
) {
    val files = ImportFixture(db, fs)
    val now get() = files.clock.now()
    private val id = MetadataId(kind.itemId)
    private val titleId = MetadataId(kind.titleId)
    private var user: UserId? = null
    lateinit var version: WantedVersionRow
        private set
    private lateinit var missing: WantedItemRow
    private val wantedItems = WantedItems(
        wantedDao = files.wanted,
        itemDao = files.wantedItems,
        dateDao = TitleReleaseDateDao(db),
        searchDao = TitleSearchDao(db),
        metadataDao = files.metadata,
        profileDao = QualityProfileDao(db),
        releaseDao = files.releases,
        mediaLinkDao = files.links,
        libraryDao = files.libraries,
        requestDao = MediaRequestDao(db),
        deletedTitles = DeletedTitles(DeletedTitleDao(db), files.libraries, files.library, fs),
        seasonGroups = SeasonGroups(SeasonGroupDao(db), files.wanted),
        library = files.library,
        states = files.states,
        bus = NotificationBus(),
        titleLocks = TitleLocks(),
        fs = fs,
        clock = files.clock,
    )

    suspend fun prepare(obstacle: Obstacle? = null): FileStateFixture {
        files.prepare()
        user = files.users.addUser("user")
        val source = createImportSource()
        ImportSourceDao(db).save(source)
        version = files.addVersion(kind.titleId) {
            when (obstacle) {
                Obstacle.NOT_MONITORED -> it.copy(isMonitored = false, monitoredAt = null)
                Obstacle.MANAGED -> it.copy(managedBy = source.id)
                Obstacle.ITEM_NOT_MONITORED, null -> it
            }
        }
        if (kind == Kind.MOVIE) {
            db.replaceReleaseDates(titleId, listOf(TitleReleaseDateRow(titleId, ReleaseDateType.DIGITAL, "", LocalDate(2024, 8, 1))))
            db.replaceTitleSearch(TitleSearchInfoRow(titleId, datesLoadedAt = now), emptyList())
        } else {
            val rule = if (obstacle == Obstacle.ITEM_NOT_MONITORED) MonitoringRule.NONE else MonitoringRule.ALL
            val title = files.wanted
                .find(titleId)
                .shouldNotBeNull()
                .title
            files.wanted.update(title.copy(rule = rule))
        }
        wantedItems.refresh(listOf(titleId))
        if (kind == Kind.MOVIE && obstacle == Obstacle.ITEM_NOT_MONITORED) {
            files.wantedItems.update(version.id, id) { it.copy(isMonitored = false, nextSearchAt = null) }
        }
        missing = item().copy(suggestsBecause = null, nextSearchAt = null)
        return this
    }

    private suspend fun item(): WantedItemRow = files.wantedItems.find(version.id, id).shouldNotBeNull()

    private suspend fun addFile(
        name: String,
        isBound: Boolean = true,
        isImported: Boolean = true,
        folder: String = kind.folder,
        index: Int = 1,
    ): MediaLink {
        val release = files.releaseOf(version.id.takeIf { isBound }, name).copy(
            importedAt = now.takeIf { isImported },
            origin = if (isImported) ReleaseOrigin.IMPORTED else ReleaseOrigin.FILE_NAME,
        )
        return files.addPresent("$folder/Title/file$index.mkv", listOf(id), release = release)
    }

    suspend fun show(seen: Seen) {
        clear()
        val low = "${kind.release}.720p.WEB-DL.x264-GROUP"
        when (seen) {
            Seen.LOWER, Seen.LOWER_FROM_ELSEWHERE -> {
                addFile(low, isImported = seen.isImported)
            }

            Seen.BEST -> {
                addFile("${kind.release}.1080p.WEB-DL.x264-GROUP")
            }

            Seen.UNKNOWN -> {
                addFile(kind.unknownRelease)
            }

            Seen.TWO_WITHOUT_VERSION, Seen.SECOND_WITHOUT_VERSION -> {
                addFile(low, isBound = seen == Seen.SECOND_WITHOUT_VERSION)
                addFile(low, isBound = false, index = 2)
            }
        }
    }

    suspend fun hide(place: Place) {
        clear()
        if (place.hasRecord) addMissing(kind.folder, place.isFileAway)
        val directory = if (kind == Kind.MOVIE) files.movies else files.shows
        if (place.isLibraryAway) files.library.disconnected.add(fs.getPath(directory.filePath))
    }

    suspend fun addMissing(
        folder: String,
        isAway: Boolean,
    ) {
        val link = addFile("${kind.release}.720p.WEB-DL.x264-GROUP", folder = folder)
        db.execute("UPDATE media_link SET missing_since = ? WHERE id = ?", "$now", link.id.value)
        if (isAway) files.library.disconnected.add(fs.getPath(checkNotNull(link.filePath)))
    }

    fun clear() {
        db.execute("DELETE FROM media_link_release")
        db.execute("DELETE FROM media_link")
        files.library.disconnected.clear()
    }

    /** The first item with its present files. */
    suspend fun checkNew(): WantedItemRow {
        db.execute("DELETE FROM wanted_item")
        return check()
    }

    suspend fun checkAgain(change: (WantedItemRow) -> WantedItemRow): WantedItemRow {
        files.wantedItems.save(listOf(change(missing)))
        return check()
    }

    /** As it's stored, which has to be what was shown before. */
    private suspend fun check(): WantedItemRow {
        val title = files.wanted.find(titleId).shouldNotBeNull()
        val shown = wantedItems.preview(listOf(title))[WantedKey(version.id, id)]
        wantedItems.refresh(listOf(titleId))
        return item().also { it shouldBe shown }
    }

    /** All that can be known about an item, whatever its file was. */
    suspend fun forEachItem(action: suspend (old: WantedFileState, keepsFile: Boolean, isRequested: Boolean, planned: Instant?) -> Unit) {
        for (old in WantedFileState.entries) {
            for (keepsFile in listOf(false, true)) {
                for (isRequested in listOf(false, true)) {
                    for (planned in listOf(null, now + 1.hours)) {
                        withClue("$kind was $old, chosen: $keepsFile, requested: $isRequested, planned: $planned") {
                            action(old, keepsFile, isRequested, planned)
                        }
                    }
                }
            }
        }
    }

    suspend fun checkItem(
        old: WantedFileState,
        keepsFile: Boolean,
        isRequested: Boolean,
        planned: Instant?,
        state: WantedFileState,
        firstSearch: Instant?,
    ) {
        val requestedAt = (now - 1.hours).takeIf { isRequested }
        val requestedBy = user?.takeIf { isRequested }
        val item = checkAgain {
            it.copy(
                fileState = old,
                keepsFile = keepsFile,
                searchRequestedAt = requestedAt,
                searchRequestedBy = requestedBy,
                nextSearchAt = planned,
            )
        }
        // A time that was chosen counts as long as everything else is the same.
        val search = if (firstSearch != null && old == state && planned != null) planned else firstSearch
        item shouldBe missing.copy(
            fileState = state,
            keepsFile = keepsFile,
            searchRequestedAt = requestedAt.takeIf { state != GONE },
            searchRequestedBy = requestedBy.takeIf { state != GONE },
            nextSearchAt = search.takeUnless { keepsFile },
        )
    }
}

/** What becomes of an item with each file, for movies and episodes. It decides whether something that a person has deleted is downloaded again. */
class FileStatesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        for (kind in Kind.entries) {
            test("without a file, only what was never there is searched: $kind") {
                FileStateFixture(db, fs, kind).prepare().run {
                    assertSoftly {
                        for (place in Place.entries) {
                            withClue(place) {
                                hide(place)
                                checkNew().run {
                                    fileState shouldBe kind.newStates[place.ordinal]
                                    nextSearchAt shouldBe version.monitoredAt.takeIf { fileState == NONE }
                                    keepsFile shouldBe false
                                }
                                forEachItem { old, keepsFile, isRequested, planned ->
                                    val state = STATES_WITHOUT_FILE.getValue(old)[place.ordinal]
                                    val firstSearch = when (state) {
                                        NONE -> version.monitoredAt

                                        // When the server had imported a file isn't known without it.
                                        else -> null
                                    }
                                    checkItem(old, keepsFile, isRequested, planned, state, firstSearch)
                                }
                            }
                        }
                    }
                }
            }

            test("a file that is seen decides alone, and only an imported one is replaced: $kind") {
                FileStateFixture(db, fs, kind).prepare().run {
                    assertSoftly {
                        for (seen in Seen.entries) {
                            withClue(seen) {
                                show(seen)
                                val firstSearch = (now + 30.days).takeIf { seen == Seen.LOWER }
                                checkNew().run {
                                    fileState shouldBe seen.state
                                    nextSearchAt shouldBe firstSearch
                                }
                                forEachItem { old, keepsFile, isRequested, planned ->
                                    val state = if (keepsFile) seen.chosenState else seen.state
                                    checkItem(old, keepsFile, isRequested, planned, state, firstSearch)
                                }
                            }
                        }
                    }
                }
            }

            for (obstacle in Obstacle.entries) {
                test("the state is the same when nothing is searched because of $obstacle: $kind") {
                    FileStateFixture(db, fs, kind).prepare(obstacle).run {
                        assertSoftly {
                            for (place in Place.entries) {
                                hide(place)
                                withClue(place) {
                                    forEachItem { old, keepsFile, isRequested, planned ->
                                        val state = STATES_WITHOUT_FILE.getValue(old)[place.ordinal]
                                        checkItem(old, keepsFile, isRequested, planned, state, firstSearch = null)
                                    }
                                }
                            }
                            show(Seen.LOWER)
                            forEachItem { old, keepsFile, isRequested, planned ->
                                checkItem(old, keepsFile, isRequested, planned, BELOW_TARGET, firstSearch = null)
                            }
                        }
                    }
                }
            }
        }

        for ((kind, state) in listOf(Kind.MOVIE to COMPLETE, Kind.EPISODE to GONE)) {
            test("a deleted file in another library, whose disk is away, only holds back movies: $kind") {
                FileStateFixture(db, fs, kind).prepare().run {
                    clear()
                    addMissing(kind.otherFolder, isAway = true)
                    checkNew().fileState shouldBe NONE
                    checkAgain { it.copy(fileState = COMPLETE) }.fileState shouldBe state
                }
            }
        }
    })
