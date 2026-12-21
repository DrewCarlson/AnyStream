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
package anystream.screens.settings.sections

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoadedTest {
    @Test
    fun anOlderAnswerDoesNotReplaceANewerOne() =
        runTest {
            val answers = List(2) { CompletableDeferred<String>() }
            var loads = 0
            val loaded = Loaded { answers[loads++].await() }
            repeat(2) { launch { loaded.load() } }
            runCurrent()
            answers[1].complete("new")
            runCurrent()
            assertEquals("new", loaded.value)
            assertTrue(loaded.isLoading)
            answers[0].completeExceptionally(IllegalStateException())
            runCurrent()
            assertEquals("new", loaded.value)
            assertFalse(loaded.hasFailed)
            assertFalse(loaded.isLoading)
        }
}
