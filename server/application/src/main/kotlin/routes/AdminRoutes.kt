package anystream.routes

import anystream.di.ServerScope
import anystream.models.Permission
import anystream.service.stats.ServerStatsService
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withPermission

/**
 * Read-only admin REST. The previous WebSocket endpoints under
 * `/ws/admin/` (sessions, activity, logs, stats) have been folded into
 * the unified `/api/ws/notifications` channel; this route now only
 * exposes the stats snapshot for one-shot fetches.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AdminRoutes(
    private val serverStatsService: ServerStatsService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    route("/admin") {
                        get("/stats") {
                            call.respond(serverStatsService.snapshot())
                        }
                    }
                }
            }
        }
    }
}
