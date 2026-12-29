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

import anystream.db.StatisticsDao
import anystream.db.StatsOwner
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsQuery
import anystream.models.api.StatsTitleSort
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.Parameters
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.server.util.getOrFail
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import kotlin.time.Clock

/** Every day of it can become a part of a chart. */
private val YEARS = 1900..2199

private class InvalidQuery : Exception()

/**
 * Two trees with the same parameters: users only get their own statistics, and administrators those of the server, without
 * music and audiobooks.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class StatisticsRoutes(
    private val dao: StatisticsDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                route("/statistics") {
                    addViews { own() }
                    get("/review") { getReview() }
                    delete("/plays/{id}") { deletePlay() }
                }
            }
            withPermission(Permission.Global) {
                route("/admin/statistics") {
                    addViews { StatsOwner.Server }
                    get("/people") { respondTo(StatsOwner.Server) { dao.fetchPeople(it) } }
                    get("/playback") { respondTo(StatsOwner.Server) { dao.fetchPlayback(it) } }
                    get("/libraries") { respondTo(StatsOwner.Server) { dao.fetchLibraries(it, pageCursor()) } }
                }
            }
        }
    }

    private fun Route.addViews(findOwner: suspend RoutingContext.() -> StatsOwner) {
        get("/options") {
            val owner = findOwner()
            respondTo(owner) { dao.fetchOptions(owner, TimeZoneContext.System.get(it.zone)) }
        }
        get("/overview") {
            val owner = findOwner()
            respondTo(owner) { dao.fetchOverview(owner, it) }
        }
        get("/titles") {
            val owner = findOwner()
            respondTo(owner) { query ->
                val sort = call.request.queryParameters.enum<StatsTitleSort>("sort") ?: StatsTitleSort.MOST
                dao.fetchTitles(owner, query, sort, pageCursor())
            }
        }
        get("/titles/{metadataId}") {
            val owner = findOwner()
            respondTo(owner) { dao.fetchTitle(owner, MetadataId(call.parameters.getOrFail("metadataId")), it) }
        }
        get("/plays") {
            val owner = findOwner()
            respondTo(owner) { query ->
                val parameters = call.request.queryParameters
                val cursor = parameters["cursor"]
                if (cursor != null && !StatisticsDao.isPlayCursor(cursor)) throw InvalidQuery()
                dao.fetchPlays(owner, query, parameters["title"]?.let(::MetadataId), cursor)
            }
        }
    }

    private suspend fun RoutingContext.own() = StatsOwner.Own(checkNotNull(currentUserId()), contentAccess(userAccessDao))

    private suspend inline fun <reified T : Any> RoutingContext.respondTo(
        owner: StatsOwner,
        find: (StatsQuery) -> T?,
    ) {
        val answer = try {
            find(call.request.queryParameters.toStatsQuery(owner))
        } catch (_: InvalidQuery) {
            return call.respond(UnprocessableEntity)
        }
        call.respond(answer ?: return call.respond(NotFound))
    }

    private suspend fun RoutingContext.getReview() {
        val parameters = call.request.queryParameters
        val answer = try {
            val zone = parameters.zone()
            val year = parameters.int("year", YEARS) ?: Clock.System
                .now()
                .toLocalDateTime(zone)
                .year
            dao.fetchReview(checkNotNull(currentUserId()), contentAccess(userAccessDao), zone, year)
        } catch (_: InvalidQuery) {
            return call.respond(UnprocessableEntity)
        }
        call.respond(answer)
    }

    private suspend fun RoutingContext.deletePlay() {
        val isDeleted = dao.deletePlay(checkNotNull(currentUserId()), call.parameters.getOrFail("id"))
        call.respond(if (isDeleted) OK else NotFound)
    }

    private fun RoutingContext.pageCursor(): Int? = call.request.queryParameters.int("cursor", 0..Int.MAX_VALUE)
}

/** What isn't understood is refused, as an ignored filter would show more than was asked for. */
private fun Parameters.toStatsQuery(owner: StatsOwner): StatsQuery {
    val isServer = owner == StatsOwner.Server
    val from = date("from")
    val to = date("to")
    val kind = enum<StatsKind>("kind")
    val userId = this["user"]?.let(::UserId)
    val isPrivate = kind == StatsKind.MUSIC || kind == StatsKind.AUDIOBOOKS
    if (from != null && to != null && from > to) throw InvalidQuery()
    if ((userId != null && !isServer) || (isPrivate && isServer)) throw InvalidQuery()
    return StatsQuery(
        zone = zone().id,
        from = from,
        to = to,
        userId = userId,
        kind = kind,
        libraryId = this["library"]?.let(::LibraryId),
        device = this["device"],
        genre = this["genre"],
        hours = hours(),
        method = enum("method"),
        reason = enum("reason"),
        isRemote = boolean("remote"),
        measure = enum("measure") ?: StatsMeasure.TIME,
        compares = boolean("compare") == true,
        unit = enum("unit"),
    )
}

private fun Parameters.zone(): TimeZone = TimeZoneContext.System.getOrNull(this["zone"] ?: "UTC") ?: throw InvalidQuery()

private fun Parameters.date(name: String): LocalDate? {
    val text = this[name] ?: return null
    return LocalDate.Formats.ISO
        .parseOrNull(text)
        ?.takeIf { it.year in YEARS } ?: throw InvalidQuery()
}

private fun Parameters.int(
    name: String,
    range: IntRange,
): Int? {
    val text = this[name] ?: return null
    return text.toIntOrNull()?.takeIf { it in range } ?: throw InvalidQuery()
}

private fun Parameters.boolean(name: String): Boolean? {
    val text = this[name] ?: return null
    return text.toBooleanStrictOrNull() ?: throw InvalidQuery()
}

private inline fun <reified T : Enum<T>> Parameters.enum(name: String): T? {
    val text = this[name] ?: return null
    return enumValues<T>().find { it.name == text } ?: throw InvalidQuery()
}

/** Both are needed, and only the number of hours has a default. */
private fun Parameters.hours(): StatsHours? {
    val weekday = int("weekday", 1..7)
    val hour = int("hour", 0..23)
    val length = int("hours", 1..24)
    if (weekday == null && hour == null && length == null) return null
    if (weekday == null || hour == null) throw InvalidQuery()
    return StatsHours(weekday, hour, length ?: 1)
}
