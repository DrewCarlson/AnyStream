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

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.wanted.toProfile
import anystream.db.QualityProfileDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

/** The qualities that titles can be downloaded in. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class QualityProfileRoutes(
    private val dao: QualityProfileDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                get("/quality-profiles") { call.respond(QualityProfilesResponse(dao.findAll().map { it.toInfo() })) }
            }
            withPermission(Permission.ConfigureSystem) {
                put("/quality-profiles/{id}/default") {
                    val profile = dao.find(QualityProfileId(call.parameters.getOrFail("id"))) ?: return@put call.respond(NotFound)
                    dao.save(profile.copy(isDefault = true))
                    call.respond(NoContent)
                }
            }
        }
    }
}

private fun QualityProfileRow.toInfo(): QualityProfileInfo {
    val profile = toProfile()
    return QualityProfileInfo(
        id = id,
        name = name,
        isDefault = isDefault,
        qualities = profile.tiers.map { tier -> tier.qualities.mapNotNull { it.toText() }.distinct() }.filter { it.isNotEmpty() },
    )
}

private fun Quality.toText(): String? =
    listOfNotNull(
        resolution?.let { "${it.height}p" },
        when (source) {
            ReleaseSource.BLURAY -> "Blu-ray"
            ReleaseSource.WEB_DL -> "WEB-DL"
            ReleaseSource.WEB_RIP -> "WEBRip"
            else -> source?.name
        },
        "Remux".takeIf { modifier == QualityModifier.REMUX },
    ).joinToString(" ").ifEmpty { null }
