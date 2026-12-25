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
import anystream.presentation.auth.BaseOidcLauncher
import anystream.presentation.auth.OidcLaunchResult
import anystream.presentation.auth.OidcLauncher
import dev.zacsweers.metro.*
import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.uri
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import java.awt.Desktop
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.atomic.AtomicReference

@SingleIn(AppScope::class)
@ContributesBinding(
    scope = AppScope::class,
    binding = binding<OidcLauncher>(),
)
@Inject
class DesktopOidcLauncher(
    private val client: AnyStreamClient,
    dataStore: SessionDataStore,
) : BaseOidcLauncher(dataStore) {
    private val serverReference = AtomicReference<EmbeddedServer<*, *>?>(null)

    override fun openLogin(codeChallenge: String): Boolean {
        if (!Desktop.isDesktopSupported() || !Desktop
                .getDesktop()
                .isSupported(Desktop.Action.BROWSE)
        ) {
            return false
        }

        // The user can have closed the browser of a login before.
        stopServer(gracePeriodMillis = 0, timeoutMillis = 0)
        val port = findAvailablePort()
        val redirectUrl = "http://127.0.0.1:$port/callback"
        val oidcUrl = client.user.getOidcLoginUrl(redirectUrl, codeChallenge)

        startServer(port)

        return try {
            Desktop.getDesktop().browse(URI(oidcUrl))
            true
        } catch (_: Exception) {
            stopServer(gracePeriodMillis = 0, timeoutMillis = 0)
            false
        }
    }

    override fun observeOidcResult(): Flow<OidcLaunchResult> {
        return super
            .observeOidcResult()
            .onEach { stopServer() }
    }

    private fun startServer(port: Int) {
        val server = embeddedServer(
            factory = CIO,
            host = "127.0.0.1",
            port = port,
        ) {
            routing {
                get("/callback") {
                    val uri = call.request.uri
                    // The app shows why it failed.
                    val hasFailed = call.request.queryParameters["code"] == null
                    val title = if (hasFailed) "You aren't signed in" else "You can return to AnyStream"
                    call.respondText(callbackPage(title), ContentType.Text.Html)
                    onAuthResult(uri)
                }
            }
        }

        serverReference.set(server)
        server.start(wait = false)
    }

    /** The browser can still be loading the page that ends the login. */
    private fun stopServer(
        gracePeriodMillis: Long = 1000,
        timeoutMillis: Long = 2000,
    ) {
        serverReference
            .getAndSet(null)
            ?.stop(gracePeriodMillis, timeoutMillis)
    }

    private fun findAvailablePort(): Int {
        return ServerSocket(0).use { it.localPort }
    }
}

private fun callbackPage(title: String): String =
    """
<!DOCTYPE html>
<html>
    <head>
        <title>AnyStream</title>
        <style>
            body { font-family: sans-serif; text-align: center; padding-top: 50px; line-height: 1.6; }
        </style>
    </head>
    <body>
        <h1>$title</h1>
        <p>Close this page and continue in the app.</p>
    </body>
</html>
"""
