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
package anystream.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.ServerValidation
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HistoryEntry
import anystream.models.api.HomeRow
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.message
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.media.RatingModel
import anystream.presentation.pairing.PairingQuestion
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel.State
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.profile.DevicePairingScannerScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.SettingsSlots
import anystream.ui.settings.pages.page
import anystream.ui.settings.pages.screenGroup
import anystream.ui.settings.pages.settings
import anystream.ui.util.WindowSize
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val CODE_BUTTON = "Sign in with a QR code"
private const val ELSEWHERE = "This device is in another network."

private val loginModel = LoginScreenModel(
    serverUrl = "https://test.local",
    supportsPairing = true,
    serverValidation = ServerValidation.VALID,
    hasInternalAuth = true,
)

/** With all that can be above the play button. */
private val detailedModel = movieModel.copy(
    details = movieModel.details.copy(
        title = "A title that is so long that it needs several lines",
        facts = listOf("2020", "1 hr 52 min", "PG"),
        genres = listOf("Adventure", "Science Fiction", "Drama"),
        ratings = listOf(RatingModel("imdb", "8.1"), RatingModel("rottentomatoes", "90%")),
        tagline = "One line about it",
        overview = "Something happens. ".repeat(20),
        credits = listOf("Directed by Somebody", "Written by Somebody"),
    ),
)

private val epoch = Instant.fromEpochSeconds(0)

private val homeRows = (1..12).map { HomeRow("$it", "Row $it") }

private val entries = (1..12).map { number ->
    HistoryEntry(id = number, title = "Movie $number", metadataId = MetadataId("$number"), startedAt = epoch, watched = 5.minutes)
}

