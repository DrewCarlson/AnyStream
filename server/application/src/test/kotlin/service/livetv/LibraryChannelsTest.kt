/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.UserSession
import anystream.db.CollectionDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.PlaylistDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_REFILL
import anystream.db.tables.references.USER
import anystream.models.ContentAccess
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.ChannelBlock
import anystream.models.api.ChannelCatalog
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelTemplate
import anystream.models.api.TvPreference
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class LibraryChannelsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fixtures by bindForTest({ TestLibrary(db) })
        val store by bindForTest({ ChannelStore(db, HttpClient(MockEngine { respond("", HttpStatusCode.ServiceUnavailable) })) })
        val channels by bindForTest({ LibraryChannels(store, ChannelLibrary(db, collectionQueries(db))) })

        suspend fun addAdmin(name: String): UserSession {
            val permissions = setOf(Permission.Global)
            return UserSession(fixtures.addUser(name, permissions), permissions)
        }

        fun allowFiles() {
            db.update(MEDIA_LINK).set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.READY.name).execute()
        }

        suspend fun addShow(
            episodes: Int,
            hasFile: Boolean = true,
        ) {
            fixtures.addShow("Show", mapOf(1 to episodes), hasFile = { _, _ -> hasFile }, minAge = 6)
            db
                .update(METADATA)
                .set(METADATA.RUNTIME, 20.minutes)
                .where(METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
                .execute()
            allowFiles()
        }

        fun now() = Clock.System.now().toEpochMilliseconds()

        suspend fun slots(channel: ChannelDefinition) = store.slots(setOf(channel.id), 0)[channel.id].orEmpty()

        fun List<Slot>.shouldNotOverlap() {
            zipWithNext().all { (left, right) -> left.end == right.start } shouldBe true
        }

        test("an edit keeps what is on and where every show is, and a new name changes no airing") {
            val owner = addAdmin("owner")
            addShow(5)
            fixtures.addMovie("Movie")
            allowFiles()
            val saved = channels.save(owner.userId, ChannelDefinition(name = "TV", include = listOf("Show")))
            val before = slots(saved)
            before.take(3).map { it.item } shouldBe listOf("Show-s1e1", "Show-s1e2", "Show-s1e3")

            val renamed = channels.save(owner.userId, saved.copy(name = "New", number = "7", shared = true))
            renamed.revision shouldBe 2
            slots(saved) shouldBe before

            channels.save(owner.userId, renamed.copy(include = listOf("Show", "Movie")))
            val after = slots(saved)
            after.first() shouldBe before.first()
            after[1].item shouldBe "Show-s1e2"
            after.any { it.item == "Movie" } shouldBe true
            after.shouldNotOverlap()
        }

        /** A daily block that starts in so many minutes. */
        fun block(
            wait: Int,
            minutes: Int,
            vararg titles: String,
        ) = ChannelBlock(((now() / MINUTE + wait) % 1440).toInt(), minutes = minutes, titles = titles.toList())

        test("a block goes on with its shows after its titles were changed twice during a program") {
            val owner = addAdmin("owner")
            addShow(5)
            fixtures.addMovie("Movie")
            allowFiles()
            val definition = ChannelDefinition(name = "TV", continuous = false, blocks = listOf(block(1380, 1440, "Show")))
            val saved = channels.save(owner.userId, definition)
            val first = slots(saved).first()
            first.item shouldBe "Show-s1e1"

            val edited = channels.save(owner.userId, saved.copy(blocks = listOf(block(1380, 1440, "Show", "Movie"))))
            slots(saved).take(2).map { it.item } shouldBe listOf("Show-s1e1", "Show-s1e2")
            channels.save(owner.userId, edited.copy(blocks = definition.blocks))
            channels.extend(now() + DAY / 2)
            val slots = slots(saved)
            slots.first() shouldBe first
            slots.shouldNotOverlap()
            val numbers = slots.mapNotNull { it.item?.substringAfterLast('e')?.toInt() }
            numbers.zipWithNext().all { (left, right) -> right == left % 5 + 1 } shouldBe true
        }

        test("a break that is on doesn't replace the programs after it") {
            val owner = addAdmin("owner")
            addShow(3)
            val definition = ChannelDefinition(name = "TV", continuous = false, blocks = listOf(block(60, 20, "Show")))
            val saved = channels.save(owner.userId, definition)
            val later = now() + 7 * 60 * MINUTE
            val announced = slots(saved).filter { it.file != null && it.start < later + 2 * DAY }
            announced.size shouldBe 3
            channels.extend(later)
            slots(saved).shouldNotOverlap()
            slots(saved).containsAll(announced) shouldBe true
        }

        test("the schedule goes on after days without the server") {
            val owner = addAdmin("owner")
            addShow(7)
            val saved = channels.save(owner.userId, ChannelDefinition(name = "TV", include = listOf("Show")))
            for (days in listOf(3, 30)) {
                val later = now() + days * DAY
                val current = slots(saved).find { later >= it.start && later < it.end }
                channels.extend(later)
                val slots = slots(saved)
                slots.shouldNotOverlap()
                (slots.last().end >= later + 7 * DAY) shouldBe true
                if (current != null) (current in slots) shouldBe true
                val (channel) = channels.channels(TvViewer(owner, ContentAccess.All), later)
                channels.tune(TvViewer(owner, ContentAccess.All), channel, later, later).isPlayable shouldBe true
                val numbers = slots.map { checkNotNull(it.item).substringAfterLast('e').toInt() }
                numbers.zipWithNext().all { (left, right) -> right == left % 7 + 1 } shouldBe true
            }
        }

        test("a logo that arrives later is shown without another change") {
            val owner = addAdmin("owner")
            addShow(3)
            val template = ChannelTemplate("network-49", "HBO", networks = setOf(49), initials = "HBO")
            val definition = ChannelDefinition(name = "HBO", logo = "HBO", template = template, include = listOf("Show"))
            val saved = channels.save(owner.userId, definition)
            val catalog = ChannelCatalog(1, listOf(template.copy(name = "HBO Max", revision = 2, logoPath = "/hbo.png")))
            val client = HttpClient(MockEngine { respond(Json.encodeToString(catalog)) })
            val updated = LibraryChannels(ChannelStore(db, client), ChannelLibrary(db, collectionQueries(db)))
            updated.extend()
            updated.channels(TvViewer(owner, ContentAccess.All), now()).single().logoPath shouldBe "/hbo.png"
            store.stations().single().config shouldBe saved.copy(template = template.copy(logoPath = "/hbo.png"))
        }

        test("files that are gone for a while don't empty the schedule") {
            val owner = addAdmin("owner")
            addShow(3)
            val saved = channels.save(owner.userId, ChannelDefinition(name = "TV", include = listOf("Show")))
            val before = slots(saved)
            val later = now() + 5 * DAY
            db.update(MEDIA_LINK).set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name).execute()
            channels.extend(later)
            slots(saved) shouldBe before

            val viewer = TvViewer(owner, ContentAccess.All)
            val end = before.last().end + MINUTE
            val playback = channels.tune(viewer, channels.channels(viewer, end).single(), end, end)
            playback.file shouldBe null
            playback.airing.title shouldBe "Off air"
            (playback.airing.end > end) shouldBe true

            allowFiles()
            channels.extend(later)
            (slots(saved).last().end >= later + 7 * DAY) shouldBe true
        }

        test("viewers get the version that they can open") {
            val owner = addAdmin("owner")
            val child = UserSession(fixtures.addUser("child"), setOf(Permission.ViewCollection))
            val movie = fixtures.addMovie("Movie", hasFile = false)
            val planned = fixtures.addFile(movie)
            val directory = fixtures.addDirectory(MediaKind.MOVIE)
            val other = fixtures.addFile(movie, directory = directory)
            allowFiles()
            val definition = ChannelDefinition(name = "TV", include = listOf("file:$planned", "Movie"), shared = true)
            channels.save(owner.userId, definition)

            suspend fun tune(viewer: TvViewer): MediaLinkId? {
                val now = now()
                val channel = channels.channels(viewer, now).single()
                val airing = channels
                    .guide(viewer, listOf(channel), now, now + 1, now)
                    .single()
                    .programs
                    .single()
                airing.title shouldBe "Movie"
                return channels.tune(viewer, channel, now, now).file
            }
            tune(TvViewer(owner, ContentAccess.All)) shouldBe planned
            val limited = TvViewer(child, ContentAccess(libraryIds = setOf(checkNotNull(directory.libraryId))))
            tune(limited) shouldBe other

            // A replaced file.
            MediaLinkDao(db).setLifecycleState(planned, LifecycleState.NEW)
            tune(TvViewer(owner, ContentAccess.All)) shouldBe other
            channels.channels(TvViewer(child, ContentAccess(maxAge = 6)), now()) shouldBe emptyList()
        }

        test("a file with several episodes is named after all of them") {
            val owner = addAdmin("owner")
            addShow(3, hasFile = false)
            val episodes = (1..2).map { MetadataId("Show-s1e$it") }
            fixtures.addFile(episodes, MetadataId("Show"))
            allowFiles()
            val preview = channels.preview(owner.userId, ChannelDefinition(name = "TV", include = listOf("Show-s1e2")))
            preview.programs.first().episode shouldBe "S1 E1-E2 · Show-s1e1 / Show-s1e2"
            preview.programs.first().let { it.end - it.start } shouldBe 40 * MINUTE
        }

        test("the editor knows how many titles wait for their refresh after an update") {
            val owner = addAdmin("owner").userId
            for ((id, refresh) in mapOf("waiting" to 20L, "refreshed" to 90L)) {
                val movie = fixtures.addMovie(id)
                db
                    .update(METADATA)
                    .set(METADATA.NEXT_REFRESH_AT, refresh)
                    .where(METADATA.ID.eq(movie))
                    .execute()
                db
                    .insertInto(METADATA_REFILL)
                    .set(METADATA_REFILL.METADATA_ID, movie)
                    .set(METADATA_REFILL.DUE_MS, 40L)
                    .execute()
            }
            channels.editor(owner).pendingTitles shouldBe 1
        }

        test("administrators share the care for shared channels, also after one is deleted") {
            val first = addAdmin("first").userId
            val second = addAdmin("second").userId
            db
                .update(USER)
                .set(USER.DISPLAY_NAME, "Anna")
                .where(USER.ID.eq(first))
                .execute()
            addShow(2)
            val definition = ChannelDefinition(name = "TV", include = listOf("Show"))
            val own = channels.save(first, definition)
            val shared = channels.save(first, definition.copy(shared = true, exclude = setOf("gone")))
            store.update(second, own.id) { TvPreference(favorite = true) }
            store.update(second, shared.id) { TvPreference(favorite = true) }

            val editor = channels.editor(second)
            editor.definitions shouldBe listOf(shared)
            editor.owners shouldBe mapOf(shared.id to "Anna")
            editor.profiles.keys shouldBe setOf(first.value, second.value)
            editor.profiles[first.value] shouldBe "Anna"
            editor.userId shouldBe second.value
            editor.labels shouldBe mapOf("Show" to "Show", "gone" to "No longer available")
            shouldThrow<StaleChannel> { channels.save(second, own) }
            val edited = channels.save(second, shared.copy(name = "New"))
            channels.editor(first).owners shouldBe emptyMap<String, String>()

            UserDao(db).deleteUser(first)
            store.stations().map { it.owner to it.config } shouldBe listOf(second to edited)
            store.preferences(second).keys shouldBe setOf(shared.id)
            channels.delete(second, shared.id, edited.revision)
            store.preferences(second).keys shouldBe emptySet()
        }

        test("a channel for only some viewers stays with all administrators") {
            val first = addAdmin("first").userId
            val second = addAdmin("second").userId
            val child = UserSession(fixtures.addUser("child"), setOf(Permission.ViewCollection))
            addShow(2)
            val shared = channels.save(first, ChannelDefinition(name = "TV", include = listOf("Show"), shared = true))

            shouldThrow<RefusedChannel> { channels.save(second, shared.copy(shared = false)) }
            val limited = channels.save(second, shared.copy(shared = false, viewers = setOf(child.userId.value)))
            channels.editor(second).definitions shouldBe listOf(limited)

            UserDao(db).deleteUser(first)
            store.stations().map { it.owner to it.config } shouldBe listOf(second to limited)
            channels.channels(TvViewer(child, ContentAccess.All), now()).map { it.id } shouldBe listOf(shared.id)
        }

        test("a shared channel uses the playlists of its owner, which are passed on with it") {
            val first = addAdmin("first").userId
            val second = addAdmin("second").userId
            fixtures.addMovie("Movie")
            allowFiles()
            val playlists = PlaylistDao(db)
            val used = playlists.create(first, "Friday").id
            playlists.add(first, used, MetadataId("Movie"), ContentAccess.All) shouldBe 1
            playlists.create(first, "Unused")
            val own = playlists.create(second, "Friday").id
            val definition = ChannelDefinition(name = "TV", include = listOf("playlist:$used"), shared = true)
            val shared = channels.save(first, definition)

            channels.search(second, "Friday", shared.id).map { it.id } shouldBe listOf("playlist:$used")
            channels.search(second, "Friday", null).map { it.id } shouldBe listOf("playlist:$own")
            shouldThrow<RefusedChannel> { channels.preview(second, shared.copy(id = "", revision = 0)) }

            UserDao(db).deleteUser(first)
            playlists.findAll(second, ContentAccess.All).map { it.id }.toSet() shouldBe setOf(used, own)
            val later = now() + 5 * DAY
            channels.extend(later)
            (slots(shared).last().end >= later + 7 * DAY) shouldBe true
        }

        test("profiles with the same name are told apart by their households") {
            val owner = addAdmin("owner").userId
            val children = listOf("anna", "ben").map { household ->
                val child = fixtures.addUser("$household-child")
                db
                    .update(USER)
                    .set(USER.DISPLAY_NAME, "Emma")
                    .set(USER.HOUSEHOLD_ID, fixtures.addUser(household))
                    .where(USER.ID.eq(child))
                    .execute()
                child.value
            }
            val profiles = channels.editor(owner).profiles
            children.map { profiles[it] } shouldBe listOf("Emma (anna's household)", "Emma (ben's household)")
        }

        test("reminders are told shortly before the start and follow a moved program") {
            val owner = addAdmin("owner")
            addShow(4)
            db
                .update(METADATA)
                .set(METADATA.RUNTIME, 4.minutes)
                .where(METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
                .execute()
            fixtures.addMovie("Movie")
            allowFiles()
            val directory = LiveDirectory(setOf(channels), store, UserAccessDao(db))
            val saved = channels.save(owner.userId, ChannelDefinition(name = "TV", include = listOf("Show")))
            val (_, second, _, fourth) = slots(saved)
            val ids = listOf(second, fourth).map { airingId(saved.id, it) }.toSet()
            directory.preference(owner, saved.id, TvPreference(reminders = ids + "${saved.id}:1:Show-s1e1")).reminders shouldBe ids
            directory.reminders(owner).map { it.airing.start } shouldBe listOf(second.start)

            val include = listOf("Show-s1e1", "Movie", "Show-s1e2", "Show-s1e4")
            channels.save(owner.userId, saved.copy(include = include, order = "In order"))
            val moved = slots(saved)
            moved[1].item shouldBe "Movie"
            val expected = listOf(second, fourth).map { old -> airingId(saved.id, moved.first { it.item == old.item }) }
            store.preferences(owner.userId).getValue(saved.id).reminders shouldBe expected.toSet()
            directory.reminders(owner) shouldBe emptyList()
        }
    })

private fun collectionQueries(db: DSLContext): CollectionQueries {
    val metadata = MetadataDao(db)
    val playback = PlaybackStatesDao(db)
    val watched = WatchedMediaDao(db)
    val states = UserMediaStateQueries(db, metadata, playback, watched)
    val queries = MetadataDbQueries(db, metadata, TagsDao(db), MediaLinkDao(db), playback, watched, states)
    return CollectionQueries(CollectionDao(db), metadata, PlaylistDao(db), queries, states)
}
