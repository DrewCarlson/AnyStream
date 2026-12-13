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

import anystream.db.TagsDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.tables.references.TAG
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.api.MAX_IMAGE_BYTES
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes

class PersonImageStoreTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun person(url: String?): TagId {
            val id = TagsDao(db).insertTag("Actor", TagType.PERSON, 42)
            db
                .update(TAG)
                .set(TAG.PROFILE_IMAGE_URL, url)
                .where(TAG.ID.eq(id))
                .execute()
            return id
        }

        test("portrait requests share a cache and replacing a URL removes the old image") {
            val id = person("https://images/one.jpg")
            var requests = 0
            val client = HttpClient(
                MockEngine {
                    requests++
                    respond("portrait $requests", headers = headersOf("Content-Type", "image/jpeg"))
                },
            )
            try {
                val store = PersonImageStore(fs.getPath("/data"), db, client)
                val paths = coroutineScope { (1..5).map { async { store.get(id).shouldNotBeNull() } }.awaitAll() }
                requests shouldBe 1
                paths.distinct() shouldHaveSize 1
                paths.first().readBytes().decodeToString() shouldBe "portrait 1"
                db
                    .update(TAG)
                    .set(TAG.PROFILE_IMAGE_URL, "https://images/two.jpg")
                    .where(TAG.ID.eq(id))
                    .execute()
                val updated = store.get(id).shouldNotBeNull()
                requests shouldBe 2
                updated.readBytes().decodeToString() shouldBe "portrait 2"
                updated.parent.listDirectoryEntries() shouldHaveSize 1
            } finally {
                client.close()
            }
        }

        test("unknown people and absent portraits do not make network requests") {
            val id = person(null)
            val client = HttpClient(MockEngine { error("Unexpected request") })
            try {
                val store = PersonImageStore(fs.getPath("/data"), db, client)
                store.get(id).shouldBeNull()
                store.get(TagId("missing")).shouldBeNull()
            } finally {
                client.close()
            }
        }

        test("failed portrait fetches are not cached and can recover") {
            val id = person("https://images/one.jpg")
            var requests = 0
            val client = HttpClient(
                MockEngine {
                    requests++
                    if (requests == 1) {
                        respond("Missing", HttpStatusCode.NotFound)
                    } else {
                        respond("portrait", headers = headersOf("Content-Type", "image/jpeg"))
                    }
                },
            )
            try {
                val store = PersonImageStore(fs.getPath("/data"), db, client)
                store.get(id).shouldBeNull()
                store.get(id).shouldNotBeNull()
                requests shouldBe 2
            } finally {
                client.close()
            }
        }

        test("portraits that are too large or can't be reached are left out") {
            val id = person("https://images/one.jpg")
            var requests = 0
            val client = HttpClient(
                MockEngine {
                    if (++requests == 1) throw IOException("No connection")
                    respond(ByteArray(MAX_IMAGE_BYTES + 1), headers = headersOf("Content-Type", "image/jpeg"))
                },
            )
            try {
                val store = PersonImageStore(fs.getPath("/data"), db, client)
                repeat(2) { store.get(id).shouldBeNull() }
                requests shouldBe 2
            } finally {
                client.close()
            }
        }
    })
