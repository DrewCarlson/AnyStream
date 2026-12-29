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
import anystream.models.UserId
import anystream.models.api.Notification
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Duration.Companion.seconds

private val RETRY_START = 3.seconds
private val RETRY_MAX = 30.seconds
private val FINAL_ANSWERS = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound)

/** Emits once at the start, after each change and after a new connection. */
internal fun Flow<Notification>.changesOf(isChange: (Notification) -> Boolean): Flow<Unit> =
    filter { isChange(it) || it is Notification.SessionReady || it is Notification.ResyncRequired }
        .map { }
        .onStart { emit(Unit) }

/**
 * Loads something of whoever is signed in after each of the [changes], until it is cancelled.
 *
 * @param onUser before anything of this user is loaded.
 * @param refresh returns false when it's worth another try. What was known stays meanwhile.
 */
internal suspend fun AnyStreamApiCore.keepUpToDate(
    changes: Flow<Unit>,
    onUser: (UserId?) -> Unit,
    refresh: suspend () -> Boolean,
) {
    sessionManager.userFlow
        .map { it?.id }
        .distinctUntilChanged()
        .collectLatest { userId ->
            onUser(userId)
            if (userId == null) return@collectLatest
            changes.conflate().collect {
                var pause = RETRY_START
                while (!refresh()) {
                    delay(pause)
                    pause = minOf(pause * 2, RETRY_MAX)
                }
            }
        }
}

/**
 * Hands what [load] returns to [replace], unless somebody else has signed in meanwhile.
 *
 * @return false when it's worth another try.
 */
internal suspend fun <T> AnyStreamApiCore.refreshOwn(
    load: suspend (UserId?) -> T,
    replace: (T) -> Unit,
): Boolean {
    val userId = sessionManager.fetchUser()?.id
    val own = try {
        load(userId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Older servers don't know them, and answer with the web client.
        return e is NoTransformationFoundException || (e as? AnyStreamClientException)?.response?.status in FINAL_ANSWERS
    }
    if (sessionManager.fetchUser()?.id == userId) replace(own)
    return true
}
