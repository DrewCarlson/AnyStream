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
package anystream.library.workers

import anystream.commands.LifecycleEvent
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Singleton fan-out for [LifecycleEvent]s emitted by workers. Subscribers are
 * exposed through [events]; producers call [emit].
 *
 * Plan §2.1. Workers emit per-media-link lifecycle events; the supervisor
 * surfaces them to the rest of the server.
 *
 * `replay = 0`: subscribers must use [kotlinx.coroutines.flow.onSubscription]
 * to await readiness before triggering events in tests.
 */
@SingleIn(ServerScope::class)
@Inject
class LifecyclePublisher {
    private val _events = MutableSharedFlow<LifecycleEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val events: SharedFlow<LifecycleEvent> = _events.asSharedFlow()

    suspend fun emit(event: LifecycleEvent) {
        _events.emit(event)
    }

    fun tryEmit(event: LifecycleEvent): Boolean = _events.tryEmit(event)
}
