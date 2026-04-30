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
