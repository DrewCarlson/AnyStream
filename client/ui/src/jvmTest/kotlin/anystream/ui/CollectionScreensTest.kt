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
package anystream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.AverageRating
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.VideoResolution
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.home.HomePin
import anystream.presentation.library.Paging
import anystream.ui.collection.CollectionScreen
import anystream.ui.collection.CollectionsScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private fun collection(
    name: String,
    type: CollectionType = CollectionType.CUSTOM,
) = MediaCollection(CollectionId(name), name, type, "About $name", size = 3, posterIds = listOf(MetadataId("a")))

class CollectionScreensTest :
    FunSpec({
        test("collections are chosen with the arrows") {
            val opened = mutableListOf<CollectionId>()
            val model = CollectionsScreenModel.Loaded(listOf("One", "Two").map(::collection), onCreate = { _, _ -> })
            ScreenFixture { CollectionsScreen(model, { opened += it }, {}) }.use { screen ->
                screen.focused shouldBe "One, 3 titles"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(CollectionId("Two"))
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "New collection"
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Create"
            }
            ScreenFixture { CollectionsScreen(model.copy(onCreate = null), {}, {}) }.use { it.names shouldNotContain "New collection" }
        }

        test("a collection starts at its play button, with the titles below") {
            var plays = 0
            var played: MediaLinkId? = null
            val model = CollectionScreenModel.Loaded(collection("Best"), libraryModel.cards, onPlay = { plays += 1 })
            ScreenFixture { CollectionScreen(model, { played = it }, {}, {}) }.use { screen ->
                screen.focused shouldBe "Play all"
                screen.press(Key.DirectionCenter)
                plays shouldBe 1
                screen.names shouldContain "60 titles"
                screen.names shouldNotContain "Collection options"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Film"
                screen.press(Key.DirectionCenter, holdFor = kotlin.time.Duration.parse("1s"))
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionCenter)
                played?.value.orEmpty() shouldStartWith "Film"
            }
            ScreenFixture { CollectionScreen(model.copy(cards = emptyList(), canEdit = true), {}, {}, {}) }.use {
                it.focused shouldBe "Collection options"
            }
        }

        test("everybody can show a collection on their home screen") {
            val changes = mutableListOf<Boolean>()
            val pin = HomePin(isPinned = false, onChange = { changes += it })
            val model = CollectionScreenModel.Loaded(collection("Best"), emptyList(), homePin = pin)
            ScreenFixture { CollectionScreen(model, {}, {}, {}) }.use { screen ->
                screen.focused shouldBe "Collection options"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Show on home"
                screen.names shouldNotContain "Delete"
                screen.press(Key.DirectionCenter)
                changes shouldBe listOf(true)
            }
        }

        test("a title is rated with the remote control") {
            val ratings = mutableListOf<Int?>()
            val model = movieModel.copy(
                personalRating = PersonalRating(7),
                onRate = { ratings += it },
                collections = listOf(collection("Best")),
            )
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.moveTo("More", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.moveTo("Your rating: 3.5", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "3.5 of 5 stars"
                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldBe "4.5 of 5 stars"
                screen.press(Key.DirectionCenter)
                ratings shouldBe listOf(9)
                screen.focused shouldBe "More"
            }
            ScreenFixture { MediaScreen(model.copy(personalRating = null, collections = emptyList()), {}, {}, {}, {}) }.use {
                it.click("More")
                it.names shouldNotContain "Rate"
                it.names shouldNotContain "Collections"
            }
        }

        test("a finger chooses half a star and can move to another one") {
            val ratings = mutableListOf<Int?>()
            val model = movieModel.copy(personalRating = PersonalRating(7), onRate = { ratings += it })
            listOf(0.24f to 0.24f, 0.31f to 0.31f, 0.1f to 0.95f).forEach { (from, to) ->
                ScreenFixture(isTelevision = false) { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                    screen.click("Your rating 3.5 of 5 stars")
                    screen.advance(1.seconds)
                    val stars = screen.nodes
                        .last {
                            it.config.getOrNull(
                                SemanticsProperties.ContentDescription,
                            ) == listOf("3.5 of 5 stars")
                        }.boundsInRoot
                    val start = Offset(stars.left + stars.width * from, stars.center.y)
                    screen.drag(start, stars.width * (to - from), holdFor = 100.milliseconds)
                    screen.names shouldNotContain "Remove rating"
                }
            }
            ratings shouldBe listOf(3, 4, 10)
        }

        test("the average of all users is shown in the details") {
            val details = movieModel.details.copy(averageRating = AverageRating(8.4, 3))
            val model = movieModel.copy(details = details, personalRating = PersonalRating(null))
            listOf(true, false).forEach { isTelevision ->
                ScreenFixture(isTelevision = isTelevision) { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                    screen.names shouldContain "Average rating 4.2 of 5 stars, 3 ratings"
                    screen.names.none { it.startsWith("Your rating") } shouldBe true
                    if (!isTelevision) {
                        screen.click("Average rating 4.2 of 5 stars, 3 ratings")
                        screen.names shouldContain "Not rated yet"
                    }
                }
            }
            ScreenFixture { MediaScreen(movieModel, {}, {}, {}, {}) }.use { screen ->
                screen.names.none { it.startsWith("Average") } shouldBe true
            }
        }

        test("letters at the side of a library lead to their titles") {
            val jumps = mutableListOf<Int>()
            val model = libraryModel.copy(letters = mapOf("A" to 0, "Z" to 59), onJumpTo = jumps::add)
            ScreenFixture { LibraryScreen(model, {}, {}, {}) }.use { screen ->
                screen.names shouldNotContain "Film 60"
                repeat(10) { if (screen.focused?.startsWith("Jump to") != true) screen.press(Key.DirectionRight) }
                if (screen.focused == "Jump to A") screen.press(Key.DirectionDown)
                screen.focused shouldBe "Jump to Z"
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Film 60"
                // It was there already.
                jumps shouldBe emptyList()
            }
            ScreenFixture { LibraryScreen(libraryModel, {}, {}, {}) }.use { screen ->
                screen.names.none { it.startsWith("Jump to") } shouldBe true
            }
        }

        test("the titles stay where they are when the letters come") {
            var model by mutableStateOf(libraryModel.copy(letters = null))
            ScreenFixture { LibraryScreen(model, {}, {}, {}) }.use { screen ->
                val before = screen.boundsOf("Film 3")
                model = model.copy(letters = mapOf("A" to 0, "Z" to 59))
                screen.advance(500.milliseconds)
                screen.names shouldContain "Jump to Z"
                screen.boundsOf("Film 3") shouldBe before
            }
        }

        test("a letter is still jumped to when loading more titles had failed before") {
            var model by mutableStateOf(
                libraryModel.copy(cards = libraryModel.cards.take(30), paging = Paging.FAILED, letters = mapOf("A" to 0, "Z" to 59)),
            )
            ScreenFixture { LibraryScreen(model, {}, {}, {}) }.use { screen ->
                repeat(10) { if (screen.focused?.startsWith("Jump to") != true) screen.press(Key.DirectionRight) }
                if (screen.focused == "Jump to A") screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                model = model.copy(paging = Paging.LOADING)
                screen.advance(100.milliseconds)
                model = model.copy(cards = libraryModel.cards, paging = Paging.COMPLETE)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Film 60"
            }
        }

        test("filters by what is in the files can be removed") {
            var query by mutableStateOf(LibraryQuery(isStarted = true, isHdr = true, audioLanguage = "eng"))
            ScreenFixture { LibraryScreen(libraryModel.copy(query = query, onQueryChange = { query = it }), {}, {}, {}) }.use { screen ->
                listOf("Started", "HDR", "Audio: English").forEach { screen.names shouldContain "Remove filter $it" }
                screen.press(Key.DirectionUp)
                repeat(10) { if (screen.focused != "Remove filter HDR") screen.press(Key.DirectionRight) }
                screen.press(Key.DirectionCenter)
                query shouldBe LibraryQuery(isStarted = true, audioLanguage = "eng")
            }
        }

        test("a library leads to its collections, which older servers don't have") {
            var opened: LibraryId? = null
            val query = LibraryQuery(minRating = 70, resolution = VideoResolution.UHD, addedWithin = 30)
            val filters = LibraryFilters(minRatings = listOf(70), hasCollections = true)
            val model = libraryModel.copy(filters = filters, query = query, onSaveAsCollection = {})
            ScreenFixture { LibraryScreen(model, {}, {}, {}, onCollectionsClick = { opened = it }) }.use { screen ->
                listOf("Score of 70% or better", "4K", "Added last month").forEach { screen.names shouldContain "Remove filter $it" }
                screen.names shouldContain "Save as collection"
                screen.press(Key.DirectionUp, times = 2)
                screen.moveTo("Collections", Key.DirectionLeft)
                screen.press(Key.DirectionCenter)
                opened shouldBe libraryModel.library.id
            }
            ScreenFixture { LibraryScreen(libraryModel, {}, {}, {}) }.use { it.names shouldNotContain "Collections" }
        }
    })
