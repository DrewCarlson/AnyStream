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

import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicySetupBody
import anystream.models.api.ReleasePolicy
import anystream.models.api.SaveAssignmentsBody
import anystream.models.api.SavePolicyBody
import anystream.models.api.TitlePolicy
import anystream.service.acquisition.InvalidPolicyException
import anystream.service.acquisition.Policies
import anystream.service.acquisition.PolicyChange
import anystream.service.acquisition.PolicySetups
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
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

/** Which releases are chosen, for all titles and for a single one. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PolicyRoutes(
    private val policies: Policies,
    private val setups: PolicySetups,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                get("/policies") { call.respond(policies.findAll()) }
                route("/wanted/{metadataId}/policy") {
                    get { answerAcquisition { policies.findTitle(metadataId(), contentAccess(userAccessDao)) } }
                    put {
                        val body = receiveAcquisitionBody<TitlePolicy>() ?: return@put
                        answerAcquisition {
                            policies.updateTitle(metadataId(), body, contentAccess(userAccessDao))
                            NoContent
                        }
                    }
                }
            }
            withPermission(Permission.ConfigureSystem) {
                route("/policies") { configure() }
            }
        }
    }

    private fun Route.configure() {
        post {
            val body = receiveAcquisitionBody<SavePolicyBody>() ?: return@post
            answer {
                policies.create(body)
                NoContent
            }
        }
        put("/assignments") {
            val body = receiveAcquisitionBody<SaveAssignmentsBody>() ?: return@put
            answer {
                policies.assign(body.assignments)
                NoContent
            }
        }
        post("/preview") {
            val body = receiveAcquisitionBody<PolicyPreviewBody>() ?: return@post
            answer { policies.preview(body, contentAccess(userAccessDao)) }
        }
        route("/setup") {
            get { call.respond(setups.find()) }
            post {
                val body = receiveAcquisitionBody<PolicySetupBody>() ?: return@post
                answer {
                    setups.save(body.answers)
                    NoContent
                }
            }
            post("/preview") {
                val body = receiveAcquisitionBody<PolicySetupBody>() ?: return@post
                answer { setups.preview(body.answers, contentAccess(userAccessDao)) }
            }
        }
        route("/{id}") {
            put {
                val body = receiveAcquisitionBody<SavePolicyBody>() ?: return@put
                answer { policies.update(id(), body).toStatus(NoContent) }
            }
            delete { call.respond(policies.delete(id()).toStatus(NoContent)) }
            post("/effect") {
                val body = receiveAcquisitionBody<ReleasePolicy>() ?: return@post
                answer { policies.findEffect(id(), body, contentAccess(userAccessDao)) ?: return@post call.respond(NotFound) }
            }
            post("/replace") { call.respond(policies.replaceFiles(id()).toStatus(Accepted)) }
        }
    }

    private fun RoutingContext.id() = QualityProfileId(call.parameters.getOrFail("id"))

    private fun RoutingContext.metadataId() = MetadataId(call.parameters.getOrFail("metadataId"))

    private suspend inline fun <reified T : Any> RoutingContext.answer(request: () -> T) {
        val result = try {
            request()
        } catch (_: InvalidPolicyException) {
            return call.respond(UnprocessableEntity)
        }
        call.respond(result)
    }
}

private fun PolicyChange.toStatus(done: HttpStatusCode): HttpStatusCode =
    when (this) {
        PolicyChange.DONE -> done
        PolicyChange.NOT_FOUND -> NotFound
        PolicyChange.IN_USE, PolicyChange.CHANGED -> Conflict
    }
