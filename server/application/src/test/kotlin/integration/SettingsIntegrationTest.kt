package anystream.integration

import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.collections.shouldContain
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class SettingsIntegrationTest :
    FunSpec({

        test("GET /api/settings returns seeded rows") {
            integrationTest {
                val session = signupAdmin()
                val response = client.get("/api/settings") { withSession(session) }
                response.status shouldBe HttpStatusCode.OK
                val rows = response.body<List<SettingView>>()
                rows.shouldNotBeEmpty()
                rows.map { it.key } shouldContain "libraries.scan_on_add"
            }
        }

        test("PUT /api/settings/{key} updates the value") {
            integrationTest {
                val session = signupAdmin()
                val response = client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("false"))
                }
                response.status shouldBe HttpStatusCode.OK
                val updated = response.body<SettingView>()
                updated.value shouldBe "false"

                val refetched = client.get("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                }.body<SettingView>()
                refetched.value shouldBe "false"
            }
        }

        test("PUT rejects an invalid bool") {
            integrationTest {
                val session = signupAdmin()
                val response = client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("nope"))
                }
                response.status shouldBe HttpStatusCode.BadRequest
            }
        }

        test("POST /reset restores the default value") {
            integrationTest {
                val session = signupAdmin()
                client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("false"))
                }
                val resetResponse = client.post("/api/settings/libraries.scan_on_add/reset") {
                    withSession(session)
                }
                resetResponse.status shouldBe HttpStatusCode.OK
                val view = resetResponse.body<SettingView>()
                view.value shouldBe view.defaultValue
            }
        }
    })
