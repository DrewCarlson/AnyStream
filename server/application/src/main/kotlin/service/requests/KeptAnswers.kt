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
package anystream.service.requests

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Keeps the last [maxSize] answers of a slow service for the [lifetime]. Whoever asks the same at once waits for one of them. */
internal class KeptAnswers<K : Any, V : Any>(
    private val maxSize: Int,
    private val lifetime: Duration,
    private val clock: Clock,
) {
    private class Answer<V : Any>(
        val value: V,
        val time: Instant,
    )

    private inner class Question {
        val lock = Mutex()

        @Volatile
        var answer: Answer<V>? = null

        fun findValue(): V? = answer?.takeIf { clock.now() - it.time in Duration.ZERO..<lifetime }?.value
    }

    private val questions = object : LinkedHashMap<K, Question>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Question>): Boolean = size > maxSize
    }

    operator fun contains(key: K): Boolean = synchronized(questions) { questions[key] }?.findValue() != null

    /** What [ask] throws isn't kept. */
    suspend fun find(
        key: K,
        ask: suspend () -> V,
    ): V {
        val question = synchronized(questions) { questions.getOrPut(key) { Question() } }
        question.findValue()?.let { return it }
        return question.lock.withLock {
            question.findValue() ?: ask().also { question.answer = Answer(it, clock.now()) }
        }
    }
}
