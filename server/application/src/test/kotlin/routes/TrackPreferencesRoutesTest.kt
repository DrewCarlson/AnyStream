package anystream.routes

import anystream.data.UserSession
import anystream.db.TrackPreferencesDao
import anystream.json
import anystream.models.SubtitleMode
import anystream.models.TrackPreferences
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk

class TrackPreferencesRoutesTest :
    FunSpec({
        test("users read and change their own preferences") {
            val stored = mutableMapOf<UserId, TrackPreferences>()
            val dao = mockk<TrackPreferencesDao> {
                coEvery { find(any()) } answers { stored[UserId(arg<Any>(0).toString())] ?: TrackPreferences() }
                coEvery { save(any(), any()) } answers { stored[UserId(arg<Any>(0).toString())] = arg(1) }
            }
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer { authenticate { UserSession(UserId(it.token), emptySet()) } }
                    }
                    routing { TrackPreferencesRoutes(dao).init(this) }
                }

                suspend fun put(body: String) = client.put("/track-preferences") {
                    bearerAuth("one")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

                suspend fun read(user: String): TrackPreferences =
                    json.decodeFromString(client.get("/track-preferences") { bearerAuth(user) }.bodyAsText())

                client.get("/track-preferences").status shouldBe HttpStatusCode.Unauthorized
                put("""{"audioLanguages":["en","German","ger"],"subtitleMode":"ALWAYS"}""").status shouldBe HttpStatusCode.OK
                read("one") shouldBe TrackPreferences(listOf("eng", "deu"), subtitleMode = SubtitleMode.ALWAYS)
                read("two") shouldBe TrackPreferences()

                put("""{"audioLanguages":["Klingonese"]}""").status shouldBe HttpStatusCode.UnprocessableEntity
                put("nonsense").status shouldBe HttpStatusCode.UnprocessableEntity
                read("one").audioLanguages shouldBe listOf("eng", "deu")
            }
        }
    })
