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
package anystream.client.api

import anystream.models.MetadataId
import anystream.models.api.StatsLibraries
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsPlays
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReview
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsTitles
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.encodeURLPathPart

/** The same views of the history of one user, or of the whole server. Older servers don't have them. */
sealed class StatisticsViewsApiClient(
    internal val core: AnyStreamApiCore,
    internal val root: String,
) {
    /** What there is to choose from. Days begin in the zone [zoneId]. */
    suspend fun getOptions(zoneId: String): StatsOptions = core.http.get("$root/options") { parameter("zone", zoneId) }.bodyOrThrow()

    suspend fun getOverview(query: StatsQuery): StatsOverview = core.http.get("$root/overview") { addQuery(query) }.bodyOrThrow()

    /** @param cursor from the last page, null for the first one. */
    suspend fun getTitles(
        query: StatsQuery,
        sort: StatsTitleSort = StatsTitleSort.MOST,
        cursor: String? = null,
    ): StatsTitles =
        core.http
            .get("$root/titles") {
                addQuery(query)
                parameter("sort", sort.name)
                parameter("cursor", cursor)
            }.bodyOrThrow()

    suspend fun getTitle(
        id: MetadataId,
        query: StatsQuery,
    ): StatsTitle = core.http.get("$root/titles/${id.value.encodeURLPathPart()}") { addQuery(query) }.bodyOrThrow()

    /**
     * Single entries, the newest is first.
     *
     * @param titleId for those of one title.
     * @param cursor from the last page, null for the first one.
     */
    suspend fun getPlays(
        query: StatsQuery,
        titleId: MetadataId? = null,
        cursor: String? = null,
    ): StatsPlays =
        core.http
            .get("$root/plays") {
                addQuery(query)
                parameter("title", titleId?.value)
                parameter("cursor", cursor)
            }.bodyOrThrow()

    internal fun HttpRequestBuilder.addQuery(query: StatsQuery) {
        parameter("zone", query.zone)
        parameter("from", query.from)
        parameter("to", query.to)
        parameter("user", query.userId?.value)
        parameter("kind", query.kind?.name)
        parameter("library", query.libraryId?.value)
        parameter("device", query.device)
        parameter("genre", query.genre)
        query.hours?.let { hours ->
            parameter("weekday", hours.weekday)
            parameter("hour", hours.hour)
            parameter("hours", hours.length)
        }
        parameter("method", query.method?.name)
        parameter("reason", query.reason?.name)
        parameter("remote", query.isRemote)
        parameter("measure", query.measure.name)
        if (query.compares) parameter("compare", true)
        parameter("unit", query.unit?.name)
    }
}

/** What the current user watched and listened to. Queries can't have another user. */
class StatisticsApiClient(
    core: AnyStreamApiCore,
) : StatisticsViewsApiClient(core, "/api/statistics") {
    /** Movies and shows of everyone, only for administrators. */
    val server = ServerStatisticsApiClient(core)

    suspend fun getReview(
        year: Int,
        zoneId: String,
    ): StatsReview =
        core.http
            .get("$root/review") {
                parameter("year", year)
                parameter("zone", zoneId)
            }.bodyOrThrow()

    /** Also removes it from the history. */
    suspend fun deletePlay(id: String) {
        core.http.delete("$root/plays/${id.encodeURLPathPart()}").orThrow()
    }
}

class ServerStatisticsApiClient(
    core: AnyStreamApiCore,
) : StatisticsViewsApiClient(core, "/api/admin/statistics") {
    suspend fun getPeople(query: StatsQuery): StatsPeople = core.http.get("$root/people") { addQuery(query) }.bodyOrThrow()

    suspend fun getPlayback(query: StatsQuery): StatsPlayback = core.http.get("$root/playback") { addQuery(query) }.bodyOrThrow()

    /** @param cursor for more titles that were never watched. */
    suspend fun getLibraries(
        query: StatsQuery,
        cursor: String? = null,
    ): StatsLibraries =
        core.http
            .get("$root/libraries") {
                addQuery(query)
                parameter("cursor", cursor)
            }.bodyOrThrow()
}