class WindowSizeTest :
    FunSpec({
        test("devices have the size that fits their width and height") {
            mapOf(
                "phone" to (DpSize(411.dp, 914.dp) to WindowSize.COMPACT),
                "small phone in landscape" to (DpSize(667.dp, 375.dp) to WindowSize.COMPACT),
                "phone in landscape" to (DpSize(914.dp, 411.dp) to WindowSize.MEDIUM),
                "TV" to (DpSize(960.dp, 540.dp) to WindowSize.MEDIUM),
                "iPad mini" to (DpSize(744.dp, 1133.dp) to WindowSize.MEDIUM),
                "unfolded phone" to (DpSize(852.dp, 883.dp) to WindowSize.EXPANDED),
                "large iPad" to (DpSize(1024.dp, 1366.dp) to WindowSize.EXPANDED),
                "iPad in landscape" to (DpSize(1194.dp, 834.dp) to WindowSize.LARGE),
                "iPad beside another app" to (DpSize(375.dp, 1194.dp) to WindowSize.COMPACT),
                "desktop" to (DpSize(1600.dp, 1200.dp) to WindowSize.LARGE),
            ).forEach { (device, expected) ->
                withClue(device) { WindowSize.of(expected.first) shouldBe expected.second }
            }
        }

        test("the list of the settings is beside its pages where there is room for both") {
            mapOf(
                DpSize(599.dp, 960.dp) to false,
                DpSize(600.dp, 960.dp) to true,
                DpSize(600.dp, 599.dp) to false,
                DpSize(600.dp, 600.dp) to true,
                // A phone in landscape.
                DpSize(914.dp, 411.dp) to false,
                DpSize(744.dp, 1133.dp) to true,
                DpSize(1600.dp, 1200.dp) to true,
            ).forEach { (window, expected) ->
                withClue(window) { WindowSize.hasListBeside(window) shouldBe expected }
            }
        }

        test("cards grow with the window, but not on TVs") {
            fun widthOfCard(
                width: Int,
                height: Int,
                isTelevision: Boolean = false,
            ) = window(width, height, isTelevision) { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use {
                it.firstCard.width
            }
            widthOfCard(390, 844) shouldBe 220f
            // Close to the width for the window, so that the last card in sight is cut off.
            listOf(744 to 280f, 1024 to 320f, 1194 to 360f).forEach { (width, expected) ->
                withClue(width) { (widthOfCard(width, 1366) in expected * 0.85f..expected * 1.15f).shouldBeTrue() }
            }
            // The one with the focus is larger.
            (widthOfCard(960, 540, isTelevision = true) in 193f..194f).shouldBeTrue()
        }

        test("the first row is in sight in every window") {
            listOf(390 to 844, 667 to 375, 852 to 883, 1194 to 834, 1600 to 1200).forEach { (width, height) ->
                window(width, height) { HomeScreen(featuredHomeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                    withClue("$width x $height") { (screen.firstCard.top < height - 80).shouldBeTrue() }
                }
            }
        }

        test("the play button is in sight in every window") {
            listOf(390 to 844, 667 to 375, 844 to 390, 600 to 960, 1194 to 834).forEach { (width, height) ->
                window(width, height) { MediaScreen(detailedModel, {}, {}, {}, {}) }.use { screen ->
                    // Without what the system draws over the window.
                    withClue("$width x $height") { (screen.boundsOf("Resume").bottom < height - 40).shouldBeTrue() }
                }
            }
        }

        test("the text of a title is only beside the poster when it fits there") {
            fun widthOfButton(width: Int) =
                window(width, 960) { MediaScreen(detailedModel, {}, {}, {}, {}) }.use { it.boundsOf("Resume").width }
            widthOfButton(600) shouldBe 480f
            widthOfButton(744) shouldBe 220f
        }

        mapOf<String, Pair<String, @Composable () -> Unit>>(
            "history" to ("Movie 2" to { HistoryScreen(HistoryScreenModel(entries), {}, {}) }),
            "home settings" to (
                "Row 1" to {
                    val home = settings(listOf(page("home", "Home screen", screenGroup("home.rows", "Rows"))))
                    val slots = SettingsSlots(home = HomeSettingsScreenModel.Loaded(homeRows))
                    SettingsPageScreen(SettingsPageScreenModel("home"), home, {}, onBackClick = null, slots = slots)
                }
            ),
        ).forEach { (name, screen) ->
            val (text, content) = screen
            test("the margins of the $name scroll too in large windows") {
                window(1194, 200, content = content).use {
                    val top = it.boundsOf(text).top
                    it.scrollAt(1150f, 150f)
                    (it.boundsOf(text).top < top).shouldBeTrue()
                }
            }
        }

        test("lists are in the middle of large windows") {
            fun startOfEntry(width: Int) =
                window(width, 844) { HistoryScreen(HistoryScreenModel(entries), {}, {}) }.use { it.boundsOf("Movie 2").left }
            startOfEntry(1600) - startOfEntry(390) shouldBe 72f + (1528 - 720) / 2
        }

        test("only a mouse shows the play button on a poster") {
            val button = "Play Film 1"
            window(1194, 834) { LibraryScreen(libraryModel, {}, {}, {}) }.use { screen ->
                screen.pointTo("Film 1", PointerType.Mouse)
                screen.names shouldContain button
                screen.pointTo("Film 2", PointerType.Mouse)
                screen.names shouldNotContain button
            }
            window(1194, 834) { LibraryScreen(libraryModel, {}, {}, {}) }.use { screen ->
                screen.pointTo("Film 1", PointerType.Touch)
                screen.names shouldNotContain button
            }
        }

        test("small windows show the code instead of the form") {
            var model by mutableStateOf(loginModel.copy(serverValidation = ServerValidation.INVALID))
            window(390, 844) { LoginScreen(model, {}) }.use { screen ->
                screen.names shouldNotContain CODE_BUTTON
                model = loginModel
                screen.advance(1.seconds)
                screen.names shouldNotContain "Scan to sign in"
                screen.click(CODE_BUTTON)
                screen.names shouldContain "Scan to sign in"
                screen.fields.size shouldBe 0
                screen.click("Back to sign in")
                screen.fields.size shouldBe 3
            }
        }

        test("small windows offer the code before a server is entered") {
            window(390, 844) { LoginScreen(LoginScreenModel(supportsPairing = true, nearbyCode = "code"), {}) }.use { screen ->
                screen.click(CODE_BUTTON)
                screen.names shouldContain "Scan to sign in"
                screen.click("Back to sign in")
                screen.fields.isNotEmpty().shouldBeTrue()
            }
        }

        test("the phone shows what it signs in, and says no without signing in") {
            val events = mutableListOf<String>()
            val name = "Living Room TV " + "with a very long name ".repeat(3)
            var question by mutableStateOf(
                PairingQuestion(
                    name = name,
                    client = "Android TV",
                    isElsewhere = false,
                    serverUrl = "https://test.local",
                    userName = "Drew",
                    isSigningIn = false,
                    onConfirm = { events += "confirm" },
                    onDecline = { events += "decline" },
                ),
            )
            window(390, 844) { DevicePairingScannerScreen(PairingScannerScreenModel(State.Asking(question))) }.use { screen ->
                screen.names shouldContain "It will be signed in to https://test.local as Drew."
                screen.names shouldContain "Android TV"
                // One line, however long the name is.
                screen.boundsOf(name).height shouldBeLessThan 40f
                screen.names shouldNotContain ELSEWHERE
                screen.click("Don't sign in")
                screen.click("Sign in")
                events shouldBe listOf("decline", "confirm")

                question = question.copy(isElsewhere = true, isSigningIn = true)
                screen.advance(1.seconds)
                screen.names shouldContain ELSEWHERE
            }
        }

        test("the page of another device says what it found and what went wrong") {
            var continued = 0
            var model by mutableStateOf(PairingScannerScreenModel(State.FoundNearby { continued++ }))
            window(390, 844) { DevicePairingScannerScreen(model) }.use { screen ->
                screen.click("Continue")
                continued shouldBe 1
                model = PairingScannerScreenModel(State.SignedIn("Living Room TV"))
                screen.advance(1.seconds)
                screen.names shouldContain "Living Room TV is signed in"
                model = PairingScannerScreenModel(State.Failed("This code has expired."))
                screen.advance(1.seconds)
                screen.names shouldContain "This code has expired."
            }
        }

        test("a small window explains why a code was refused") {
            val error = CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INVALID)
            var model by mutableStateOf(loginModel)
            window(390, 844) { LoginScreen(model, {}) }.use { screen ->
                screen.click(CODE_BUTTON)
                model = loginModel.copy(pairingExpired = true, loginError = error)
                screen.advance(1.seconds)
                screen.names shouldContain error.message
                screen.names shouldContain "New code"
            }
        }

        test("the error of the password isn't shown with the code") {
            val error = CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INVALID)
            window(390, 844) { LoginScreen(loginModel.copy(loginError = error), {}) }.use { screen ->
                screen.click(CODE_BUTTON)
                screen.names shouldNotContain error.message
                screen.click("Back to sign in")
                screen.names shouldContain error.message
            }
        }

        test("a code that expired behind the form is replaced when it is wanted") {
            var restarts = 0
            val model = loginModel.copy(pairingExpired = true, onRestartPairing = { restarts++ })
            window(390, 844) { LoginScreen(model, {}) }.use { it.click(CODE_BUTTON) }
            restarts shouldBe 1
        }

        test("the form returns when the server changes, and stays when the new one is found") {
            var model by mutableStateOf(loginModel)
            window(390, 844) { LoginScreen(model, {}) }.use { screen ->
                screen.click(CODE_BUTTON)
                model = loginModel.copy(serverValidation = ServerValidation.VALIDATING)
                screen.advance(1.seconds)
                screen.fields.isNotEmpty().shouldBeTrue()
                model = loginModel
                screen.advance(1.seconds)
                screen.fields.size shouldBe 3
            }
        }

        test("large windows show the code beside the form") {
            window(1024, 1366) { LoginScreen(loginModel, {}) }.use { screen ->
                screen.names shouldContain "Scan to sign in"
                screen.names shouldNotContain CODE_BUTTON
                screen.fields.size shouldBe 3
            }
        }

        test("screen readers start with the button to go back") {
            window(390, 844) { MediaScreen(movieModel, {}, {}, {}, {}) }.use { screen ->
                screen.node("Return to previous screen").config.getOrNull(SemanticsProperties.TraversalIndex) shouldBe -1f
            }
        }
    })

private val ScreenFixture.firstCard: Rect get() = boundsOf(names.first { it.startsWith("Watching 1") })

private fun window(
    width: Int,
    height: Int,
    isTelevision: Boolean = false,
    content: @Composable () -> Unit,
) = ScreenFixture(width, height, isTelevision = isTelevision, hasTabs = width >= 600, screens = mapOf("screen" to content))
