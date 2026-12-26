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
package anystream.service.user

import anystream.config.AnyStreamConfig
import anystream.di.ServerScope
import anystream.models.api.OidcLoginError
import anystream.util.TrustedProxies
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.isSecure
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.OAuth2RedirectError
import io.ktor.server.auth.OAuthServerSettings
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import kotlin.time.Duration

/** Has the state of a login, so that only the browser that started it can finish it. */
private const val LOGIN_COOKIE = "anystream-oidc-login"

/** What a client says about the login that it starts. */
private val START_PARAMETERS = listOf("redirect_url", "code_challenge", "error_redirect")

/** Without them, a login can't be completed. */
private val DISCOVERY_FIELDS = listOf("issuer", "authorization_endpoint", "token_endpoint", "userinfo_endpoint")

/** From RFC 6749, when the user or the provider said no. */
private const val ACCESS_DENIED = "access_denied"

private const val LOGGED_CAUSE_LENGTH = 300

private val OidcLoginError.status: HttpStatusCode
    get() = when (this) {
        OidcLoginError.CANCELLED, OidcLoginError.EXPIRED -> HttpStatusCode.BadRequest
        OidcLoginError.PROVIDER_UNAVAILABLE -> HttpStatusCode.BadGateway
        OidcLoginError.FAILED -> HttpStatusCode.InternalServerError
        else -> HttpStatusCode.Forbidden
    }

/** Some providers send the name alone when there is only one group. */
internal fun readGroups(claim: JsonElement?): List<String> =
    (claim as? JsonArray ?: listOfNotNull(claim))
        .filterIsInstance<JsonPrimitive>()
        .mapNotNull { it.contentOrNull }

