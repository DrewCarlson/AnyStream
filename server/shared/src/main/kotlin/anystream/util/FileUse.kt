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
package anystream.util

import kotlinx.coroutines.CompletableDeferred

/**
 * Readers may run concurrently and call each other. A rename never waits on readers (which may themselves
 * need title locks). Readers arriving during the short disk change resume after paths have been committed.
 */
class FileUse {
    private var readers = 0
    private var writer: CompletableDeferred<Unit>? = null

    suspend fun <T> usingFiles(action: suspend () -> T): T {
        while (true) {
            val previous = synchronized(this) { writer.also { if (it == null) readers++ } } ?: break
            previous.await()
        }
        try {
            return action()
        } finally {
            synchronized(this) { readers-- }
        }
    }

    suspend fun <T : Any> tryExclusive(action: suspend () -> T): T? {
        val done = CompletableDeferred<Unit>()
        synchronized(this) {
            if (readers != 0 || writer != null) return null
            writer = done
        }
        try {
            return action()
        } finally {
            synchronized(this) { writer = null }
            done.complete(Unit)
        }
    }
}
