/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation

import anystream.client.json
import anystream.models.ServerValidation
import anystream.models.UpdateUserBody
import anystream.models.UpdateUserError
import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateSessionResponse
import anystream.models.api.UserDevice
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.account.details
import anystream.presentation.account.title
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.login.LoginScreenProps
import anystream.presentation.auth.login.message
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val USER = "/api/users/user"

class AccountScreenPresenterTest :
    FunSpec({
        val now = Clock.System.now()
        val current = UserDevice("current", "Laptop", "Desktop", now, now, isCurrent = true)

        test("a password is changed together with the current one") {
            val server = FakeServer()
            server.bodies[USER] = { "" }
            val presenter = AccountScreenPresenter(server.client())
            present({ presenter.model(AccountScreenProps) }) { models ->
                models.awaitModel<AccountScreenModel>().onChangePassword("current", "new-password")
                models.awaitModel<AccountScreenModel> { it.passwordResult?.isChanged == true && !it.isChangingPassword }
            }
            val body = server.requests.single { it.method == HttpMethod.Put }.body as TextContent
            json.decodeFromString<UpdateUserBody>(body.text) shouldBe UpdateUserBody("User", "new-password", "current")
        }

        test("a key tells what it can do and until when") {
            ApiKeyInfo("id", "Script", createdAt = now).details(now) shouldBe "Never used"
            ApiKeyInfo("id", "Script", isReadOnly = true, now - 9.days, now + 30.days, lastUsedAt = now - 1.hours).details(now) shouldBe
                "Read-only · Used 1 hour ago · Expires in 30 days"
            ApiKeyInfo("id", "Script", createdAt = now, expiresAt = now - 1.hours).details(now) shouldBe "Never used · Expired"
        }

        test("the reason of a refused password is shown") {
            val incorrect = json.encodeToString(UpdateUserError(UpdateUserError.PasswordError.INCORRECT))
            listOf(
                Triple(HttpStatusCode.UnprocessableEntity, incorrect, "Your current password is incorrect."),
                Triple(HttpStatusCode.TooManyRequests, "", "Too many incorrect passwords. Try again in a minute."),
                Triple(HttpStatusCode.InternalServerError, "", "Couldn't change your password. Try again."),
            ).forEach { (status, body, message) ->
                val server = FakeServer()
                server.bodies[USER] = { body }
                server.statuses[USER] = status
                val presenter = AccountScreenPresenter(server.client())
                present({ presenter.model(AccountScreenProps) }) { models ->
                    models.awaitModel<AccountScreenModel>().onChangePassword("current", "new-password")
                    val refused = models.awaitModel<AccountScreenModel> { it.passwordResult != null && !it.isChangingPassword }
                    refused.passwordResult?.message shouldBe message
                    refused.passwordResult?.isChanged shouldBe false
                }
            }
        }

        test("a device tells when it was used") {
            fun used(ago: Duration) = UserDevice("id", "Phone", "Android", now - 90.days, now - ago).details(now)
            used(3.minutes) shouldBe "Android · Just now"
            used(59.minutes) shouldBe "Android · 59 minutes ago"
            used(1.hours) shouldBe "Android · 1 hour ago"
            used(50.hours) shouldBe "Android · 2 days ago"
            current.details(now) shouldBe "Desktop · This device"
            // From before the server remembered devices.
            val signedInAt = Instant.parse("2024-03-05T12:00:00Z")
            UserDevice("id", signedInAt = signedInAt).title shouldBe "Signed in March 5, 2024"
            UserDevice("id", signedInAt = signedInAt).details(now) shouldBe "Not used recently"
            UserDevice("id", signedInAt = signedInAt, lastSeenAt = now - 3.days).details(now) shouldBe "Last used 3 days ago"
        }

        test("a refused login tells what to do") {
            val wrong = CreateSessionResponse.PasswordError.INCORRECT
            listOf<Pair<CreateSessionResponse?, String>>(
                CreateSessionResponse.Error(passwordError = wrong) to "Incorrect username or password.",
                CreateSessionResponse.Error(passwordError = wrong, isDisabled = true) to
                    "Your account is disabled. Contact your server administrator.",
                CreateSessionResponse.Error(passwordError = wrong, retryAfterSeconds = 61) to
                    "Too many incorrect passwords. Try again in 2 minutes.",
                null to "Couldn't sign you in. Try again.",
            ).forEach { (answer, message) ->
                val server = FakeServer(signedIn = false)
                if (answer != null) server.bodies["/api/users/session"] = { json.encodeToString<CreateSessionResponse>(answer) }
                val presenter = LoginScreenPresenter(server.client(), FakeNearbyPairing())
                val props = LoginScreenProps(
                    supportsPairing = false,
                    serverUrl = "https://test.local",
                    onServerUrlChange = {},
                    onLoginComplete = {},
                    serverValidation = ServerValidation.VALID,
                    authSubProps = AuthSubProps(hasInternalAuth = true, oidcProvider = null, onStartOidcAuth = null),
                )
                present({ presenter.model(props) }) { models ->
                    models.awaitModel<LoginScreenModel>().onSubmitLogin()
                    models.awaitModel<LoginScreenModel> { it.loginError != null }.loginError?.message shouldBe message
                }
            }
        }
    })
