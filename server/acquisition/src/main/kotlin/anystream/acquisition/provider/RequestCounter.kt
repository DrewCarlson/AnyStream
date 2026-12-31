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
 * of the site, pages as searches and only files as downloads.
 *
 * @param isDownload whether a file is wanted. Otherwise the first page was counted before.
 * @param throwIfLimited when no more searches or downloads are allowed.
 */
internal class RequestCounter(
    private val isDownload: Boolean,
    private val throwIfLimited: suspend (isDownload: Boolean) -> Unit,
    private val count: suspend (isDownload: Boolean) -> Unit,
) : AbstractCoroutineContextElement(RequestCounter) {
    /** Whether the site was asked something already. */
    var hasAsked = false
        private set

    /** Why no more were allowed. The search library only sees a failed connection. */
    var refusal: ReleaseProviderException? = null
        private set

    suspend fun next(isFile: Boolean) {
        if (isDownload || hasAsked) {
            check(isFile)
            count(isFile)
        }
        hasAsked = true
    }

    suspend fun check(isFile: Boolean) {
        try {
            throwIfLimited(isFile)
        } catch (e: ReleaseProviderException) {
            refusal = e
            throw e
        }
    }

    companion object Key : CoroutineContext.Key<RequestCounter>
}

/**
 * Has to be called before each request to a site. Throws a [ReleaseProviderException] when no more are allowed.
 *
 * @param isFile whether it's for the file of a release, which is the only thing that counts as a download.
 */
suspend fun countSiteRequest(isFile: Boolean = false) {
    currentCoroutineContext()[RequestCounter]?.next(isFile)
}

/** Before waiting for another page that isn't allowed. */
internal suspend fun checkRequestLimit() {
    currentCoroutineContext()[RequestCounter]?.check(isFile = false)
}

/** Whether this question has asked the site already, so that the next request has to wait. */
internal suspend fun hasAskedSite(): Boolean = currentCoroutineContext()[RequestCounter]?.hasAsked == true

/** A release is only loaded with it when no thanks could have been posted for it before, which can change while the request waits. */
internal class FirstTry : AbstractCoroutineContextElement(FirstTry) {
    companion object Key : CoroutineContext.Key<FirstTry>
}
