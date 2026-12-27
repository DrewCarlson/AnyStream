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

import anystream.acquisition.search.ReleaseSearches
import anystream.acquisition.tracking.Requester
import anystream.db.QualityProfileDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.QualityProfileRow
import anystream.models.ReleaseSearchId
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RELEASE_SEARCH_LENGTH_MAX
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvidersResponse
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

/** Searches releases on the sites that are on, and downloads what a person has chosen. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ReleaseRoutes(
    private val searches: ReleaseSearches,
    private val profileDao: QualityProfileDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                route("/releases") {
                    get("/providers") { call.respond(SearchableProvidersResponse(searches.findProviders())) }
                    post("/searches") { startSearch() }
                    route("/searches/{id}") {
                        get { answerAcquisition { searches.find(id(), requester()) } }
                        delete {
                            answerAcquisition {
                                searches.cancel(id(), requester())
                                NoContent
                            }
                        }
                        post("/download") {
                            val body = receiveAcquisitionBody<DownloadReleaseBody>() ?: return@post
                            answerAcquisition { searches.download(id(), body, requester()) }
                        }
                    }
                }
                get("/quality-profiles") {
                    call.respond(QualityProfilesResponse(profileDao.findAll().map(QualityProfileRow::toInfo)))
                }
            }
        }
    }

    private fun RoutingContext.id() = ReleaseSearchId(call.parameters.getOrFail("id"))

    private suspend fun RoutingContext.requester() = Requester(currentUserId(), contentAccess(userAccessDao))

    private suspend fun RoutingContext.startSearch() {
        val body = receiveAcquisitionBody<SearchReleasesBody>() ?: return
        val text = body.text?.trim().orEmpty()
        val isEmpty = body.target == null && text.isEmpty()
        if (isEmpty || text.length > RELEASE_SEARCH_LENGTH_MAX || text.any(Char::isISOControl)) {
            return call.respond(UnprocessableEntity)
        }
        answerAcquisition { searches.start(body, requester()) }
    }
}

private fun QualityProfileRow.toInfo() = QualityProfileInfo(id, name, isDefault)
