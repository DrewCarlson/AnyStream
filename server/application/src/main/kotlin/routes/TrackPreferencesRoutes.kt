package anystream.routes

import anystream.data.UserSession
import anystream.db.TrackPreferencesDao
import anystream.di.ServerScope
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
        val audioLanguages = body?.audioLanguages?.normalized()
        val subtitleLanguages = body?.subtitleLanguages?.normalized()
        if (audioLanguages == null || subtitleLanguages == null) return call.respond(UnprocessableEntity)
        val preferences = body.copy(audioLanguages = audioLanguages, subtitleLanguages = subtitleLanguages)
        trackPreferencesDao.save(session.userId, preferences)
        call.respond(preferences)
    }

    /** Null when a language isn't known. */
    private fun List<String>.normalized(): List<String>? {
        return map { normalizeLanguage(it) ?: return null }.distinct()
    }
}
