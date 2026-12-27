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
package anystream.client

import anystream.models.Permission
import anystream.models.api.ActivitySnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration.Companion.seconds

/** A new connection starts without the activity, for which the badge shouldn't disappear. */
private val RECONNECT_TIME = 3.seconds

/** What waits for those who manage the libraries. Null when it isn't known, or for others. */
data class Attention(
    val files: Int? = null,
    val reports: Int? = null,
) {
    /** For the badge of the server. */
    val count: Int get() = (files ?: 0) + (reports ?: 0)
}

/** Stays up to date as long as it is collected, any number of times. */
@OptIn(ExperimentalCoroutinesApi::class)
val AnyStreamClient.attention: Flow<Attention>
    get() = combine(user.user, user.permissions) { user, permissions ->
        user?.id to Permission.check(Permission.ManageCollection, permissions.orEmpty())
    }.distinctUntilChanged()
        .flatMapLatest { (_, isAllowed) ->
            if (isAllowed) {
                combine(filesToReview(activityStatus.snapshot), problems.openReports) { files, reports -> Attention(files, reports) }
            } else {
                flowOf(Attention())
            }
        }.distinctUntilChanged()

@OptIn(ExperimentalCoroutinesApi::class)
private fun filesToReview(activity: Flow<ActivitySnapshot?>): Flow<Int?> =
    flow {
        var isKnown = false
        activity
            .map { it?.attentionCount }
            .distinctUntilChanged()
            .transformLatest { count ->
                if (count == null && isKnown) delay(RECONNECT_TIME)
                isKnown = count != null
                emit(count)
            }.collect { emit(it) }
    }
