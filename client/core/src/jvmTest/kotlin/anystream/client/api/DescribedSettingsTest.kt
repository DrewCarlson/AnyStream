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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.client.SessionManager
import anystream.client.SettingsPreferences
import anystream.client.json
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Notification
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingSection
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

private const val DELAY = "watcher.debounce_ms"
private const val NETWORKS = "streaming.local_networks"

private fun pagesWith(title: String) =
    SettingPages(
        listOf(
            SettingSection(
                "server",
                "Server",
                pages = listOf(
                    SettingPage(
                        "libraries",
                        title,
                        groups = listOf(SettingGroup("a", fields = listOf(SettingField(DELAY, SettingFieldType.NUMBER, "Delay")))),
                    ),
                ),
            ),
        ),
    )

private class SettingsServer(
    val store: InMemoryDataStore = InMemoryDataStore(),
) {
    @Volatile
    var pages = pagesWith("Libraries")
    val values = ConcurrentHashMap(
        mapOf(
            DELAY to SettingValue("2", text = "2 seconds", version = "1"),
            NETWORKS to SettingValue("10.1.2.3", text = "10.1.2.3", version = "1"),
        ),
    )
    val requests = CopyOnWriteArrayList<HttpRequestData>()

    /** Answers with it instead, by method and path. */
    val statuses = ConcurrentHashMap<String, HttpStatusCode>()
    val bodies = ConcurrentHashMap<String, String>()
    val contentTypes = ConcurrentHashMap<String, String>()

    @Volatile
    var isReachable = true

    /** What the values wait for. */
    @Volatile
    var gate = CompletableDeferred(Unit)

    private val engine = MockEngine { request ->
        requests += request
        if (!isReachable) throw IOException("No connection")
        val path = request.url.encodedPath
        val call = "${request.method.value} $path"
        statuses[call]?.let { status ->
            val headers = headersOf(HttpHeaders.ContentType, contentTypes[call] ?: "application/json")
            return@MockEngine respond(bodies[call].orEmpty(), status, headers)
        }
        when (call) {
            "GET $SETTING_PAGES_PATH" -> {
                val tag = "\"${pages.hashCode()}\""
                if (request.headers[HttpHeaders.IfNoneMatch] == tag) {
                    respond("", HttpStatusCode.NotModified)
                } else {
                    val headers = headersOf("Content-Type" to listOf("application/json"), "ETag" to listOf(tag))
                    respond(json.encodeToString(pages), headers = headers)
                }
            }

            "GET $SETTING_VALUES_PATH" -> {
                val answer = json.encodeToString(SettingValues(values.toMap()))
                gate.await()
                respondJson(answer)
            }

            else -> {
                respondJson(bodies[call].orEmpty())
            }
        }
    }
    val core = AnyStreamApiCore(
        serverUrl = "https://test.local",
        httpClient = HttpClient(engine) { install(WebSockets) },
        sessionManager = SessionManager(store).apply { signIn("alice") },
    )
    val client = SettingsApiClient(core)

    fun SessionManager.signIn(name: String) = replace("token-$name", UserPublic(UserId(name), name, name), emptySet())

    fun count(path: String) = requests.count { it.url.encodedPath == path && it.method == HttpMethod.Get }

    /** Answers are shown before they are stored. */
    suspend fun awaitStored(path: String) {
        while (store.read("CACHED:$path") == null) delay(10)
    }

    /** Runs [block] while a page shows the settings. */
    suspend fun open(block: suspend CoroutineScope.(MutableStateFlow<SettingsState?>) -> Unit) =
        withTimeout(20.seconds) {
            coroutineScope {
                val shown = MutableStateFlow<SettingsState?>(null)
                val page = launch { client.state.collect { shown.value = it } }
                block(shown)
                page.cancelAndJoin()
            }
        }
}

private suspend fun MutableStateFlow<SettingsState?>.await(isExpected: (SettingsState) -> Boolean) =
    checkNotNull(first { it != null && isExpected(it) })

private val SettingsState.title get() =
    pages
        ?.sections
        ?.single()
        ?.pages
        ?.single()
        ?.title

