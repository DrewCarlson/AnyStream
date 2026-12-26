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
package anystream.music

import anystream.commands.WorkerOutcome
import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.db.MetadataDao
import anystream.db.MusicDetailsDao
import anystream.db.MusicFile
import anystream.db.MusicFileDao
import anystream.db.MusicTags
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SETTING
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.wire.AlbumQuery
import anystream.metadata.providers.wire.FoundAlbum
import anystream.metadata.providers.wire.FoundArtist
import anystream.metadata.providers.wire.FoundPicture
import anystream.metadata.providers.wire.MusicCatalog
import anystream.metadata.providers.wire.MusicNotReadyException
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MusicMatch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val cover = FoundPicture("https://example.org/cover.jpg", credit = null)
private val photo = FoundPicture("https://example.org/photo.jpg", credit = "Bob (CC-BY-4.0)")
private val foundAlbum = FoundAlbum("album-id", "artist-id", "About the album", 1999, listOf("Rock"), cover)
private val foundArtist = FoundArtist("artist-id", listOf("Someone", "artist"), "About the artist", listOf("Rock"), photo)
private val ALBUM = MetadataId("Album")
private val ARTIST = MetadataId("Artist")

class MusicDetailsUpdaterTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val library by bindForTest({ TestLibrary(db) })
        val files by bindForTest({ MusicFileDao(db) })
        val details by bindForTest({ MusicDetailsDao(db) })
        val images by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val coverReader = mockk<MusicCoverReader> { coEvery { read(any()) } answers { firstArg<Path>().readBytes() } }
        val catalog = mockk<MusicCatalog>()
        val updater by bindForTest({
            val music = MusicLibrary(files, mockk(), mockk(), mockk(), mockk(), details, fs)
            MusicDetailsUpdater(details, files, SettingsDao(db), catalog, music, images, coverReader)
        })

        suspend fun lookUpMusic(isEnabled: Boolean) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "$isEnabled")
                .where(SETTING.KEY.eq(LOOK_UP_MUSIC_SETTING))
                .executeAsync()
                .await()
        }

        suspend fun addAlbum(tags: MusicTags) {
            library.addAlbum("Album", artist = "Artist")
            val link = db
                .select(MEDIA_LINK.ID)
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.ROOT_METADATA_ID.eq(ALBUM))
                .fetchAsync()
                .await()
                .single()
                .value1()!!
            files.save(MusicFile(link, "/music", "album", null, "artist", tags))
        }

        suspend fun update(id: MetadataId) = updater.update(metadataDao.find(id).shouldNotBeNull())

        suspend fun genres(id: MetadataId) = TagsDao(db).findGenresForMetadata(id).map { it.name }

        suspend fun year(id: MetadataId) =
            metadataDao
                .find(id)
                ?.firstAvailableAt
                ?.toString()
                ?.take(4)

        suspend fun nextLookup(id: MetadataId): Long? =
            db
                .select(METADATA.NEXT_REFRESH_AT)
                .from(METADATA)
                .where(METADATA.ID.eq(id))
                .fetchAsync()
                .await()
                .single()
                .value1()

        beforeTest {
            lookUpMusic(true)
            clearMocks(catalog)
            coEvery { catalog.findAlbum(any()) } returns foundAlbum
            coEvery { catalog.getAlbum("album-id") } returns foundAlbum
            coEvery { catalog.getArtist("artist-id") } returns foundArtist
            coEvery { catalog.findArtist(any()) } returns null
            coEvery { catalog.loadPicture(any()) } answers { firstArg<FoundPicture>().url.encodeToByteArray() }
        }

        val tags = MusicTags("Song", "Artist", "Album", number = 9)

        test("the gaps of an album are filled") {
            addAlbum(tags)
            update(ALBUM).shouldBeNull()
            coVerify { catalog.findAlbum(AlbumQuery("Album", "Artist", trackCount = 9)) }
            metadataDao.find(ALBUM)?.overview shouldBe "About the album"
            year(ALBUM) shouldBe "1999"
            genres(ALBUM) shouldBe listOf("Rock")
            images.get(ALBUM, ImageType.POSTER)?.path?.readText() shouldBe cover.url
            nextLookup(ALBUM).shouldNotBeNull()

            update(ALBUM)
            coVerify(exactly = 1) { catalog.findAlbum(any()) }
            coVerify(exactly = 1) { catalog.loadPicture(any()) }
        }

        test("what the files tell stays") {
            addAlbum(tags.copy(year = 1980, genres = listOf("Own"), releaseId = "release"))
            images.save(
                ALBUM,
                ImageType.POSTER,
                ProviderImageBytes("own".encodeToByteArray(), "image/jpeg"),
                ProviderId("music"),
                sourceUrl = null,
            )
            db
                .update(METADATA)
                .set(METADATA.FIRST_AVAILABLE_AT, Instant.parse("1980-01-01T00:00:00Z"))
                .where(METADATA.ID.eq(ALBUM))
                .executeAsync()
                .await()
            update(ALBUM)
            coVerify { catalog.findAlbum(AlbumQuery("Album", "Artist", 1980, 9, "release")) }
            coVerify(exactly = 0) { catalog.loadPicture(any()) }
            year(ALBUM) shouldBe "1980"
            genres(ALBUM) shouldBe listOf("Own")
            images.get(ALBUM, ImageType.POSTER)?.path?.readText() shouldBe "own"
        }

        test("an artist is known by the albums, and else searched") {
            addAlbum(tags)
            update(ARTIST)
            coVerify { catalog.findArtist("Artist") }
            details.find(ARTIST)?.foundId.shouldBeNull()

            update(ALBUM)
            update(ARTIST)
            coVerify(exactly = 1) { catalog.findArtist(any()) }
            metadataDao.find(ARTIST)?.overview shouldBe "About the artist"
            images.get(ARTIST, ImageType.POSTER)?.path?.readText() shouldBe photo.url
            details.find(ARTIST)?.pictureCredit shouldBe photo.credit
            // The credit stays as long as the picture.
            update(ARTIST)
            details.find(ARTIST)?.pictureCredit shouldBe photo.credit
        }

        test("the artist of an album can be somebody else") {
            addAlbum(tags)
            coEvery { catalog.getArtist("artist-id") } returns foundArtist.copy(names = listOf("Someone"))
            update(ALBUM)
            update(ARTIST)
            coVerify { catalog.findArtist("Artist") }
            details.find(ARTIST)?.foundId.shouldBeNull()
        }

        test("a cover that can't be loaded is tried again the next day") {
            addAlbum(tags)
            coEvery { catalog.loadPicture(any()) } returns null
            update(ALBUM).shouldBeNull()
            nextLookup(ALBUM).shouldNotBeNull() shouldBeLessThan (Clock.System.now() + 2.days).toEpochMilliseconds()

            coEvery { catalog.loadPicture(any()) } returns "cover".encodeToByteArray()
            update(ALBUM)
            images.get(ALBUM, ImageType.POSTER)?.path?.readText() shouldBe "cover"
            nextLookup(ALBUM).shouldNotBeNull() shouldBeGreaterThan (Clock.System.now() + 2.days).toEpochMilliseconds()
        }

        test("nothing is asked when it is turned off or without a name") {
            library.addAlbum(UNKNOWN_ALBUM, artist = VARIOUS_ARTISTS)
            update(MetadataId(UNKNOWN_ALBUM))
            update(MetadataId(VARIOUS_ARTISTS))
            nextLookup(MetadataId(UNKNOWN_ALBUM)).shouldNotBeNull()
            addAlbum(tags)
            lookUpMusic(false)
            update(ALBUM)
            nextLookup(ALBUM).shouldBeNull()
            coVerify(exactly = 0) { catalog.findAlbum(any()) }
            coVerify(exactly = 0) { catalog.findArtist(any()) }

            // Unless a user asks for it.
            updater.update(metadataDao.find(ALBUM).shouldNotBeNull(), isRequested = true)
            coVerify(exactly = 1) { catalog.findAlbum(any()) }
        }

        test("an album is looked up later when there is no answer yet") {
            addAlbum(tags)
            coEvery { catalog.findAlbum(any()) } throws MusicNotReadyException(5.seconds, IOException())
            update(ALBUM).shouldBeNull()
            nextLookup(ALBUM).shouldNotBeNull() shouldBeLessThan (Clock.System.now() + 1.days).toEpochMilliseconds()
            details.find(ALBUM).shouldBeNull()

            coEvery { catalog.findAlbum(any()) } throws IOException("No connection")
            update(ALBUM).shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        suspend fun choose(
            id: MetadataId,
            matchId: String?,
        ) = updater.choose(metadataDao.find(id).shouldNotBeNull(), matchId)

        test("a chosen album replaces what was found, stays, and can be reset") {
            addAlbum(tags)
            update(ALBUM)
            val other = FoundPicture("https://example.org/other.jpg", credit = "Ann")
            coEvery { catalog.getAlbum("other") } returns
                FoundAlbum("other", null, null, 1977, listOf("Jazz"), other, title = "Other album", artist = "Someone")
            choose(ALBUM, "other") shouldBe true
            repeat(2) {
                metadataDao.find(ALBUM)?.run { title to overview?.ifEmpty { null } } shouldBe ("Other album" to null)
                year(ALBUM) shouldBe "1977"
                genres(ALBUM) shouldBe listOf("Jazz")
                images.get(ALBUM, ImageType.POSTER)?.path?.readText() shouldBe other.url
                details.find(ALBUM)?.run { listOf(foundId, isChosen, pictureCredit) } shouldBe listOf("other", true, "Ann")
                update(ALBUM)
            }
            coVerify(exactly = 1) { catalog.findAlbum(any()) }

            choose(ALBUM, null) shouldBe true
            metadataDao.find(ALBUM)?.run { title to overview } shouldBe ("Album" to "About the album")
            year(ALBUM) shouldBe "1999"
            images.get(ALBUM, ImageType.POSTER)?.path?.readText() shouldBe cover.url
            details.find(ALBUM)?.isChosen shouldBe false
        }

        test("a chosen artist can have another name") {
            addAlbum(tags)
            coEvery { catalog.getArtist("other") } returns FoundArtist("other", listOf("Else"), "About somebody else", emptyList(), photo)
            choose(ARTIST, "other") shouldBe true
            update(ARTIST)
            coVerify(exactly = 0) { catalog.findArtist(any()) }
            metadataDao.find(ARTIST)?.run { title to overview } shouldBe ("Artist" to "About somebody else")
            images.get(ARTIST, ImageType.POSTER)?.path?.readText() shouldBe photo.url
        }

        test("a user waits until the first answer is there, but not for long") {
            val match = MusicMatch("other", "Album")
            val notReady = MusicNotReadyException(10.milliseconds, IOException())
            coEvery { catalog.searchAlbums("Album", "") } throws notReady andThenThrows notReady andThen listOf(match)
            updater.findMatches(MediaType.MUSIC_ALBUM, "Album", "") shouldBe listOf(match)
            coEvery { catalog.searchArtists("Artist") } throws MusicNotReadyException(1.hours, IOException())
            shouldThrow<MusicNotReadyException> { updater.findMatches(MediaType.MUSIC_ARTIST, "Artist", "") }
            coVerify(exactly = 1) { catalog.searchArtists(any()) }
        }

        test("a match that is chosen while the album is looked up stays") {
            addAlbum(tags)
            val isAsked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<FoundAlbum>()
            coEvery { catalog.findAlbum(any()) } coAnswers {
                isAsked.complete(Unit)
                answer.await()
            }
            coEvery { catalog.getAlbum("other") } returns foundAlbum.copy(id = "other", title = "Chosen", artist = "Somebody")
            coroutineScope {
                launch { update(ALBUM) }
                isAsked.await()
                launch { updater.choose(metadataDao.find(ALBUM).shouldNotBeNull(), "other") shouldBe true }
                yield()
                answer.complete(foundAlbum)
            }
            details.find(ALBUM).shouldNotBeNull().run { foundId to isChosen } shouldBe ("other" to true)
            metadataDao.find(ALBUM)?.title shouldBe "Chosen"
        }

        test("nothing changes when a match is gone") {
            addAlbum(tags)
            update(ALBUM)
            coEvery { catalog.getAlbum("gone") } returns null
            choose(ALBUM, "gone") shouldBe false
            details.find(ALBUM)?.foundId shouldBe "album-id"
        }
    })
