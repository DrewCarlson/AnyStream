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
package anystream.integration

import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.CreateSessionResponse
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private const val KEYS = "/api/api-keys"

class ApiKeysIntegrationTest :
    FunSpec({
        test("a key works like its user, as a token or a header, but not in the address") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val (key, info) = createKey(viewer)
                getKeys(viewer) shouldBe listOf(info)
                getKeys(admin).shouldBeEmpty()

                listOf<HttpRequestBuilder.() -> Unit>({ bearerAuth(key) }, { header(API_KEY_HEADER, key) }).forEach { withKey ->
                    val response = client.get("/api/users/session") { withKey() }
                    response.status shouldBe HttpStatusCode.OK
                    response.body<CreateSessionResponse.Success>().user.id shouldBe currentUserId(viewer)
                    client.get("/api/home") { withKey() }.status shouldBe HttpStatusCode.OK
                    client.get("/api/admin/stats") { withKey() }.status shouldBe HttpStatusCode.Forbidden
                }
                listOf(API_KEY_HEADER, IntegrationTestScope.SESSION_HEADER, "Authorization").forEach { name ->
                    client.get("/api/users/session") { parameter(name, key) }.status shouldBe HttpStatusCode.Unauthorized
                }
                status("${key}0") shouldBe HttpStatusCode.Unauthorized

                eventually(5.seconds) { getKeys(viewer).single().lastUsedAt.shouldNotBeNull() }
                db.fetch("SELECT * FROM api_key").formatCSV() shouldNotContain key
                client.get(KEYS) { withSession(viewer) }.bodyAsText() shouldNotContain key
            }
        }

        test("a read only key can't change anything, also not with a GET of older clients") {
            integrationTest {
                val admin = signupAdmin()
                val (readOnly, _) = createKey(admin, isReadOnly = true)
                val (full, _) = createKey(admin)

                status(readOnly, "/api/home") shouldBe HttpStatusCode.OK
                status(readOnly, "/api/requests") shouldBe HttpStatusCode.OK
                status(readOnly, "/api/requests/all") shouldBe HttpStatusCode.OK
                status(readOnly, "/api/library/unknown/scan") shouldBe HttpStatusCode.Forbidden
                status(readOnly, "/api/media/wire:movie:77") shouldBe HttpStatusCode.NotFound
                db.fetchCount(db.selectFrom("metadata")) shouldBe 0
                listOf(
                    HttpMethod.Get to "/api/library/directory/unknown/scan",
                    HttpMethod.Get to "/api/medialink/unknown/generate-preview",
                    HttpMethod.Put to "/api/media/unknown/watched",
                    HttpMethod.Post to "/api/admin/tasks/unknown/start",
                    HttpMethod.Post to "/api/requests",
                    HttpMethod.Put to "/api/requests/seen",
                    HttpMethod.Delete to "/api/requests/1",
                    HttpMethod.Post to "/api/requests/approve",
                    HttpMethod.Post to "/api/requests/target",
                    HttpMethod.Post to "/api/requests/deny",
                    HttpMethod.Post to "/api/requests/stop",
                ).forEach { (method, path) ->
                    withClue("$method $path") {
                        client
                            .request(path) {
                                this.method = method
                                bearerAuth(readOnly)
                            }.status shouldBe HttpStatusCode.Forbidden
                        client
                            .request(path) {
                                this.method = method
                                bearerAuth(full)
                            }.status shouldNotBe HttpStatusCode.Forbidden
                    }
                }
            }
        }

        test("a key can't be used to get or change access") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin).value
                val (key, info) = createKey(admin)

                listOf(
                    HttpMethod.Get to KEYS,
                    HttpMethod.Post to KEYS,
                    HttpMethod.Delete to "$KEYS/${info.id}",
                    HttpMethod.Get to "/api/users",
                    HttpMethod.Get to "/api/users/session/list",
                    HttpMethod.Post to "/api/users/session/revoke-others",
                    HttpMethod.Post to "/api/users/invite",
                    HttpMethod.Put to "/api/users/$adminId",
                    HttpMethod.Post to "/api/users/$adminId/password",
                    HttpMethod.Put to "/api/users/$adminId/permissions",
                    HttpMethod.Delete to "/api/users/$adminId/two-step",
                    HttpMethod.Get to "/api/two-step",
                    HttpMethod.Post to "/api/two-step/setup",
                    HttpMethod.Post to "/api/two-step/disable",
                    HttpMethod.Get to "/api/admin/backups",
                    HttpMethod.Get to "/api/admin/webhooks",
                    HttpMethod.Get to "/api/admin/import",
                    HttpMethod.Put to "/api/admin/plugins/org.example.test",
                    HttpMethod.Put to "/api/settings/dlna.user",
                    HttpMethod.Post to "/api/settings/streaming.local_networks/reset",
                    HttpMethod.Post to "/api/household/profiles",
                    HttpMethod.Post to "/api/household/accounts",
                    HttpMethod.Post to "/api/household/switch",
                    HttpMethod.Get to "/api/downloads/unknown/file",
                    HttpMethod.Get to "/api/downloads/shows/unknown",
                ).forEach { (method, path) ->
                    withClue("$method $path") {
                        client
                            .request(path) {
                                this.method = method
                                bearerAuth(key)
                            }.status shouldBe HttpStatusCode.Forbidden
                    }
                }
                status(key, "/api/settings/dlna.user") shouldBe HttpStatusCode.OK
                getKeys(admin).map { it.id } shouldBe listOf(info.id)
            }
        }

        test("changes of the user apply at once, but a key never gets more") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val userId = currentUserId(viewer).value
                val (key, _) = createKey(viewer)

                suspend fun change(
                    path: String,
                    setValue: HttpRequestBuilder.() -> Unit,
                ) = client
                    .put("/api/users/$userId/$path") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setValue()
                    }.status shouldBe HttpStatusCode.OK

                change("permissions") { setBody(setOf<Permission>(Permission.ConfigureSystem)) }
                status(key, "/api/home") shouldBe HttpStatusCode.Forbidden
                status(key, "/api/admin/stats") shouldBe HttpStatusCode.Forbidden
                change("permissions") { setBody(setOf<Permission>(Permission.Global)) }
                status(key, "/api/home") shouldBe HttpStatusCode.OK
                status(key, "/api/admin/stats") shouldBe HttpStatusCode.Forbidden

                change("disabled") { setBody(true) }
                status(key) shouldBe HttpStatusCode.Unauthorized
                change("disabled") { setBody(false) }
                status(key) shouldBe HttpStatusCode.OK
                client.delete("/api/users/$userId") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                status(key) shouldBe HttpStatusCode.Unauthorized
                db.fetchCount(db.selectFrom("api_key")) shouldBe 0
            }
        }

        test("the key of a profile doesn't work while the user who manages it is disabled") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val userId = currentUserId(viewer)
                val profile = createProfile(viewer)
                val (key, _) = createKey(switchProfile(viewer, profile).body<SwitchProfileResponse>().token)
                status(key) shouldBe HttpStatusCode.OK
                listOf(true to HttpStatusCode.Unauthorized, false to HttpStatusCode.OK).forEach { (isDisabled, expected) ->
                    client
                        .put("/api/users/$userId/disabled") {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(isDisabled)
                        }.status shouldBe HttpStatusCode.OK
                    status(key) shouldBe expected
                }
            }
        }

        test("the key of a profile doesn't work while the user who manages it can't watch") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val userId = currentUserId(viewer)
                val profile = createProfile(viewer)
                val (key, _) = createKey(switchProfile(viewer, profile).body<SwitchProfileResponse>().token)
                listOf<Pair<Permission, HttpStatusCode>>(
                    Permission.ConfigureSystem to HttpStatusCode.Unauthorized,
                    Permission.ViewCollection to HttpStatusCode.OK,
                    Permission.Global to HttpStatusCode.OK,
                ).forEach { (permission, expected) ->
                    client
                        .put("/api/users/$userId/permissions") {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(setOf(permission))
                        }.status shouldBe HttpStatusCode.OK
                    withClue(permission) { status(key) shouldBe expected }
                }
            }
        }

        test("keys end when they expire or are revoked by their user") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val (expiring, _) = createKey(viewer)
                status(expiring) shouldBe HttpStatusCode.OK
                db.execute("UPDATE api_key SET expires_at = '2026-01-01T00:00:00Z'")
                status(expiring) shouldBe HttpStatusCode.Unauthorized

                val (key, info) = createKey(viewer)
                client.delete("$KEYS/${info.id}") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                status(key) shouldBe HttpStatusCode.OK
                client.delete("$KEYS/${info.id}") { withSession(viewer) }.status shouldBe HttpStatusCode.OK
                status(key) shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("a key needs a name and a future") {
            integrationTest {
                val admin = signupAdmin()
                listOf(
                    CreateApiKeyBody(" ", isReadOnly = true),
                    CreateApiKeyBody("a".repeat(65), isReadOnly = true),
                    CreateApiKeyBody("Script", isReadOnly = true, expiresAt = Clock.System.now() - 1.days),
                ).forEach { postKey(admin, it).status shouldBe HttpStatusCode.UnprocessableEntity }
                client.post(KEYS) { contentType(ContentType.Application.Json) }.status shouldBe HttpStatusCode.Unauthorized
            }
        }
    })

private suspend fun IntegrationTestScope.postKey(
    session: String,
    key: CreateApiKeyBody,
): HttpResponse =
    client.post(KEYS) {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(key)
    }

private suspend fun IntegrationTestScope.createKey(
    session: String,
    isReadOnly: Boolean = false,
): Pair<String, ApiKeyInfo> {
    val response = postKey(session, CreateApiKeyBody("Script", isReadOnly)).body<CreateApiKeyResponse>()
    return response.key to response.info
}

private suspend fun IntegrationTestScope.getKeys(session: String): List<ApiKeyInfo> = client.get(KEYS) { withSession(session) }.body()

private suspend fun IntegrationTestScope.status(
    key: String,
    path: String = "/api/users/session",
): HttpStatusCode = client.get(path) { bearerAuth(key) }.status