class DescribedSettingsTest :
    FunSpec({
        test("the description is shown from the device, the values only once the server has sent them") {
            val first = SettingsServer()
            first.open { shown ->
                shown.await { it.connection == SettingsConnection.READY }
                first.awaitStored(SETTING_PAGES_PATH)
            }

            with(SettingsServer(first.store)) {
                gate = CompletableDeferred()
                client.lastState().title shouldBe "Libraries"
                open { shown ->
                    val opened = shown.await { it.title != null }
                    opened.connection shouldBe SettingsConnection.LOADING
                    opened.values.shouldBeEmpty()
                    pages = pagesWith("Your libraries")
                    client.refresh()
                    shown.await { it.title == "Your libraries" }
                    gate.complete(Unit)
                    shown
                        .await { it.connection == SettingsConnection.READY }
                        .values
                        .getValue(DELAY)
                        .value shouldBe "2"
                }
            }
        }

        test("values are never stored") {
            with(SettingsServer()) {
                bodies["PUT $SETTING_VALUES_PATH"] =
                    json.encodeToString(SettingValues(mapOf(NETWORKS to SettingValue("10.9.9.9", text = "", version = "2"))))
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    client.save(listOf(SettingChange(NETWORKS, "10.9.9.9")))
                    awaitStored(SETTING_PAGES_PATH)
                }
                val keys = listOf(SETTING_PAGES_PATH, SETTING_VALUES_PATH).map { "CACHED:$it" }
                (store.read(keys[0]) != null) shouldBe true
                store.read(keys[1]).shouldBeNull()
                store.read("CACHED_REQUESTS").orEmpty() shouldNotContain SETTING_VALUES_PATH
            }
        }

        test("an unchanged description isn't sent again") {
            with(SettingsServer()) {
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    client.refresh()
                    while (count(SETTING_PAGES_PATH) < 2) delay(10)
                    val repeated = requests.last { it.url.encodedPath == SETTING_PAGES_PATH }
                    repeated.headers[HttpHeaders.IfNoneMatch] shouldBe "\"${pages.hashCode()}\""
                }
            }
        }

        test("changes of others appear at once, without inactive fields in between") {
            with(SettingsServer()) {
                val notifications = MutableSharedFlow<Notification>()
                core.cache.follow(notifications)
                notifications.subscriptionCount.first { it > 0 }
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    val connections = CopyOnWriteArrayList<SettingsConnection>()
                    val watching = launch { shown.collect { connections += checkNotNull(it).connection } }
                    values[DELAY] = SettingValue("5", text = "5 seconds", version = "2")
                    notifications.emit(Notification.SettingsChanged)
                    shown.await { it.values[DELAY]?.value == "5" }
                    watching.cancelAndJoin()
                    connections.toSet() shouldBe setOf(SettingsConnection.READY)
                    count(SETTING_PAGES_PATH) shouldBe 1
                }
            }
        }

        test("without a connection there is still the description, and the values return with it") {
            val first = SettingsServer()
            first.open { shown ->
                shown.await { it.connection == SettingsConnection.READY }
                first.awaitStored(SETTING_PAGES_PATH)
            }
            with(SettingsServer(first.store)) {
                isReachable = false
                open { shown ->
                    val offline = shown.await { it.connection == SettingsConnection.OFFLINE }
                    offline.title shouldBe "Libraries"
                    offline.values.shouldBeEmpty()
                    isReachable = true
                    client.refresh()
                    shown.await { it.connection == SettingsConnection.READY }
                    // What was known stays visible.
                    isReachable = false
                    client.refresh()
                    shown.await { it.connection == SettingsConnection.OFFLINE }.values.keys shouldContain DELAY
                }
            }
        }

        test("an older server doesn't have a description") {
            listOf(HttpStatusCode.NotFound, HttpStatusCode.Forbidden).forEach { status ->
                with(SettingsServer()) {
                    statuses["GET $SETTING_PAGES_PATH"] = status
                    statuses["GET $SETTING_VALUES_PATH"] = status
                    open { shown -> shown.await { it.connection == SettingsConnection.UNSUPPORTED }.pages.shouldBeNull() }
                }
            }
            with(SettingsServer()) {
                statuses["GET $SETTING_VALUES_PATH"] = HttpStatusCode.InternalServerError
                open { shown -> shown.await { it.connection == SettingsConnection.FAILED } }
            }
        }

        test("an answer that can't be read isn't a lost connection") {
            listOf("{" to "application/json", "<html></html>" to "text/html").forEach { (body, contentType) ->
                with(SettingsServer()) {
                    val call = "GET $SETTING_VALUES_PATH"
                    statuses[call] = HttpStatusCode.OK
                    bodies[call] = body
                    contentTypes[call] = contentType
                    open { shown ->
                        shown.await { it.connection != SettingsConnection.LOADING }.connection shouldBe SettingsConnection.FAILED
                    }
                }
            }
        }

        test("another user gets nothing of the one before") {
            with(SettingsServer()) {
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    gate = CompletableDeferred()
                    pages = pagesWith("Only for Bob")
                    core.sessionManager.signIn("bob")
                    shown.await { it.title == "Only for Bob" }.values.shouldBeEmpty()
                    gate.complete(Unit)
                    shown.await { it.connection == SettingsConnection.READY }
                }
                core.sessionManager.clear()
                client.lastState().pages.shouldBeNull()
            }
        }

        test("a saved value is shown at once, also when an older answer arrives after it") {
            with(SettingsServer()) {
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    val old = CompletableDeferred<Unit>()
                    gate = old
                    client.refresh()
                    while (count(SETTING_VALUES_PATH) < 2) delay(10)
                    gate = CompletableDeferred()
                    val saved = SettingValue("5", text = "5 seconds", version = "2")
                    bodies["PUT $SETTING_VALUES_PATH"] = json.encodeToString(SettingValues(mapOf(DELAY to saved)))
                    client.save(listOf(SettingChange(DELAY, "5", version = "1"))) shouldBe SettingsAnswer.Done(mapOf(DELAY to saved))
                    shown.await { it.values[DELAY] == saved }.values.keys shouldContain NETWORKS
                    val seen = CopyOnWriteArrayList<String?>()
                    val watching = launch(start = CoroutineStart.UNDISPATCHED) { shown.collect { seen += it?.values?.get(DELAY)?.value } }
                    values[DELAY] = saved
                    // The one that was asked before has the old value.
                    old.complete(Unit)
                    delay(200)
                    seen.toSet() shouldBe setOf("5")
                    gate.complete(Unit)
                    values[NETWORKS] = values.getValue(NETWORKS).copy(version = "2")
                    client.refresh()
                    shown.await { it.values[NETWORKS]?.version == "2" }
                    watching.cancelAndJoin()
                    seen.toSet() shouldBe setOf("5")
                }
                val request = requests.last { it.method == HttpMethod.Put }
                (request.body as TextContent).text shouldBe """{"changes":[{"id":"$DELAY","value":"5","values":null,"version":"1"}]}"""
                (request.headers[HttpHeaders.AcceptLanguage] != null) shouldBe true
            }
        }

        test("a refusal has its reasons and the values of somebody else") {
            with(SettingsServer()) {
                open { shown ->
                    shown.await { it.connection == SettingsConnection.READY }
                    statuses["PUT $SETTING_VALUES_PATH"] = HttpStatusCode.UnprocessableEntity
                    bodies["PUT $SETTING_VALUES_PATH"] =
                        """{"problems":[{"id":"$DELAY","reason":"TOO_NEW","text":"Enter 0 to 60 seconds."}]}"""
                    client
                        .save(listOf(SettingChange(DELAY, "61")))
                        .shouldBeInstanceOf<SettingsAnswer.Refused>()
                        .rejection.problems
                        .single()
                        .text shouldBe "Enter 0 to 60 seconds."

                    statuses["PUT $SETTING_VALUES_PATH"] = HttpStatusCode.Conflict
                    bodies["PUT $SETTING_VALUES_PATH"] =
                        """{"problems":[{"id":"$DELAY","reason":"CHANGED","text":"Changed on another device."}],""" +
                        """"values":{"$DELAY":{"value":"9","text":"9 seconds","version":"3"}}}"""
                    values[DELAY] = SettingValue("9", text = "9 seconds", version = "3")
                    client.save(listOf(SettingChange(DELAY, "5", version = "1"))).shouldBeInstanceOf<SettingsAnswer.Refused>()
                    shown.await { it.values[DELAY]?.value == "9" }

                    statuses["PUT $SETTING_VALUES_PATH"] = HttpStatusCode.Forbidden
                    val asked = count(SETTING_VALUES_PATH)
                    shouldThrow<AnyStreamClientException> { client.save(listOf(SettingChange(DELAY, "5"))) }
                    // It could have been saved, or the user can't see it any more.
                    while (count(SETTING_VALUES_PATH) == asked) delay(10)
                }
            }
        }

        test("a test sends what isn't saved") {
            with(SettingsServer()) {
                val path = "/api/settings/actions/trakt.test"
                bodies["POST $path"] = """{"isSuccessful":false,"text":"Trakt rejected the client ID."}"""
                val secret = SettingChange("scrobbling.trakt_id", "secret")
                client.runAction("trakt.test", listOf(secret)) shouldBe
                    SettingsAnswer.Done(SettingActionResult(false, "Trakt rejected the client ID."))
                (requests.single().body as TextContent).text shouldBe
                    """{"values":[{"id":"scrobbling.trakt_id","value":"secret","values":null,"version":null}]}"""
                "$secret" shouldNotContain "\"secret\""
                "$secret" shouldNotContain "=secret"
            }
        }

        test("whether advanced settings are shown is remembered on the device") {
            val store = InMemoryDataStore()
            SettingsPreferences(store).run {
                isAdvancedShown.value shouldBe false
                showAdvanced(true)
                isAdvancedShown.value shouldBe true
            }
            SettingsPreferences(store).isAdvancedShown.value shouldBe true
        }
    })
