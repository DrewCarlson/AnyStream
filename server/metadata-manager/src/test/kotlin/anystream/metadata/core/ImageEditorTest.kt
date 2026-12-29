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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.testing.testPicture
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.api.ChooseImageBody
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private class PictureProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.MOVIE, MediaKind.TV)
    var record: ProviderRecord? = null
    val pictures = mutableMapOf<String, ByteArray>()
    val opened = mutableListOf<String>()

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        record?.takeIf { it.remoteId == remoteId }?.let { WorkerOutcome.Success(it) } ?: WorkerOutcome.Failure.ProviderFailure("wire")

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
        opened += source.remoteUrl
        return pictures[source.remoteUrl]?.let { WorkerOutcome.Success(ProviderImageBytes(it, "text/html")) }
            ?: WorkerOutcome.Failure.IoFailure()
    }
}

private class PictureFiles : ArtworkSource {
    var pictures = emptyList<Artwork>()
    var failure: Exception? = null

    override suspend fun find(title: Metadata): List<Artwork> = failure?.let { throw it } ?: pictures
}

class ImageEditorTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val provider by bindForTest({ PictureProvider() })
        val files by bindForTest({ PictureFiles() })
        val editor by bindForTest({ ImageEditor(store, setOf(ProviderArtwork(ProviderChain(setOf(provider)), metadataDao), files)) })

        fun poster(url: String) = ProviderImageSource(url, ImageType.POSTER)

        suspend fun find(id: String): Metadata = metadataDao.find(MetadataId(id)).shouldNotBeNull()

        suspend fun setRemoteId(
            id: String,
            remoteId: String,
        ) = db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", remoteId, id)

        suspend fun addMovie(): Metadata {
            titles.addMovie("movie")
            setRemoteId("movie", "wire:movie:1")
            provider.record = ProviderRecord.Movie(
                remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                title = "movie",
                images = listOf(
                    poster("https://x/1"),
                    poster("https://x/2"),
                    poster("https://x/2"),
                    ProviderImageSource("https://x/3", ImageType.LOGO),
                ),
            )
            return find("movie")
        }

        test("a picture of the provider can be chosen and given back") {
            val movie = addMovie()
            val first = testPicture(1)
            val second = testPicture(2)
            provider.pictures["https://x/2"] = second
            store.save(movie.id, ImageType.POSTER, ProviderImageBytes(first, "image/jpeg"), provider.id, "https://x/1")
            val firstHash = MetadataImageStore.sha256Hex(first)
            val secondHash = MetadataImageStore.sha256Hex(second)
            val shownFirst = ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, id = firstHash, isShown = true)
            editor.findOptions(movie) shouldBe ImageOptionsResponse(
                types = listOf(ImageType.POSTER, ImageType.BACKDROP, ImageType.LOGO),
                options = listOf(
                    shownFirst,
                    ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, url = "https://x/2"),
                    ImageOption(ImageType.LOGO, ImageOrigin.PROVIDER, url = "https://x/3"),
                ),
            )

            editor.choose(movie, ImageType.POSTER, ChooseImageBody(url = "https://x/2")) shouldBe true
            store.get(movie.id, ImageType.POSTER)?.mimeType shouldBe "image/jpeg"
            val second2 = ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, id = secondHash, width = 100, height = 150, isShown = true)
            editor.findOptions(movie).run {
                options.filter { it.type == ImageType.POSTER } shouldBe listOf(shownFirst.copy(isShown = false), second2)
                chosenTypes shouldBe setOf(ImageType.POSTER)
            }

            editor.reset(movie, ImageType.POSTER)
            store.get(movie.id, ImageType.POSTER)?.hash shouldBe firstHash
            editor.choose(movie, ImageType.POSTER, ChooseImageBody(id = secondHash)) shouldBe true
            store.get(movie.id, ImageType.POSTER)?.hash shouldBe secondHash
        }

        test("the picture that was found for an artist is the one that is shown") {
            titles.addAlbum("Album", artist = "Artist")
            val artist = find("Artist")
            store.save(artist.id, ImageType.POSTER, ProviderImageBytes(testPicture(1), "image/jpeg"), provider.id, "https://x/1")
            editor
                .findOptions(artist)
                .options
                .single()
                .isShown shouldBe true
        }

        test("a picture that is stored in another size isn't offered again") {
            val movie = addMovie()
            val tmdb = "https://image.tmdb.org/t/p"
            val backdrops = listOf("a", "b").map {
                ProviderImageSource("$tmdb/original/$it.jpg", ImageType.BACKDROP, thumbnailUrl = "$tmdb/w780/$it.jpg", language = "en")
            }
            provider.record = (provider.record as ProviderRecord.Movie).copy(images = backdrops)
            val bytes = testPicture(1)
            store.save(movie.id, ImageType.BACKDROP, ProviderImageBytes(bytes, "image/jpeg"), provider.id, "$tmdb/w1280/a.jpg")
            editor.findOptions(movie).options.map { it.id ?: it.url } shouldBe
                listOf(MetadataImageStore.sha256Hex(bytes), "$tmdb/original/b.jpg")
        }

        test("the server only opens addresses of the provider, and only keeps pictures") {
            val movie = addMovie()
            provider.pictures["https://x/1"] = "<html>".encodeToByteArray()
            provider.pictures["http://localhost/admin"] = testPicture()
            listOf(
                ChooseImageBody(url = "http://localhost/admin"),
                ChooseImageBody(url = "https://x/3"),
                ChooseImageBody(id = "../../secret"),
                ChooseImageBody(),
            ).forEach { editor.choose(movie, ImageType.POSTER, it) shouldBe false }
            provider.opened shouldBe emptyList()
            editor.choose(movie, ImageType.POSTER, ChooseImageBody(url = "https://x/1")) shouldBe false
            editor.choose(movie, ImageType.POSTER, ChooseImageBody(url = "https://x/2")) shouldBe false
            store.findAll(movie.id) shouldBe emptyList()
        }

        test("a fake picture isn't stored, and an uploaded one can be chosen while the provider is away") {
            val movie = addMovie()
            provider.record = null
            editor.upload(movie, ImageType.BACKDROP, "<html>".encodeToByteArray()) shouldBe false
            store.findAll(movie.id) shouldBe emptyList()
            editor.upload(movie, ImageType.BACKDROP, testPicture()) shouldBe true
            editor.findOptions(movie).run {
                isComplete shouldBe false
                options.map { it.type to it.origin } shouldBe listOf(ImageType.BACKDROP to ImageOrigin.UPLOAD)
                options.single().isShown shouldBe true
            }
        }

        test("pictures are sorted by language and rating, those next to the files first") {
            val movie = addMovie()

            fun picture(
                url: String,
                language: String?,
                rating: Double?,
            ) = ProviderImageSource(url, ImageType.POSTER, language = language, rating = rating)
            val posters = listOf(
                picture("french", "fr", 9.0),
                picture("plain", null, 8.0),
                picture("good", "eng", 5.0),
                picture("best", "en", 6.0),
                picture("german", "de", 1.0),
            )
            val backdrops = posters.map { it.copy(imageType = ImageType.BACKDROP) }
            provider.record = (provider.record as ProviderRecord.Movie).copy(images = posters + backdrops)
            files.pictures = listOf(Artwork(poster("file:key"), "/movies/movie/cover.jpg") { null })
            val options = editor.findOptions(movie, listOf("de-DE", "en-US")).options.groupBy({ it.type }, { it.url })
            options[ImageType.POSTER] shouldBe listOf("file:key", "german", "best", "good", "plain", "french")
            options[ImageType.BACKDROP]?.first() shouldBe "plain"
        }

        test("a picture next to the files can be chosen, also when the provider is away") {
            val movie = addMovie()
            provider.record = null
            val bytes = testPicture(3)
            files.pictures = listOf(Artwork(poster("file:key").copy(credit = "Bob"), "/movies/movie/cover.jpg") { bytes })
            editor.findOptions(movie).run {
                isComplete shouldBe false
                options shouldBe listOf(ImageOption(ImageType.POSTER, ImageOrigin.LOCAL, url = "file:key", credit = "Bob"))
            }
            editor.choose(movie, ImageType.POSTER, ChooseImageBody(url = "file:other")) shouldBe false
            editor.choose(movie, ImageType.POSTER, ChooseImageBody(url = "file:key")) shouldBe true
            editor.findOptions(movie).options.single().run {
                id shouldBe MetadataImageStore.sha256Hex(bytes)
                listOf(origin, credit, isShown) shouldBe listOf(ImageOrigin.LOCAL, "Bob", true)
            }
        }

        test("a source that fails doesn't hide the others") {
            val movie = addMovie()
            files.failure = IllegalStateException()
            editor.findOptions(movie).run {
                isComplete shouldBe false
                options.map { it.url } shouldBe listOf("https://x/1", "https://x/2", "https://x/3")
            }
        }

        test("seasons and episodes get their own pictures") {
            titles.addShow("show", mapOf(1 to 1))
            val ids = mapOf("show" to "wire:tv:1", "show-s1" to "wire:tv:1-1", "show-s1e1" to "wire:tv:1-1-1")
            ids.forEach { (id, remoteId) -> setRemoteId(id, remoteId) }
            val remote = ids.mapValues { RemoteId.parseOrThrow(it.value) }
            val show = remote.getValue("show")
            val episode = ProviderRecord.TvEpisode(remote.getValue("show-s1e1"), show, 1, 1, "episode", images = listOf(poster("episode")))
            val season = ProviderRecord.TvSeason(
                remote.getValue("show-s1"),
                show,
                1,
                images = listOf(poster("season")),
                episodes = listOf(episode),
            )
            provider.record = ProviderRecord.TvShow(show, "show", images = listOf(poster("show")), seasons = listOf(season))

            ids.keys.map { id -> editor.findOptions(find(id)).options.map { it.url } } shouldBe
                listOf(listOf("show"), listOf("season"), listOf("episode"))
        }
    })
