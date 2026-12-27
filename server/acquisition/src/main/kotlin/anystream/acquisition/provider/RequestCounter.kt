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
package anystream.acquisition.provider

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Sees every request of a single question to a site, which can take several pages and attempts. All of them count for the limits
 * of the site.
 *
 * @param throwIfLimited when no more requests are allowed.
 * @param count isn't called for the first one, which was counted before.
 */
internal class RequestCounter(
    private val throwIfLimited: suspend () -> Unit,
    private val count: suspend () -> Unit,
) : AbstractCoroutineContextElement(RequestCounter) {
    private var hasStarted = false

    /** Why no more were allowed. The search library only sees a failed connection. */
    var refusal: ReleaseProviderException? = null
        private set

    suspend fun next() {
        if (hasStarted) {
            check()
            count()
        }
        hasStarted = true
    }

    suspend fun check() {
        try {
            throwIfLimited()
        } catch (e: ReleaseProviderException) {
            refusal = e
            throw e
        }
    }

    companion object Key : CoroutineContext.Key<RequestCounter>
}

/** Has to be called before each request to a site. Throws a [ReleaseProviderException] when no more are allowed. */
suspend fun countSiteRequest() {
    currentCoroutineContext()[RequestCounter]?.next()
}

/** Before waiting for another attempt that isn't allowed. */
internal suspend fun checkRequestLimit() {
    currentCoroutineContext()[RequestCounter]?.check()
}
