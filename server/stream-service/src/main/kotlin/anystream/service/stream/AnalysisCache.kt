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
package anystream.service.stream

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Remembers the last [maxSize] results of slow work, and lets callers that need the same one at once wait for it.
 *
 * @param canKeep whether a result is remembered. What was thrown never is.
 */
internal class AnalysisCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val canKeep: (V) -> Boolean = { true },
) {
    private inner class Analysis {
        val lock = Mutex()
        var result: V? = null
    }

    private val analyses = object : LinkedHashMap<K, Analysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Analysis>): Boolean = size > maxSize
    }

    /**
     * When the caller that runs [analyze] fails or is cancelled, the next one that waits runs its own.
     *
     * @param key null when the result must not be remembered.
     */
    suspend fun find(
        key: K?,
        analyze: suspend () -> V,
    ): V {
        if (key == null) return analyze()
        val analysis = synchronized(analyses) { analyses.getOrPut(key) { Analysis() } }
        return analysis.lock.withLock {
            analysis.result ?: analyze().also { if (canKeep(it)) analysis.result = it }
        }
    }
}
