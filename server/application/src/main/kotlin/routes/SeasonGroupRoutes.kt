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

import anystream.acquisition.wanted.SeasonGroupChoices
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.WantedVersionId
import anystream.models.api.ChooseGroupBody
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

private const val LONGEST_GROUP = 60

/** The release group whose episodes a season has. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class SeasonGroupRoutes(
    private val choices: SeasonGroupChoices,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                get("/wanted/{metadataId}/groups") {
                    val season = call.request.queryParameters["season"]?.let {
                        it.toIntOrNull() ?: return@get call.respond(UnprocessableEntity)
                    }
                    answerAcquisition { choices.find(MetadataId(call.parameters.getOrFail("metadataId")), season, access()) }
                }
                route("/wanted/versions/{versionId}/seasons/{season}/group") {
                    put {
                        val season = season() ?: return@put call.respond(NotFound)
                        val body = receiveAcquisitionBody<ChooseGroupBody>() ?: return@put
                        val group = body.group?.trim()
                        if (group != null && !isGroup(group)) return@put call.respond(UnprocessableEntity)
                        answerAcquisition {
                            choices.choose(versionId(), season, group, access())
                            NoContent
                        }
                    }
                    post("/replace") {
                        val season = season() ?: return@post call.respond(NotFound)
                        answerAcquisition {
                            choices.replaceOthers(versionId(), season, access())
                            NoContent
                        }
                    }
                }
            }
        }
    }

    private fun isGroup(text: String): Boolean = text.length in 1..LONGEST_GROUP && text.none(Char::isISOControl)

    private fun RoutingContext.versionId() = WantedVersionId(call.parameters.getOrFail("versionId"))

    private fun RoutingContext.season(): Int? = call.parameters.getOrFail("season").toIntOrNull()

    private suspend fun RoutingContext.access() = contentAccess(userAccessDao)
}
