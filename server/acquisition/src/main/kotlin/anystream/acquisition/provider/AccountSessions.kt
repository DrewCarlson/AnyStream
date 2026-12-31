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

import anystream.models.ReleaseProviderId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * One provider for each account, which keeps its cookies and tokens. Another one takes its place when the way to sign in changes. The
 * one before is closed after its last request.
 *
 * @param finish is called once after [close], when the last request has ended.
 */
internal class AccountSessions(
    private val create: (String, ReleaseProviderConfig) -> ReleaseProvider,
    private val finish: () -> Unit = {},
) : AutoCloseable {
    private class Session(
        val routeId: String,
        val config: ReleaseProviderConfig,
        val provider: ReleaseProvider,
    ) {
        var isReplaced = false

        /** How many requests use it. */
        val users = MutableStateFlow(0)

        fun fits(
            routeId: String,
            config: ReleaseProviderConfig,
        ): Boolean = this.routeId == routeId && this.config == config
    }

    private val sessions = mutableMapOf<ReleaseProviderId, Session>()

    /** Those that were replaced and are still used. */
    private val leaving = mutableMapOf<ReleaseProviderId, List<Session>>()
    private var isClosed = false
    private var isFinished = false

    /**
     * To find out what it can do. Only [use] it to ask the site. The present session stays with another [config], which can be older than
     * its own.
     */
    fun find(
        id: ReleaseProviderId,
        routeId: String,
        config: ReleaseProviderConfig,
    ): ReleaseProvider =
        synchronized(sessions) {
            val isOther = !isClosed && sessions[id]?.fits(routeId, config) == false
            if (isOther) create(routeId, config).also { it.close() } else open(id, routeId, config).provider
        }

    suspend fun <T> use(
        id: ReleaseProviderId,
        routeId: String,
        config: ReleaseProviderConfig,
        request: suspend (ReleaseProvider) -> T,
    ): T {
        val session = synchronized(sessions) { open(id, routeId, config).also { session -> session.users.update { it + 1 } } }
        try {
            return request(session.provider)
        } finally {
            synchronized(sessions) {
                session.users.update { it - 1 }
                if (session.isReplaced && session.users.value == 0) {
                    leaving.merge(id, listOf(session)) { present, ended -> (present - ended.toSet()).ifEmpty { null } }
                    session.provider.close()
                    finishIfUnused()
                }
            }
        }
    }

    /** Whether an account with this [config] already has its session, so that a test doesn't sign in once more. */
    fun has(
        id: ReleaseProviderId,
        routeId: String,
        config: ReleaseProviderConfig,
    ): Boolean = synchronized(sessions) { sessions[id]?.fits(routeId, config) == true }

    /** Ends the session of the account once nothing uses it anymore. */
    fun remove(id: ReleaseProviderId) {
        synchronized(sessions) { sessions.remove(id)?.let { leave(id, it) } }
    }

    /** Until nothing uses the account anymore. */
    suspend fun awaitUnused(id: ReleaseProviderId) {
        val present = synchronized(sessions) { listOfNotNull(sessions[id]) + leaving[id].orEmpty() }
        present.forEach { session -> session.users.first { it == 0 } }
    }

    /** No new ones are opened from then on. */
    override fun close() {
        synchronized(sessions) {
            isClosed = true
            sessions.keys.toList().forEach(::remove)
            finishIfUnused()
        }
    }

    private fun finishIfUnused() {
        if (!isClosed || isFinished || leaving.isNotEmpty()) return
        isFinished = true
        finish()
    }

    private fun open(
        id: ReleaseProviderId,
        routeId: String,
        config: ReleaseProviderConfig,
    ): Session {
        check(!isClosed) { "The server stops" }
        val present = sessions[id]
        if (present?.fits(routeId, config) == true) return present
        val next = Session(routeId, config, create(routeId, config))
        sessions[id] = next
        if (present != null) leave(id, present)
        return next
    }

    private fun leave(
        id: ReleaseProviderId,
        session: Session,
    ) {
        session.isReplaced = true
        if (session.users.value == 0) session.provider.close() else leaving.merge(id, listOf(session)) { present, new -> present + new }
    }
}
