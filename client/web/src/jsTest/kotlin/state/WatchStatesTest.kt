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
package anystream.state

import anystream.components.ContextMenuItem
import anystream.components.cardMenu
import anystream.models.MetadataId
import anystream.models.UserMediaState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class WatchStatesTest {
    private val movie = MetadataId("movie")
    private val show = MetadataId("show")
    private val inProgress = UserMediaState(progress = 0.4f)
    private val requests = mutableListOf<String>()
    private val messages = mutableListOf<String>()
    private var answer = CompletableDeferred<Unit>()
    private var changedCount = 0
    private val undos = mutableListOf<Pair<String, () -> Unit>>()

    private fun TestScope.states() =
        WatchStates(
            scope = this,
            sendWatched = { id, isWatched ->
                requests += "$id $isWatched"
                answer.await()
            },
            sendRemoval = { id ->
                requests += "remove $id"
                answer.await()
            },
            onFailed = messages::add,
            onChanged = { changedCount++ },
            sendRestore = { id -> requests += "restore $id" },
            onRemoved = { title, undo -> undos += title to undo },
        ).apply { update(mapOf(movie to inProgress, show to UserMediaState(unwatchedCount = 3))) }

    private fun List<ContextMenuItem>.labels() = map { (it as ContextMenuItem.Action).label }

    @Test
    fun showsAChangeBeforeTheServerAnswers() =
        runTest {
            val states = states()
            states.setWatched(movie, "Movie", true)
            assertTrue(states[movie]!!.isWatched)
            assertNull(states[movie]!!.progress)
            states.setWatched(show, "Show", true)
            assertEquals(0, states[show]!!.unwatchedCount)

            // Loaded before the server knew about the change
            states.update(mapOf(movie to inProgress))
            assertTrue(states[movie]!!.isWatched)

            answer.complete(Unit)
            runCurrent()
            assertEquals(2, changedCount)
            val saved = UserMediaState(watchedAt = Instant.fromEpochSeconds(1))
            // Another page of the list tells nothing about it.
            states.update(mapOf(movie to inProgress, show to UserMediaState(unwatchedCount = 3)))
            assertTrue(states[movie]!!.isWatched)
            states.update(mapOf(movie to saved))
            states.settle()
            assertEquals(saved, states[movie])
            assertFalse(states.isChanged(movie))
        }

    @Test
    fun undoesAFailedChangeWithAMessage() =
        runTest {
            val states = states()
            states.removeFromWatching(movie, "Movie")
            assertTrue(states.isChanged(movie))
            answer.completeExceptionally(IllegalStateException())
            runCurrent()
            assertEquals(inProgress, states[movie])
            assertFalse(states.isChanged(movie))
            assertEquals(listOf("Couldn't remove Movie"), messages)
            assertEquals(0, changedCount)
        }

    @Test
    fun bringsBackWhatWasRemoved() =
        runTest {
            val states = states()
            states.removeFromWatching(movie, "Movie")
            runCurrent()
            assertEquals(emptyList(), undos)
            answer.complete(Unit)
            runCurrent()
            val (title, undo) = undos.single()
            assertEquals("Movie", title)
            undo()
            runCurrent()
            assertEquals(listOf("remove movie", "restore movie"), requests)
            assertEquals(2, changedCount)
        }

    @Test
    fun sendsChangesOfOneTitleInOrder() =
        runTest {
            val states = states()
            states.setWatched(movie, "Movie", true)
            states.setWatched(movie, "Movie", false)
            runCurrent()
            assertEquals(listOf("movie true"), requests)
            answer.completeExceptionally(IllegalStateException())
            answer = CompletableDeferred(Unit)
            runCurrent()
            assertEquals(listOf("movie true", "movie false"), requests)
            // The failure of the first must not undo the second.
            assertEquals(UserMediaState(), states[movie])
        }

    @Test
    fun marksWhatBelongsToATitleWithOneRequest() =
        runTest {
            val states = states()
            val season = MetadataId("season")
            states.setWatched(show, "Show", true, affected = setOf(show, season, movie))
            runCurrent()
            assertEquals(listOf("show true"), requests)
            assertEquals(setOf(show, season, movie), states.changed.toSet())
            assertEquals(0, states[show]!!.unwatchedCount)
            assertNull(states[season]!!.unwatchedCount)
            assertTrue(states[season]!!.isWatched)

            // Only what was not changed again is undone.
            states.setWatched(movie, "Movie", false)
            answer.completeExceptionally(IllegalStateException())
            answer = CompletableDeferred(Unit)
            runCurrent()
            assertEquals(3, states[show]!!.unwatchedCount)
            assertNull(states[season])
            assertEquals(UserMediaState(), states[movie])
        }

    @Test
    fun undoesOnlyTheTitlesThatTheServerRefused() =
        runTest {
            val states = states()
            states.setWatched(setOf(movie, show), true) {
                answer.await()
                setOf(movie)
            }
            assertTrue(states[movie]!!.isWatched)
            assertEquals(0, states[show]!!.unwatchedCount)
            answer.complete(Unit)
            runCurrent()
            assertEquals(inProgress, states[movie])
            assertTrue(states[show]!!.isWatched)
            assertEquals(listOf("Couldn't mark 1 title as watched"), messages)
            assertEquals(1, changedCount)
        }

    @Test
    fun undoesAllTitlesWhenTheRequestFails() =
        runTest {
            val states = states()
            states.setWatched(setOf(movie, show), false) { error("offline") }
            assertEquals(UserMediaState(), states[movie])
            runCurrent()
            assertEquals(inProgress, states[movie])
            assertEquals(3, states[show]!!.unwatchedCount)
            assertEquals(listOf("Couldn't mark 2 titles as unwatched"), messages)
            assertEquals(0, changedCount)
        }

    @Test
    fun keepsTheCountOfAnUnwatchedShow() =
        runTest {
            val states = states()
            states.setWatched(show, "Show", false)
            assertEquals(UserMediaState(unwatchedCount = 3), states[show])
            // How many it will be is only known by the server.
            states.setWatched(show, "Show", true)
            states.setWatched(show, "Show", false)
            assertFalse(states[show]!!.isWatched)
            answer.complete(Unit)
        }

    @Test
    fun offersOnlyWhatIsPossible() =
        runTest {
            val states = states()
            assertEquals(
                listOf("Mark as watched", "Mark as unwatched", "Remove from Continue watching"),
                states.cardMenu(movie, "Movie", movie, "Continue watching").labels(),
            )
            assertEquals(
                listOf("Start over", "Mark as watched", "Mark as unwatched"),
                states.cardMenu(movie, "Movie", onStartOver = {}).labels(),
            )
            assertEquals(listOf("Mark as watched"), states.cardMenu(show, "Show").labels())
            states.update(mapOf(movie to UserMediaState(), show to UserMediaState(unwatchedCount = 3, isPartlyWatched = true)))
            assertEquals(listOf("Mark as watched"), states.cardMenu(movie, "Movie").labels())
            assertEquals(listOf("Mark as watched", "Mark as unwatched"), states.cardMenu(show, "Show").labels())
            states.update(mapOf(show to UserMediaState(unwatchedCount = 0)))
            assertEquals(listOf("Mark as unwatched"), states.cardMenu(show, "Show").labels())
            // Older servers send no states and can't change them.
            states.update(emptyMap())
            assertEquals(emptyList(), states.cardMenu(movie, "Movie", movie, "Continue watching"))
            assertEquals(listOf("Go to show"), states.cardMenu(show, "Show", show, "Next up") {}.labels())
        }
}
