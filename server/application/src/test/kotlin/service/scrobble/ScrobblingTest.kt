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
package anystream.service.scrobble

import anystream.db.QueuedScrobble
import anystream.db.ScrobbleDao
import anystream.db.ScrobbleTitle
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.SCROBBLE_ACCOUNT
import anystream.db.tables.references.SETTING
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLoginState
import anystream.models.api.ScrobbleService.LASTFM
import anystream.models.api.ScrobbleService.LISTENBRAINZ
import anystream.models.api.ScrobbleService.TRAKT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseQueryString
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val DEVICE_CODE =
    """{"device_code":"device","user_code":"ABCD","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}"""
private const val USER_SETTINGS = """{"user":{"username":"lea"}}"""

private fun tokens(
    access: String,
    createdAt: Instant = Clock.System.now(),
) = """{"access_token":"$access","token_type":"bearer","expires_in":86400,"refresh_token":"refresh-$access",""" +
    """"scope":"public","created_at":${createdAt.epochSeconds}}"""

class ScrobblingTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ ScrobbleDao(db) })
        val folder = tempdir().toPath()
        val requests = CopyOnWriteArrayList<HttpRequestData>()
        var answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { respond("") }
        val http by bindForTest({
            val engine = MockEngine { request ->
                requests += request
                answer(request)
            }
            ScrobbleHttp(HttpClient(engine))
        })
        val scrobbling by bindForTest({
            val settings = SettingsDao(db)
            Scrobbling(dao, CredentialsVault(folder), ListenBrainz(http), LastFm(http, settings), Trakt(http, settings))
        })

        beforeTest {
            requests.clear()
            answer = { respond("") }
        }

        fun saveKeys() {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "key")
                .where(SETTING.KEY.startsWith("scrobbling."))
                .execute()
        }

        suspend fun HttpRequestData.text() = body.toByteArray().decodeToString()

        test("services with keys are hidden until an administrator has entered them") {
            val user = library.addUser("user")
            scrobbling.findConnections(user) shouldBe listOf(ScrobbleConnection(LISTENBRAINZ))
            scrobbling.startLogin(user, TRAKT).shouldBeNull()
            saveKeys()
            scrobbling.findConnections(user) shouldBe listOf(TRAKT, LASTFM, LISTENBRAINZ).map { ScrobbleConnection(it) }
            scrobbling.startLogin(user, LISTENBRAINZ).shouldBeNull()
        }

        test("a token of ListenBrainz is checked and stored encrypted") {
            val user = library.addUser("user")
            answer = { respond("""{"code":200,"message":"Token invalid.","valid":false}""") }
            scrobbling.connect(user, LISTENBRAINZ, "wrong").shouldNotBeNull() shouldContain "rejected this token"
            answer = { throw IOException("https://api.listenbrainz.org?token=wrong") }
            scrobbling.connect(user, LISTENBRAINZ, "wrong").shouldNotBeNull() shouldNotContain "wrong"
            scrobbling.connect(user, TRAKT, "token").shouldNotBeNull()
            answer = { respond("""{"code":200,"valid":true,"user_name":"lea"}""") }
            scrobbling.connect(user, LISTENBRAINZ, "private-token").shouldBeNull()

            requests.last().headers[HttpHeaders.Authorization] shouldBe "Token private-token"
            scrobbling.findConnections(user) shouldBe listOf(ScrobbleConnection(LISTENBRAINZ, "lea"))
            dao.findAccounts(user).single().toString() shouldNotContain "private-token"
        }

        test("Trakt is connected with a code, which only the user who asked for it can finish") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            saveKeys()
            var status = HttpStatusCode.BadRequest
            answer = { request ->
                when (request.url.encodedPath) {
                    "/oauth/device/code" -> respond(DEVICE_CODE)
                    "/oauth/device/token" -> respond(tokens("one"), status)
                    else -> respond(USER_SETTINGS)
                }
            }
            val login = scrobbling.startLogin(user, TRAKT).shouldNotBeNull()
            login.code shouldBe "ABCD"
            login.toString() shouldNotContain "device"
            scrobbling.checkLogin(other, login.id) shouldBe ScrobbleLoginState.ENDED
            scrobbling.checkLogin(user, login.id) shouldBe ScrobbleLoginState.WAITING
            status = HttpStatusCode.OK
            scrobbling.checkLogin(user, login.id) shouldBe ScrobbleLoginState.CONNECTED
            scrobbling.checkLogin(user, login.id) shouldBe ScrobbleLoginState.ENDED
            scrobbling.findConnections(user).first().accountName shouldBe "lea"

            val refused = scrobbling.startLogin(other, TRAKT).shouldNotBeNull()
            status = HttpStatusCode(418, "Denied")
            scrobbling.checkLogin(other, refused.id) shouldBe ScrobbleLoginState.ENDED
            scrobbling
                .findConnections(other)
                .first()
                .accountName
                .shouldBeNull()
        }

        test("Last.fm is connected on its page") {
            val user = library.addUser("user")
            saveKeys()
            var session = """{"error":14,"message":"Unauthorized Token"}"""
            answer = { request ->
                val method = parseQueryString(request.text())["method"]
                respond(if (method == "auth.getToken") """{"token":"abc"}""" else session)
            }
            val login = scrobbling.startLogin(user, LASTFM).shouldNotBeNull()
            login.url shouldBe "https://www.last.fm/api/auth/?api_key=key&token=abc"
            scrobbling.checkLogin(user, login.id) shouldBe ScrobbleLoginState.WAITING
            session = """{"session":{"name":"lea","key":"private","subscriber":0}}"""
            scrobbling.checkLogin(user, login.id) shouldBe ScrobbleLoginState.CONNECTED
            scrobbling.findConnections(user).single { it.service == LASTFM }.accountName shouldBe "lea"
        }

        test("what waits is kept until the service has accepted it") {
            val user = library.addUser("user")
            val watched = WatchedMediaDao(db)
            saveKeys()
            dao.connect(user, TRAKT, "lea", CredentialsVault(folder).encrypt(tokens("old", createdAt = Clock.System.now() - 48.hours)))
            watched.markWatched(user, library.addMovie("movie"))

            answer = { throw IOException("offline") }
            scrobbling.sendWaiting()
            scrobbling.findConnections(user).first().run {
                waiting shouldBe 1
                problem.shouldNotBeNull() shouldContain "Couldn't reach"
                isRejected shouldBe false
            }
            requests.clear()
            // It isn't time yet.
            scrobbling.sendWaiting()
            requests.shouldBeEmpty()

            db.update(SCROBBLE_ACCOUNT).set(SCROBBLE_ACCOUNT.RETRY_AT, Clock.System.now() - 1.minutes).execute()
            answer = { request -> respond(if (request.url.encodedPath == "/oauth/token") tokens("new") else "{}") }
            scrobbling.sendWaiting()
            scrobbling.findConnections(user).first() shouldBe ScrobbleConnection(TRAKT, "lea")
            requests.map { it.url.encodedPath } shouldBe listOf("/oauth/token", "/sync/history")
            requests.last().headers[HttpHeaders.Authorization] shouldBe "Bearer new"

            watched.markWatched(user, library.addMovie("another"))
            answer = { respond("", HttpStatusCode.Unauthorized) }
            scrobbling.sendWaiting()
            scrobbling.findConnections(user).first().run {
                waiting shouldBe 1
                isRejected shouldBe true
            }
        }

        test("a title that is refused doesn't hold up the others") {
            val user = library.addUser("user")
            val watched = WatchedMediaDao(db)
            saveKeys()
            dao.connect(user, TRAKT, "lea", CredentialsVault(folder).encrypt(tokens("one")))
            listOf("good", "bad").forEach { watched.markWatched(user, library.addMovie(it)) }
            val accepted = mutableListOf<String>()
            answer = { request ->
                val text = request.text()
                if ("bad" in text) {
                    respond("", HttpStatusCode.UnprocessableEntity)
                } else {
                    accepted += text
                    respond("{}")
                }
            }
            scrobbling.sendWaiting()
            accepted.single() shouldContain "good"
            scrobbling.findConnections(user).first() shouldBe ScrobbleConnection(TRAKT, "lea")
        }

        test("tracks are sent in the format of each service") {
            val playedAt = Instant.fromEpochSeconds(1_700_000_000)
            val track = ScrobbleTitle.Track("Title", "Artist", "Album", "Band", number = 2, duration = 200.seconds)
            val scrobbles = listOf(QueuedScrobble(1, track, playedAt), QueuedScrobble(2, track.copy(duration = 20.seconds), playedAt))
            answer = { respond("""{"status":"ok"}""") }
            ListenBrainz(http).send("token", scrobbles.take(1))
            requests.last().text() shouldBe
                """{"listen_type":"single","payload":[{"listened_at":1700000000,"track_metadata":{"artist_name":"Artist",""" +
                """"track_name":"Title","release_name":"Album","additional_info":{"media_player":"AnyStream",""" +
                """"submission_client":"AnyStream","tracknumber":2,"duration_ms":200000}}}]}"""

            saveKeys()
            val lastFm = LastFm(http, SettingsDao(db))
            lastFm.send("session", scrobbles)
            val form = parseQueryString(requests.last().text())
            form["track[0]"] shouldBe "Title"
            form["timestamp[0]"] shouldBe "1700000000"
            form["track[1]"].shouldBeNull()
            val signed = form.names().filter { it != "api_sig" && it != "format" }.associateWith { form[it]!! }
            form["api_sig"] shouldBe signLastFm(signed, "key")

            answer = { respond("""{"error":9,"message":"Invalid session key"}""", HttpStatusCode.Forbidden) }
            shouldThrow<ScrobbleException> { lastFm.send("session", scrobbles) }.reason shouldBe ScrobbleException.Reason.LOGIN
        }

        test("episodes are sent below their show") {
            val playedAt = Instant.parse("2026-01-01T00:00:00Z")
            val show = ScrobbleTitle.Movie("Show", 2020, tmdbId = 5)
            val scrobbles = listOf(1 to 1, 1 to 2, 2 to 1).mapIndexed { index, (season, number) ->
                QueuedScrobble(index, ScrobbleTitle.Episode(show, season, number), playedAt)
            }

            fun episode(number: Int) = """{"number":$number,"watched_at":"2026-01-01T00:00:00Z"}"""
            createHistory(scrobbles).toString() shouldBe
                """{"movies":[],"shows":[{"title":"Show","year":2020,"ids":{"tmdb":5},"seasons":[""" +
                """{"number":1,"episodes":[${episode(1)},${episode(2)}]},{"number":2,"episodes":[${episode(1)}]}]}]}"""
        }

        test("credentials can only be read with the key") {
            val vault = CredentialsVault(folder)
            val text = vault.encrypt("secret")
            text shouldNotBe vault.encrypt("secret")
            CredentialsVault(folder).decrypt(text) shouldBe "secret"
            vault.decrypt("nonsense").shouldBeNull()
            folder.listDirectoryEntries().single().deleteExisting()
            CredentialsVault(folder).decrypt(text).shouldBeNull()
        }

        test("the time until the next attempt grows up to a limit") {
            waitAfter(0) shouldBe 1.minutes
            waitAfter(3) shouldBe 8.minutes
            waitAfter(100) shouldBe 6.hours
        }
    })
