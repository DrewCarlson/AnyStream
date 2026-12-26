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
package anystream.client.api

import anystream.client.json
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.EditedField
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrdersResponse
import anystream.models.api.ImageOption
import anystream.models.api.ImageOrigin
import anystream.models.api.MediaField
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

class MediaEditApiClientTest :
    FunSpec({
        val id = MetadataId("m-1")

        test("an edit tells empty fields from those that are given back") {
            val (core, engine) = fakeCore { _ ->
                respondJson("""{"fields":{"TITLE":{"value":"Mine","isLocked":true,"original":"Memento"}}}""")
            }
            val client = MediaEditApiClient(core)
            client.find(id).fields shouldBe mapOf(MediaField.TITLE to EditedField("Mine", isLocked = true, original = "Memento"))
            client.edit(id, mapOf(MediaField.TITLE to "Mine", MediaField.TAGLINE to "", MediaField.OVERVIEW to null))
            engine.requestHistory.last().run {
                method shouldBe HttpMethod.Patch
                url.encodedPath shouldBe "/api/media/m-1/edit"
                (body as TextContent).text shouldBe """{"fields":{"TITLE":"Mine","TAGLINE":"","OVERVIEW":null}}"""
            }
        }

        test("pictures are chosen by their id if there is one, and uploaded without a name") {
            val (core, engine) = fakeCore { _ -> respondJson("") }
            val client = MediaEditApiClient(core)
            client.chooseImage(id, ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, id = "hash", url = "https://x"))
            client.chooseImage(id, ImageOption(ImageType.BACKDROP, ImageOrigin.PROVIDER, url = "https://x"))
            client.uploadImage(id, ImageType.POSTER, byteArrayOf(1, 2))
            client.resetImage(id, ImageType.POSTER)
            val (stored, provided, upload, reset) = engine.requestHistory
            stored.method shouldBe HttpMethod.Put
            stored.url.encodedPath shouldBe "/api/media/m-1/images/poster"
            (stored.body as TextContent).text shouldBe """{"id":"hash","url":null}"""
            provided.url.encodedPath shouldBe "/api/media/m-1/images/backdrop"
            (provided.body as TextContent).text shouldBe """{"id":null,"url":"https://x"}"""
            upload.method shouldBe HttpMethod.Post
            upload.body.toByteArray() shouldBe byteArrayOf(1, 2)
            reset.method shouldBe HttpMethod.Delete
        }

        test("a picture that was changed here is told right away") {
            val (core, _) = fakeCore { _ -> respondJson("") }
            val client = MediaEditApiClient(core)
            coroutineScope {
                val change = async(start = CoroutineStart.UNDISPATCHED) { client.imageChanges.first() }
                client.uploadImage(id, ImageType.POSTER, byteArrayOf(1))
                change.await().run { metadataId to imageType } shouldBe (id to ImageType.POSTER)
            }
        }

        test("an episode order is chosen by its id and given back") {
            val order = EpisodeOrderOption("dvd", "DVD", EpisodeOrderKind.DVD, "tvdb", seasonCount = 2, episodeCount = 20)
            val (core, engine) = fakeCore { _ ->
                respondJson(json.encodeToString(EpisodeOrdersResponse(listOf(order), current = "dvd", isUpdating = true)))
            }
            val client = MediaEditApiClient(core)
            client.findEpisodeOrders(id) shouldBe EpisodeOrdersResponse(listOf(order), current = "dvd", isUpdating = true)
            client.chooseEpisodeOrder(id, order)
            client.chooseEpisodeOrder(id, order, matchFiles = true)
            client.resetEpisodeOrder(id)
            engine.requestHistory.map { it.method.value to it.url.encodedPath } shouldBe
                listOf("GET", "PUT", "PUT", "DELETE").map { it to "/api/media/m-1/episode-order" }
            engine.requestHistory
                .mapNotNull { it.body as? TextContent }
                .map { json.decodeFromString<ChooseEpisodeOrderBody>(it.text) } shouldBe
                listOf(ChooseEpisodeOrderBody("dvd"), ChooseEpisodeOrderBody("dvd", matchFiles = true))
        }
    })