@SingleIn(ServerScope::class)
@Inject
class OidcProviderService(
    private val config: AnyStreamConfig,
    private val http: HttpClient,
    private val trustedProxies: TrustedProxies,
    scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    val logins = OidcLoginStore()

    private val discoveryLock = Mutex()

    @Volatile
    private var discoveryData: JsonObject? = null

    init {
        if (config.oidc.enable && config.oidc.provider != null) {
            scope.launch {
                try {
                    discover()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("The OIDC provider can't be reached, the next login tries it again", e)
                }
            }
        }
    }

    /** Only remembers what was found, as the provider can start later than this server. */
    private suspend fun discover(): JsonObject =
        discoveryData ?: discoveryLock.withLock { discoveryData ?: fetchDiscovery().also { discoveryData = it } }

    private suspend fun fetchDiscovery(): JsonObject {
        checkNotNull(config.oidc.provider)
        return http
            .get {
                url {
                    val endpoint = config.oidc.provider.endpoint
                    takeFrom(endpoint.trimEnd('/'))
                    takeFrom("/.well-known/openid-configuration")
                }
            }.apply {
                check(status.isSuccess()) {
                    "OIDC discovery failed for ${config.oidc.provider.endpoint}:\n${bodyAsText()}"
                }
            }.body<JsonObject>()
            .also { discovery ->
                val missing = DISCOVERY_FIELDS - discovery.keys
                check(missing.isEmpty()) { "OIDC discovery result did not contain $missing" }
            }
    }

    fun urlProvider(call: ApplicationCall): String {
        return "${serverUrl(call)}/api/users/oidc/callback"
    }

    /**
     * Where a login continues. Apps can use another address of the server, like the one at home, but browsers only send the
     * cookie of [startLogin] to the address that the provider returns to.
     */
    fun loginUrl(call: ApplicationCall): String =
        URLBuilder("${serverUrl(call)}/api/users/oidc/start")
            .apply {
                START_PARAMETERS.forEach { name -> call.request.queryParameters[name]?.let { parameters[name] = it } }
            }.buildString()

    private fun startLogin(
        call: ApplicationCall,
        state: String,
        login: PendingOidcLogin,
    ) {
        setLoginCookie(call, state, LOGIN_TIMEOUT)
        logins.start(state, login)
    }

    /** Without any time left, the browser removes it. */
    private fun setLoginCookie(
        call: ApplicationCall,
        value: String,
        lifetime: Duration,
    ) {
        val callbackUrl = Url(urlProvider(call))
        call.response.cookies.append(
            Cookie(
                name = LOGIN_COOKIE,
                value = value,
                maxAge = lifetime.inWholeSeconds.toInt(),
                path = callbackUrl.encodedPath,
                secure = callbackUrl.protocol.isSecure(),
                httpOnly = true,
                extensions = mapOf("SameSite" to "Lax"),
            ),
        )
    }

    /** False when the login has expired, or when another browser started it. */
    private fun isPending(
        call: ApplicationCall,
        state: String,
    ): Boolean = call.request.cookies[LOGIN_COOKIE] == state && logins.find(state) != null

    /** Called when the provider didn't confirm a login, which isn't its fault when this server doesn't know the login. */
    suspend fun onLoginFailed(
        call: ApplicationCall,
        cause: AuthenticationFailedCause.Error,
    ) {
        val login = finishLogin(call) ?: return respondUnknownLogin(call)
        val isCancelled = cause is OAuth2RedirectError && cause.error == ACCESS_DENIED
        if (!isCancelled) {
            val message = cause.message.filterNot(Char::isISOControl).take(LOGGED_CAUSE_LENGTH)
            logger.warn("The OIDC provider didn't confirm a login: {}", message)
        }
        respondError(call, login, if (isCancelled) OidcLoginError.CANCELLED else OidcLoginError.PROVIDER_UNAVAILABLE)
    }

    /** It has expired, was used before or was started in another browser, so nobody knows where it should end. */
    suspend fun respondUnknownLogin(call: ApplicationCall) = respondErrorPage(call, OidcLoginError.EXPIRED)

    /** Tells the app that started [login], or the user when it doesn't understand errors. */
    suspend fun respondError(
        call: ApplicationCall,
        login: PendingOidcLogin,
        error: OidcLoginError,
    ) {
        val redirectUrl = login.redirectUrl?.takeIf { login.redirectsErrors } ?: return respondErrorPage(call, error)
        val location = URLBuilder(redirectUrl).apply { parameters["error"] = checkNotNull(error.code) }
        call.respondRedirect(location.buildString())
    }

    private suspend fun respondErrorPage(
        call: ApplicationCall,
        error: OidcLoginError,
    ) {
        val hint = if (config.web.enable) "Return to AnyStream, or <a href=\"/\">open it here</a>." else "Return to AnyStream."
        val page =
            """
            <!DOCTYPE html>
            <html lang="en">
                <head>
                    <meta charset="utf-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1">
                    <meta name="color-scheme" content="dark">
                    <meta name="darkreader-lock">
                    <title>AnyStream</title>
                    <style>body { font-family: sans-serif; text-align: center; padding: 50px 16px; line-height: 1.6; }</style>
                </head>
                <body>
                    <h1>You aren't signed in</h1>
                    <p>${error.message}</p>
                    <p>$hint</p>
                </body>
            </html>
            """.trimIndent()
        call.respondText(page, ContentType.Text.Html, error.status)
    }

    private fun finishLogin(call: ApplicationCall): PendingOidcLogin? = call.request.queryParameters["state"]?.let { finishLogin(call, it) }

    /** Null when it isn't pending. */
    fun finishLogin(
        call: ApplicationCall,
        state: String,
    ): PendingOidcLogin? {
        if (!isPending(call, state)) return null
        setLoginCookie(call, "", Duration.ZERO)
        return logins.finish(state)
    }

    /** The public url of this server, without a trailing slash. */
    fun serverUrl(call: ApplicationCall): String {
        val baseUrl = config.baseUrl?.trimEnd('/')
        return when {
            baseUrl == null -> trustedProxies.serverUrl(call)
            "://" in baseUrl -> baseUrl
            else -> "${trustedProxies.serverUrl(call).substringBefore("://")}://$baseUrl"
        }
    }

    /** Null when the provider can't be used, the call is answered then. */
    suspend fun providerLookup(call: ApplicationCall): OAuthServerSettings? =
        attempt("The OIDC provider can't be used") { createSettings() } ?: run {
            val login = finishLogin(call) ?: readLogin(call, codeVerifier = "")
            respondError(call, login, OidcLoginError.PROVIDER_UNAVAILABLE)
            null
        }

    /** Null when [block] fails, only the log tells why. */
    suspend fun <T : Any> attempt(
        problem: String,
        block: suspend () -> T,
    ): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(problem, e)
            null
        }

    /** What the client said about the login that it starts. */
    private fun readLogin(
        call: ApplicationCall,
        codeVerifier: String,
    ): PendingOidcLogin {
        val parameters = call.request.queryParameters
        val redirectUrl = parameters["redirect_url"]
        val trustedRedirectUrl = redirectUrl?.takeIf { isTrustedRedirect(it, serverUrl(call)) }
        if (redirectUrl != null && trustedRedirectUrl == null) {
            logger.warn("Ignoring untrusted OIDC redirect url, is `base_url` configured correctly?")
        }
        return PendingOidcLogin(
            redirectUrl = trustedRedirectUrl,
            codeChallenge = parameters["code_challenge"],
            codeVerifier = codeVerifier,
            redirectsErrors = parameters["error_redirect"] == "true",
        )
    }

    private suspend fun createSettings(): OAuthServerSettings {
        checkNotNull(config.oidc.provider)
        val discovery = discover()
        val authorizeUrl = requireNotNull(discovery["authorization_endpoint"]) {
            "OIDC discovery result did not contain `authorization_endpoint`"
        }.jsonPrimitive.content
        val accessTokenUrl = requireNotNull(discovery["token_endpoint"]) {
            "OIDC discovery result did not contain `token_endpoint`"
        }.jsonPrimitive.content
        val codeVerifier = createCodeVerifier()
        return OAuthServerSettings.OAuth2ServerSettings(
            name = config.oidc.provider.name,
            authorizeUrl = authorizeUrl,
            accessTokenUrl = accessTokenUrl,
            requestMethod = HttpMethod.Post,
            clientId = config.oidc.provider.clientId,
            clientSecret = config.oidc.provider.clientSecret,
            defaultScopes = config.oidc.provider.scopes,
            extraAuthParameters = listOf("code_challenge" to codeChallengeOf(codeVerifier), "code_challenge_method" to "S256"),
            onStateCreated = { call, state -> startLogin(call, state, readLogin(call, codeVerifier)) },
            verifyState = { call, state -> state != null && isPending(call, state) },
            extraTokenParametersProvider = { _, callback ->
                listOfNotNull(logins.find(callback.state)?.let { "code_verifier" to it.codeVerifier })
            },
        )
    }

    /** Null when the provider doesn't tell who the user is. */
    suspend fun findIdentity(accessToken: String): OidcIdentity? =
        attempt("The OIDC provider didn't tell who the user is") { getIdentity(accessToken) }

    private suspend fun getIdentity(accessToken: String): OidcIdentity {
        val provider = checkNotNull(config.oidc.provider)
        val userInfo = getUserInfo(accessToken)
        return OidcIdentity(
            issuer = requireNotNull(discover()["issuer"]) {
                "OIDC discovery result did not contain `issuer`"
            }.jsonPrimitive.content,
            subject = requireNotNull(userInfo["sub"]?.jsonPrimitive?.contentOrNull) {
                "OIDC user info did not contain `sub`"
            },
            username = provider.usernameFields.firstNotNullOfOrNull { userInfo[it]?.jsonPrimitive?.contentOrNull },
            groups = readGroups(userInfo[provider.groupsField]),
        )
    }

    private suspend fun getUserInfo(accessToken: String): JsonObject {
        checkNotNull(config.oidc.provider)
        val discovery = discover()
        val userInfoUrl = checkNotNull(discovery["userinfo_endpoint"]) {
            "OIDC discovery result did not contain `userinfo_endpoint`"
        }.jsonPrimitive.content
        return http
            .get(userInfoUrl) {
                header("Authorization", "Bearer $accessToken")
            }.apply {
                check(status.isSuccess()) { "The user info of the OIDC provider was refused with $status" }
            }.body<JsonObject>()
    }
}
