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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.WantedDownloads
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.ChooseFileBody
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateNamesakeBody
import anystream.models.api.UpdateWantedBody
import anystream.service.acquisition.WantedLists
import anystream.service.acquisition.WantedTitles
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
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

/** Which movies and shows are downloaded, and into which library. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class WantedRoutes(
    private val titles: WantedTitles,
    private val lists: WantedLists,
    private val downloads: WantedDownloads,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                route("/wanted") {
                    get("/lookup") { lookUp() }
                    get("/lookup/{remoteId}") { getTitlePage() }
                    post {
                        val body = receiveAcquisitionBody<AddWantedBody>() ?: return@post
                        answerAcquisition { titles.add(body, requester()) }
                    }
                    post("/preview") {
                        val body = receiveAcquisitionBody<AddWantedBody>() ?: return@post
                        answerAcquisition { titles.previewAdding(body, requester()) }
                    }
                    get { getList() }
                    route("/monitoring") {
                        put {
                            val body = receiveAcquisitionBody<UpdateMonitoringBody>() ?: return@put
                            answerAcquisition {
                                lists.changeMonitoring(body, requester())
                                NoContent
                            }
                        }
                        post("/preview") {
                            val body = receiveAcquisitionBody<UpdateMonitoringBody>() ?: return@post
                            answerAcquisition { lists.previewMonitoring(body, requester()) }
                        }
                    }
                    post("/search") {
                        val body = receiveAcquisitionBody<SearchWantedBody>() ?: return@post
                        answerAcquisition(Accepted) { lists.search(body, requester()) }
                    }
                    route("/suggestions/{searchId}") {
                        get { answerAcquisition { downloads.findSuggestion(searchId(), requester()) } }
                        post { answerAcquisition { downloads.accept(searchId(), requester(), call.request.queryParameters["fileId"]) } }
                        delete {
                            answerAcquisition {
                                downloads.reject(searchId(), requester())
                                NoContent
                            }
                        }
                    }
                    route("/{metadataId}") {
                        get { answerAcquisition { titles.find(metadataId(), access()) } }
                        put {
                            val body = receiveAcquisitionBody<UpdateWantedBody>() ?: return@put
                            answerAcquisition { titles.update(metadataId(), body, access()) }
                        }
                        delete {
                            answerAcquisition {
                                titles.remove(metadataId(), access())
                                NoContent
                            }
                        }
                        post("/preview") {
                            val body = receiveAcquisitionBody<UpdateWantedBody>() ?: return@post
                            answerAcquisition { titles.previewUpdate(metadataId(), body, access()) }
                        }
                        route("/episodes") {
                            get { getEpisodes() }
                            put {
                                val body = receiveAcquisitionBody<UpdateEpisodesBody>() ?: return@put
                                answerAcquisition {
                                    lists.updateEpisodes(metadataId(), body, requester())
                                    NoContent
                                }
                            }
                            post("/preview") {
                                val body = receiveAcquisitionBody<UpdateEpisodesBody>() ?: return@post
                                answerAcquisition { lists.previewEpisodes(metadataId(), body, requester()) }
                            }
                        }
                        put("/name") {
                            val body = receiveAcquisitionBody<UpdateNamesakeBody>() ?: return@put
                            answerAcquisition {
                                lists.setNamesake(metadataId(), body.hasNamesake, access())
                                NoContent
                            }
                        }
                        put("/file") {
                            val body = receiveAcquisitionBody<ChooseFileBody>() ?: return@put
                            answerAcquisition {
                                lists.chooseFile(metadataId(), body, access())
                                NoContent
                            }
                        }
                    }
                }
            }
        }
    }

    private fun RoutingContext.metadataId() = MetadataId(call.parameters.getOrFail("metadataId"))

    private fun RoutingContext.searchId() = ReleaseSearchId(call.parameters.getOrFail("searchId"))

    private suspend fun RoutingContext.requester() = Requester(currentUserId(), access())

    private suspend fun RoutingContext.getList() {
        val parameters = call.request.queryParameters
        val state = parameters["state"]?.let { name ->
            WantedState.entries.find { it.name == name } ?: return call.respond(UnprocessableEntity)
        }
        val kind = parameters["kind"]?.let { parseKind(it) ?: return call.respond(UnprocessableEntity) }
        answerAcquisition { lists.find(access(), state, kind, parameters["cursor"]) }
    }

    private suspend fun RoutingContext.getEpisodes() {
        val parameters = call.request.queryParameters
        val state = parameters["state"]?.let { name ->
            WantedState.entries.find { it.name == name } ?: return call.respond(UnprocessableEntity)
        }
        val season = parameters["season"]?.let { it.toIntOrNull() ?: return call.respond(UnprocessableEntity) }
        val versionId = parameters["versionId"]?.let(::WantedVersionId)
        answerAcquisition { lists.findEpisodes(metadataId(), versionId, state, season, access(), parameters["cursor"]) }
    }

    private fun parseKind(name: String?): MediaKind? =
        when (name) {
            MediaKind.MOVIE.name -> MediaKind.MOVIE
            MediaKind.TV.name -> MediaKind.TV
            else -> null
        }

    private suspend fun RoutingContext.access() = contentAccess(userAccessDao)

    /** The provider also finds titles above an age limit. */
    private suspend fun RoutingContext.lookUp() {
        val access = access()
        if (access.maxAge != null) return call.respond(Forbidden)
        val parameters = call.request.queryParameters
        val text = parameters["query"]?.trim()?.ifEmpty { null } ?: return call.respond(UnprocessableEntity)
        val kind = parseKind(parameters["kind"]) ?: return call.respond(UnprocessableEntity)
        answerAcquisition { titles.lookUp(text, kind, access) }
    }

    private suspend fun RoutingContext.getTitlePage() {
        val access = access()
        if (access.maxAge != null) return call.respond(Forbidden)
        answerAcquisition {
            titles.findPage(call.parameters.getOrFail("remoteId"), access, currentUserId())
                ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        }
    }
}
