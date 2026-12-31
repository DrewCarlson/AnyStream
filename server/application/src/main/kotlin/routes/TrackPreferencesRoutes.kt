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
package anystream.routes

import anystream.data.UserSession
import anystream.db.TrackPreferencesDao
import anystream.di.ServerScope
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.TrackPreferences
import anystream.models.normalizeLanguage
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** The audio and subtitle languages of the current user. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class TrackPreferencesRoutes(
    private val trackPreferencesDao: TrackPreferencesDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate {
                route("/track-preferences") {
                    get { getPreferences() }
                    put { updatePreferences() }
                }
            }
        }
    }

    suspend fun RoutingContext.getPreferences() {
        val session = checkNotNull(call.principal<UserSession>())
        call.respond(trackPreferencesDao.find(session.userId))
    }

    suspend fun RoutingContext.updatePreferences() {
        val session = checkNotNull(call.principal<UserSession>())
        val body = runCatching { call.receive<TrackPreferences>() }.getOrNull()
        val audioLanguages = body?.audioLanguages?.normalized(others = setOf(ORIGINAL_LANGUAGE))
        val subtitleLanguages = body?.subtitleLanguages?.normalized()
        if (audioLanguages == null || subtitleLanguages == null) return call.respond(UnprocessableEntity)
        val preferences = body.copy(audioLanguages = audioLanguages, subtitleLanguages = subtitleLanguages)
        trackPreferencesDao.save(session.userId, preferences)
        call.respond(preferences)
    }

    /** Null when a language isn't known. @param others what stands for a language. */
    private fun List<String>.normalized(others: Set<String> = emptySet()): List<String>? {
        return map { if (it in others) it else normalizeLanguage(it) ?: return null }.distinct()
    }
}
