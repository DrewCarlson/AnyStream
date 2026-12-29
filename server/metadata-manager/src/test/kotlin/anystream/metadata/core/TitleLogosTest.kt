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
import anystream.metadata.testing.testLogo
import anystream.metadata.testing.testPicture
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RemoteId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private class LogoProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.MOVIE, MediaKind.TV)
    var logos: List<ProviderImageSource>? = emptyList()
    val pictures = mutableMapOf<String, ByteArray>()
    val opened = mutableListOf<String>()

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Failure.ProviderFailure("wire")

    override suspend fun findImages(
        remoteId: RemoteId,
        rootId: RemoteId,
    ): WorkerOutcome<List<ProviderImageSource>> = logos?.let { WorkerOutcome.Success(it) } ?: WorkerOutcome.Failure.ProviderFailure("wire")

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
        opened += source.remoteUrl
        return pictures[source.remoteUrl]?.let { WorkerOutcome.Success(ProviderImageBytes(it, "image/png")) }
            ?: WorkerOutcome.Failure.IoFailure()
    }
}

class TitleLogosTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val provider by bindForTest({ LogoProvider() })
        val logos by bindForTest({ TitleLogos(db, MetadataDao(db), ProviderChain(setOf(provider)), store) })
        val movie = MetadataId("movie")

        fun logo(
            name: String,
            language: String? = "en",
        ) = ProviderImageSource("https://x/$name", ImageType.LOGO, language = language)

        suspend fun addMovie() {
            TestLibrary(db).addMovie("movie")
            db.execute("UPDATE metadata SET remote_id = 'wire:movie:1' WHERE id = 'movie'")
        }

        suspend fun shownHash(): String? = store.get(movie, ImageType.LOGO)?.hash

        test("the language and the order of the provider decide") {
            val images = listOf(
                logo("none.png", null),
                logo("french.png", "fr"),
                logo("japanese.png", "ja"),
                logo("vector.svg"),
                logo("web.webp?size=1"),
                logo("first.png"),
                logo("second.png", "eng"),
                ProviderImageSource("https://x/poster.png", ImageType.POSTER, language = "en"),
            )

            fun pick(
                images: List<ProviderImageSource>,
                originalLanguage: String?,
            ) = pickLogos(images, originalLanguage).map { it.remoteUrl.substringAfterLast('/') }
            pick(images, "ja") shouldContainExactly listOf("first.png", "second.png", "japanese.png")
            pick(images.filter { it.language != "en" }, "ja") shouldContainExactly listOf("second.png", "japanese.png", "none.png")
            pick(images.filter { it.language == "fr" }, "ja").shouldBeEmpty()
            pick(images.take(1), null) shouldContainExactly listOf("none.png")
        }

        test("only logos that can be read on a dark page are used") {
            val readable = mapOf("white" to 0xFFFFFF, "gray" to 0x808080, "red" to 0xE50914, "blue" to 0x2060FF, "gold" to 0xC9A227)
            val unreadable = mapOf("black" to 0, "ink" to 0x101820, "navy" to 0x000060, "charcoal" to 0x303030, "forest" to 0x003010)
            readable.forEach { (name, color) -> withClue(name) { readLogo(testLogo(color)).shouldNotBeNull().width shouldBe 400 } }
            unreadable.forEach { (name, color) -> withClue(name) { readLogo(testLogo(color)) shouldBe null } }
            withClue("a box") { readLogo(testPicture(0xFFFFFF, format = "png")) shouldBe null }
            withClue("a photo") { readLogo(testPicture(0xFFFFFF)) shouldBe null }
            withClue("nothing to see") { readLogo(testLogo(0xFFFFFF, share = 0.0)) shouldBe null }
            withClue("a broken file") { readLogo(testLogo(0xFFFFFF).copyOf(60)) shouldBe null }
        }

        test("the first usable one is saved, and at most three are loaded") {
            addMovie()
            val good = testLogo(0xFFFFFF)
            provider.pictures += mapOf(
                "https://x/dark.png" to testLogo(0),
                "https://x/box.png" to testPicture(0xFFFFFF, format = "png"),
                "https://x/good.png" to good,
            )
            provider.logos = listOf(logo("dark.png"), logo("box.png"), logo("good.png"))
            var turns = 0
            logos.update(movie) { turns++ } shouldBe LogoResult.SAVED
            shownHash() shouldBe MetadataImageStore.sha256Hex(good)
            store.get(movie, ImageType.LOGO)?.source shouldBe provider.id
            turns shouldBe 4
            withClue("it has one now") { logos.update(movie) { turns++ } shouldBe LogoResult.NONE }
            turns shouldBe 4
        }

        test("titles without a usable one keep their name") {
            addMovie()
            provider.pictures += (1..4).associate { "https://x/$it.png" to testLogo(0) }
            provider.logos = (1..4).map { logo("$it.png") }
            logos.update(movie) shouldBe LogoResult.NONE
            provider.opened.size shouldBe 3
            shownHash() shouldBe null
            logos.update(MetadataId("unknown")) shouldBe LogoResult.NONE
        }

        test("a provider that is away isn't one without logos") {
            addMovie()
            provider.logos = null
            logos.update(movie) shouldBe LogoResult.NO_ANSWER
            provider.logos = listOf(logo("missing.png"))
            logos.update(movie) shouldBe LogoResult.NO_ANSWER
        }

        test("a logo that was chosen is still shown after others were loaded") {
            addMovie()
            val chosen = testLogo(0xFFCC00)
            val hash = MetadataImageStore.sha256Hex(chosen)
            store.save(movie, ImageType.LOGO, ProviderImageBytes(chosen, "image/png"), USER_IMAGE, null)
            store.select(movie, ImageType.LOGO, hash) shouldBe true
            provider.logos = listOf(logo("new.png"))
            provider.pictures["https://x/new.png"] = testLogo(0xFFFFFF)
            logos.update(movie) shouldBe LogoResult.NONE
            logos.update(movie, replaces = true) shouldBe LogoResult.SAVED
            shownHash() shouldBe hash
        }

        test("requests are kept in their order, each title once") {
            logos.request(movie)
            logos.request(MetadataId("other"))
            logos.request(movie, replaces = true)
            logos.nextRequest() shouldBe (movie to true)
            logos.nextRequest() shouldBe (MetadataId("other") to false)
            logos.nextRequest() shouldBe null
            logos.hasRequest shouldBe false
        }
    })
