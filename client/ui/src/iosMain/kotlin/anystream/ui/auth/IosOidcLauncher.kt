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
package anystream.ui.auth

import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.BaseOidcLauncher
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.auth.OidcLauncher.Companion.MOBILE_CALLBACK_URI
import dev.zacsweers.metro.*
import platform.AuthenticationServices.*
import platform.Foundation.*
import platform.UIKit.UIApplication
import platform.darwin.NSObject

@SingleIn(AppScope::class)
@ContributesBinding(
    scope = AppScope::class,
    binding = binding<OidcLauncher>(),
)
@Inject
class IosOidcLauncher(
    private val client: AnyStreamClient,
    dataStore: SessionDataStore,
) : BaseOidcLauncher(dataStore) {
    /** The session doesn't keep it. */
    private val contextProvider = PresentationContextProvider()

    override fun openLogin(codeChallenge: String): Boolean {
        val urlString = client.user.getOidcLoginUrl(MOBILE_CALLBACK_URI, codeChallenge)
        val url = NSURL.URLWithString(urlString) ?: return false
        val session = ASWebAuthenticationSession(
            uRL = url,
            callbackURLScheme = "anystream",
        ) { callbackUrl, error ->
            when {
                callbackUrl != null -> {
                    if (!onAuthResult(callbackUrl.absoluteString.orEmpty())) onLoginFailed(OidcLoginError.FAILED)
                }

                error?.code == ASWebAuthenticationSessionErrorCodeCanceledLogin -> {
                    endLogin()
                }

                else -> {
                    onLoginFailed(OidcLoginError.NO_BROWSER)
                }
            }
        }
        session.presentationContextProvider = contextProvider

        return session.start()
    }
}

private class PresentationContextProvider :
    NSObject(),
    ASWebAuthenticationPresentationContextProvidingProtocol {
    override fun presentationAnchorForWebAuthenticationSession(session: ASWebAuthenticationSession): ASPresentationAnchor {
        return UIApplication.sharedApplication.keyWindow!!
    }
}
