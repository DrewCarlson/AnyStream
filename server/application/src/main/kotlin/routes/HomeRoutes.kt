/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.WatchingQueries
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.api.HomeResponse
import anystream.models.api.NextUp
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.auth.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

private const val CURRENTLY_WATCHING_ITEM_LIMIT = 10
private const val NEXT_UP_ITEM_LIMIT = 20

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class HomeRoutes(
    private val queries: MetadataDbQueries,
    private val watchingQueries: WatchingQueries,
    private val userMediaStateQueries: UserMediaStateQueries,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/home") {
            authenticate {
                get { getHome() }
                get("watching") { getWatching() }
                get("popular") { getPopular() }
            }
        }
    }

    suspend fun RoutingContext.getHome() {
        val userId = checkNotNull(currentUserId())
        val watching = watchingQueries.findWatching(userId, CURRENTLY_WATCHING_ITEM_LIMIT, NEXT_UP_ITEM_LIMIT)
        val currentlyWatching = watching.currentlyWatching

        // Recently Added
        val recentlyAddedMovies = queries.findRecentlyAddedMovies(20)
        val recentlyAddedTvShows = queries.findRecentlyAddedTv(20)

        /*// Popular movies
        val (popularMoviesMap, popularTvShows) = loadPopularMovies(
            queries,
            popularMoviesFlow,
            popularTvShowsFlow,
        )*/

        val episodes = currentlyWatching.tvShows.values.map { (episode, _) -> episode } + watching.nextUp.map { it.upNext.episode }
        val movies = currentlyWatching.movies.values + recentlyAddedMovies.keys
        val shows = currentlyWatching.tvShows.values.map { (_, show) -> show } + watching.nextUp.map(NextUp::show) + recentlyAddedTvShows
        val userStates = userMediaStateQueries.findStates(
            userId = userId,
            titles = (movies.map(Movie::id) + episodes.map(Episode::id)).distinct(),
            shows = shows.map(TvShow::id).distinct(),
            seasons = currentlyWatching.tvSeasons.map(TvSeason::id),
        )

        call.respond(
            HomeResponse(
                currentlyWatching = currentlyWatching,
                recentlyAdded = RecentlyAdded(
                    movies = recentlyAddedMovies,
                    tvShows = recentlyAddedTvShows,
                ),
                popular = Popular(
                    movies = emptyMap(), // popularMoviesMap,
                    tvShows = emptyList(), // popularTvShows,
                ),
                nextUp = watching.nextUp,
                userStates = userStates,
            ),
        )
    }

    suspend fun RoutingContext.getWatching() {
        call.respond(
            watchingQueries.findWatching(checkNotNull(currentUserId()), CURRENTLY_WATCHING_ITEM_LIMIT, nextUpLimit = 0).currentlyWatching,
        )
    }

    suspend fun RoutingContext.getPopular() {
        call.respond(Popular(emptyMap(), emptyList()))
    }
}
