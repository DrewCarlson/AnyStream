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

import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.WEBHOOK_NAME_LENGTH_MAX
import anystream.models.api.WEBHOOK_URL_LENGTH_MAX
import anystream.models.api.WebhookBody
import anystream.service.webhook.Webhooks
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.Url
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class WebhookRoutes(
    private val webhooks: Webhooks,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.ConfigureSystem) {
                route("/admin/webhooks") {
                    get { call.respond(webhooks.findAll()) }
                    post { receiveWebhook(isNew = true)?.let { call.respond(webhooks.create(it)) } }
                    route("/{id}") {
                        put { receiveWebhook(isNew = false)?.let { call.respond(if (webhooks.update(id(), it)) OK else NotFound) } }
                        delete { call.respond(if (webhooks.delete(id())) OK else NotFound) }
                        post("/test") { webhooks.test(id())?.let { call.respond(it) } ?: call.respond(NotFound) }
                    }
                }
            }
        }
    }

    private fun RoutingContext.id() = call.parameters.getOrFail("id")

    /** Answers itself and returns null when something is wrong with it. */
    private suspend fun RoutingContext.receiveWebhook(isNew: Boolean): WebhookBody? {
        val body = runCatching { call.receive<WebhookBody>() }.getOrNull()
        val name = body?.name.orEmpty().trim()
        val url = body?.url.orEmpty().trim()
        val problem = when {
            body == null -> {
                "The webhook isn't valid"
            }

            name.length !in 1..WEBHOOK_NAME_LENGTH_MAX -> {
                "The name is missing or too long"
            }

            url.length > WEBHOOK_URL_LENGTH_MAX || !WEB_ADDRESS.matches(url) || runCatching { Url(url) }.isFailure -> {
                "The address must start with http:// or https://"
            }

            body.events?.isEmpty() ?: isNew -> {
                "Choose at least one event"
            }

            else -> {
                return WebhookBody(name, url, body.events, body.isEnabled)
            }
        }
        call.respond(UnprocessableEntity, problem)
        return null
    }
}
