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
package anystream.routes

import anystream.config.AnyStreamConfig
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.Path

class WebClientRoutesTest :
    FunSpec({
        val publicFiles = File("../../client/web/src/jsMain/resources/public")

        test("the manifest and its icons aren't the app page") {
            val webFiles = tempdir()
            publicFiles.copyRecursively(webFiles, overwrite = true)
            webFiles.resolve("index.html").writeText("<title>app</title>")
            testApplication {
                application {
                    installWebClientRoutes(AnyStreamConfig(web = AnyStreamConfig.WebConfig(path = webFiles.toPath())))
                }
                val response = client.get("/manifest.json")
                response.status shouldBe HttpStatusCode.OK
                response.contentType()?.withoutParameters() shouldBe ContentType.Application.Json
                val icons = Json
                    .parseToJsonElement(response.bodyAsText())
                    .jsonObject
                    .getValue("icons")
                    .jsonArray
                    .map {
                        it.jsonObject
                            .getValue("src")
                            .jsonPrimitive.content
                    }
                icons.shouldNotBeEmpty()
                icons.forEach { icon ->
                    client.get(icon).bodyAsBytes() shouldBe publicFiles.resolve(icon.removePrefix("/")).readBytes()
                }
                client.get("/media/some-id").bodyAsText() shouldBe "<title>app</title>"
            }
        }

        test("browsers ask for a new page but keep files that never change") {
            val webFiles = tempdir()
            webFiles.resolve("index.html").writeText("<title>app</title>")
            webFiles.resolve("assets").mkdir()
            webFiles.resolve("assets/index-abc.js").writeText("the app")
            publicFiles.copyRecursively(webFiles)
            testApplication {
                application {
                    installWebClientRoutes(AnyStreamConfig(web = AnyStreamConfig.WebConfig(path = webFiles.toPath())))
                }
                listOf(
                    "/",
                    "/media/some-id",
                    "/assets/index-old.js",
                    "/images/missing.png",
                    "/offline.html",
                    "/service-worker.js",
                    "/manifest.json",
                ).forEach {
                    client.get(it).headers[HttpHeaders.CacheControl] shouldBe "no-cache"
                }
                client.get("/assets/index-abc.js").headers[HttpHeaders.CacheControl] shouldBe "max-age=31536000"
                client.get("/images/icon-192.png").headers[HttpHeaders.CacheControl] shouldBe "max-age=86400"
                val serviceWorker = client.get("/service-worker.js")
                serviceWorker.contentType()?.contentSubtype shouldBe "javascript"
                // The build puts its files there, see vite.config.mjs.
                listOf("const VERSION = ''", "const FILES = []").forEach { serviceWorker.bodyAsText() shouldContain it }
            }
        }

        test("browsers get the page of a new version although the files in the jar have the same date") {
            testApplication {
                application {
                    install(ConditionalHeaders)
                    installWebClientRoutes(AnyStreamConfig(web = AnyStreamConfig.WebConfig(path = null)))
                }
                val later = "Fri, 31 Dec 2100 00:00:00 GMT"
                val page = client.get("/downloads")
                page.headers[HttpHeaders.LastModified].shouldBeNull()
                client.get("/downloads") { header(HttpHeaders.IfModifiedSince, later) }.status shouldBe HttpStatusCode.OK
                client.get("/downloads") { header(HttpHeaders.IfNoneMatch, "\"other\"") }.status shouldBe HttpStatusCode.OK
                val known = page.headers[HttpHeaders.ETag].shouldNotBeNull()
                client.get("/downloads") { header(HttpHeaders.IfNoneMatch, known) }.status shouldBe HttpStatusCode.NotModified
            }
        }

        test("browsers get the smallest file they can read") {
            val webFiles = tempdir()
            webFiles.resolve("index.html").writeText("<title>app</title>")
            webFiles.resolve("assets").mkdir()
            webFiles.resolve("assets/index-abc.js").writeText("the app")
            webFiles.resolve("assets/index-abc.js.br").writeText("br")
            webFiles.resolve("assets/index-abc.js.gz").writeText("gzip!")
            testApplication {
                application {
                    install(Compression)
                    installWebClientRoutes(AnyStreamConfig(web = AnyStreamConfig.WebConfig(path = webFiles.toPath())))
                }
                mapOf("gzip, deflate, br" to "br", "gzip" to "gzip", null to null).forEach { (accepted, sent) ->
                    val response = client.get("/assets/index-abc.js") {
                        accepted?.let { header(HttpHeaders.AcceptEncoding, it) }
                    }
                    response.headers[HttpHeaders.ContentEncoding] shouldBe sent
                    response.contentType()?.contentSubtype shouldBe "javascript"
                    response.headers[HttpHeaders.CacheControl] shouldBe "max-age=31536000"
                    response.headers[HttpHeaders.Vary].orEmpty().contains(HttpHeaders.AcceptEncoding) shouldBe (sent != null)
                    response.bodyAsText() shouldBe when (sent) {
                        "br" -> "br"
                        "gzip" -> "gzip!"
                        else -> "the app"
                    }
                }
            }
        }

        test("the web client in the jar is used without a folder") {
            listOf(null, Path("does-not-exist")).forEach { path ->
                testApplication {
                    application { installWebClientRoutes(AnyStreamConfig(web = AnyStreamConfig.WebConfig(path = path))) }

                    listOf("/", "/index.html", "/media/some-id").forEach {
                        client.get(it).bodyAsText() shouldBe "<title>app from the jar</title>\n"
                    }
                }
            }
        }
    })
