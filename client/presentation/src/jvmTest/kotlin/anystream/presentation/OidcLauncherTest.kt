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

import anystream.client.SessionDataStore
import anystream.client.api.codeChallengeOf
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.BaseOidcLauncher
import anystream.presentation.auth.OidcLaunchResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.first
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

private const val RESULT = "anystream://auth/callback?code=secret&isNewUser=false"

class OidcLauncherTest :
    FunSpec({
        class Store : SessionDataStore {
            val data = mutableMapOf<String, String>()

            override fun write(
                key: String,
                value: String,
            ) {
                data[key] = value
            }

            override fun read(key: String): String? = data[key]

            override fun remove(key: String) {
                data -= key
            }
        }

        class Launcher(
            store: SessionDataStore,
        ) : BaseOidcLauncher(store) {
            var codeChallenge: String? = null
            var hasBrowser = true

            override fun openLogin(codeChallenge: String): Boolean {
                this.codeChallenge = codeChallenge
                return hasBrowser
            }
        }

        test("a login ends once, also after the app was started again") {
            val store = Store()
            val endedLauncher = Launcher(store)
            endedLauncher.launchOidcLogin()
            val launcher = Launcher(store)
            launcher.onAuthResult("anystream://auth/callback") shouldBe false
            launcher.onAuthResult(RESULT) shouldBe true
            val result = launcher.observeOidcResult().first().shouldBeInstanceOf<OidcLaunchResult.LoginComplete>()
            result.code shouldBe "secret"
            result.isNewUser shouldBe false
            codeChallengeOf(result.codeVerifier) shouldBe endedLauncher.codeChallenge
            store.data.isEmpty() shouldBe true
            launcher.onAuthResult(RESULT) shouldBe false
        }

        test("a link can't sign in when no login was started or long ago") {
            val store = Store()
            val launcher = Launcher(store)
            launcher.onAuthResult(RESULT) shouldBe false
            launcher.launchOidcLogin()
            store.data.keys.forEach { store.data[it] = "${(Clock.System.now() - 11.minutes).epochSeconds}" }
            launcher.onAuthResult(RESULT) shouldBe false
        }

        test("a broken address is no result") {
            val launcher = Launcher(Store())
            launcher.launchOidcLogin()
            launcher.onAuthResult("anystream://auth/callback?code=%zz&isNewUser=false") shouldBe false
        }

        test("an error ends the login that was started, and only its code is used") {
            suspend fun errorOf(code: String): OidcLoginError {
                val launcher = Launcher(Store())
                launcher.launchOidcLogin()
                launcher.onAuthResult("anystream://auth/callback?error=$code") shouldBe true
                launcher.onAuthResult(RESULT) shouldBe false
                return launcher
                    .observeOidcResult()
                    .first()
                    .shouldBeInstanceOf<OidcLaunchResult.LoginFailed>()
                    .error
            }
            OidcLoginError.entries.mapNotNull { it.code }.forEach { errorOf(it).code shouldBe it }
            errorOf("Call+this+number") shouldBe OidcLoginError.FAILED
        }

        test("a link can't show an error when no login was started") {
            Launcher(Store()).onAuthResult("anystream://auth/callback?error=expired") shouldBe false
        }

        test("without a browser, the login ends and can be tried again") {
            val store = Store()
            val launcher = Launcher(store)
            launcher.hasBrowser = false
            launcher.launchOidcLogin()
            launcher.observeOidcResult().first() shouldBe OidcLaunchResult.LoginFailed(OidcLoginError.NO_BROWSER)
            store.data.isEmpty() shouldBe true

            launcher.hasBrowser = true
            launcher.launchOidcLogin()
            launcher.onAuthResult(RESULT) shouldBe true
        }

        test("the result is removed from the address") {
            val launcher = Launcher(Store())
            launcher.clearAuthResult("https://test.local/login?error=expired&a=b") shouldBe "https://test.local/login?a=b"
            launcher.clearAuthResult("https://test.local/login?code=a&isNewUser=true&a=b") shouldBe "https://test.local/login?a=b"
        }
    })
