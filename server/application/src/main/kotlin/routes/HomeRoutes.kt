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
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.HomeLayoutDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.TitleLogoDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.LibraryReader
import anystream.metadata.core.MetadataImageStore
import anystream.models.*
import anystream.models.api.Audiobook
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.NextUp
import anystream.models.api.PinnedRowId
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.WatchlistItem
import anystream.service.DiscoveryService
import anystream.service.PinnedRows
import anystream.util.contentAccess
import anystream.util.respondTagged
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.*
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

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
    private val userAccessDao: UserAccessDao,
    private val musicDao: MusicDao,
    private val homeLayoutDao: HomeLayoutDao,
    private val discoveryService: DiscoveryService,
    private val libraryReader: LibraryReader,
    private val metadataDao: MetadataDao,
    private val audiobookDao: AudiobookDao,
    private val bookDao: BookDao,
    private val pinnedRows: PinnedRows,
    private val imageStore: MetadataImageStore,
    private val logoDao: TitleLogoDao,
    private val listenDao: MusicListenDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/home") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getHome() }
                    get("watching") { getWatching() }
                    get("popular") { getPopular() }
                    get("random") { getRandomTitle() }
                    get("layout") { respondLayout(homeLayoutDao.find(checkNotNull(currentUserId()))) }
                    put("layout") { updateLayout() }
                    put("rows/{rowId}") { pinRow() }
                    delete("rows/{rowId}") { unpinRow() }
                }
            }
        }
    }

    suspend fun RoutingContext.getHome() {
        val userId = checkNotNull(currentUserId())
        val access = contentAccess(userAccessDao)
        val watching = watchingQueries.findWatching(userId, access, CURRENTLY_WATCHING_ITEM_LIMIT, NEXT_UP_ITEM_LIMIT)
        val currentlyWatching = watching.currentlyWatching

        val layout = homeLayoutDao.find(userId)
        val visible = HomeRowType.entries.filterTo(mutableSetOf()) { type -> layout.none { it.id == type.id && it.isHidden } }
        val recentlyAddedMovies =
            if (HomeRowType.RECENTLY_ADDED_MOVIES in visible) queries.findRecentlyAddedMovies(20, access, userId) else emptyMap()
        val recentlyAddedTvShows =
            if (HomeRowType.RECENTLY_ADDED_TV in visible) queries.findRecentlyAddedTv(20, access) else emptyList()
        val recentAlbums = if (HomeRowType.RECENTLY_ADDED_MUSIC in visible) musicDao.findRecentAlbums(20, access) else emptyList()
        val playedAlbums =
            if (HomeRowType.CONTINUE_LISTENING in visible) listenDao.findRecentAlbums(userId, access, 20) else emptyList()
        val recentAudiobooks =
            if (HomeRowType.RECENTLY_ADDED_AUDIOBOOKS in visible) findRecentAudiobooks(20, access, userId) else emptyList()
        val currentlyReading =
            if (HomeRowType.CONTINUE_READING in visible) bookDao.findCurrentlyReading(20, access, userId) else emptyList()
        val recentBooks =
            if (HomeRowType.RECENTLY_ADDED_BOOKS in visible) bookDao.findRecentBooks(20, access, userId) else emptyList()
        val watchlist = if (HomeRowType.WATCHLIST in visible) queries.findWatchlist(userId, access) else emptyList()
        val continuedShows = currentlyWatching.tvShows.values.map { (_, show) -> show } + watching.nextUp.map(NextUp::show)
        val pinned = pinnedRows.findRows(userId, access, layout)
        val hiddenIds = layout.filter(HomeRow::isHidden).map(HomeRow::id)
        val discovery = discoveryService.findRows(userId, access, visible, continuedShows.mapTo(mutableSetOf(), TvShow::id)) +
            pinned.filter { it.id !in hiddenIds && it.items.isNotEmpty() }
        val suggestions = discovery.flatMap(DiscoveryRow::items) + watchlist

        /*// Popular movies
        val (popularMoviesMap, popularTvShows) = loadPopularMovies(
            queries,
            popularMoviesFlow,
            popularTvShowsFlow,
        )*/

        val episodes = currentlyWatching.tvShows.values.map { (episode, _) -> episode } + watching.nextUp.map { it.upNext.episode }
        val movies = currentlyWatching.movies.values + recentlyAddedMovies.keys + suggestions.mapNotNull(WatchlistItem::movie)
        val shows = continuedShows + recentlyAddedTvShows + suggestions.mapNotNull(WatchlistItem::tvShow)
        val userStates = userMediaStateQueries.findStates(
            userId = userId,
            access = access,
            titles = (movies.map(Movie::id) + episodes.map(Episode::id)).distinct(),
            shows = shows.map(TvShow::id).distinct(),
            seasons = currentlyWatching.tvSeasons.map(TvSeason::id),
        )

        val recentIds = recentlyAddedMovies.keys.map(Movie::id) + recentlyAddedTvShows.map(TvShow::id)
        val backdropIds = imageStore.findWithImage(recentIds, ImageType.BACKDROP)

        val titleIds = (movies.map(Movie::id) + shows.map(TvShow::id)).distinct()

        respondTagged(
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
                watchlist = watchlist,
                recentAlbums = recentAlbums,
                layout = pinnedRows.nameRows(layout, pinned),
                discovery = discovery,
                audiobooks = audiobookDao.findInProgress(userId, access, CURRENTLY_WATCHING_ITEM_LIMIT),
                currentlyReading = currentlyReading,
                recentBooks = recentBooks,
                backdropIds = backdropIds,
                recentAudiobooks = recentAudiobooks,
                logoIds = logoDao.findWithLogo(titleIds),
                playedAlbums = playedAlbums,
            ),
        )
    }

    private suspend fun findRecentAudiobooks(
        limit: Int,
        access: ContentAccess,
        userId: UserId,
    ): List<Audiobook> {
        val ids = metadataDao.findRecentlyAdded(MediaType.AUDIOBOOK, limit, access).map(Metadata::id)
        return audiobookDao.findByIds(ids, access, userId)
    }

    /** Of a library with its filters, or of all libraries. Only what the user hasn't watched, unless they ask for it. */
    suspend fun RoutingContext.getRandomTitle() {
        val access = contentAccess(userAccessDao)
        val library = call.parameters["libraryId"]?.let { id ->
            libraryReader.getLibrary(LibraryId(id))?.takeIf { access.allowsLibrary(it.id) } ?: return call.respond(NotFound)
        }
        val types = when (library?.mediaKind) {
            null -> listOf(MediaType.MOVIE, MediaType.TV_SHOW)
            MediaKind.MOVIE -> listOf(MediaType.MOVIE)
            MediaKind.TV -> listOf(MediaType.TV_SHOW)
            else -> return call.respond(NotFound)
        }
        val filters = call.parameters.toLibraryQuery()
        val query = filters.copy(watched = filters.watched ?: false)
        call.respond(queries.findRandomTitle(checkNotNull(currentUserId()), types, library?.id, access, query))
    }

    suspend fun RoutingContext.updateLayout() {
        val layout = runCatching { call.receive<HomeLayout>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        respondLayout(homeLayoutDao.save(checkNotNull(currentUserId()), layout.rows))
    }

    private suspend fun RoutingContext.respondLayout(rows: List<HomeRow>) {
        val pinned = pinnedRows.findRows(checkNotNull(currentUserId()), contentAccess(userAccessDao), rows)
        respondTagged(HomeLayout(pinnedRows.nameRows(rows, pinned)))
    }

    suspend fun RoutingContext.pinRow() {
        val id = pinnedRowId() ?: return call.respond(NotFound)
        val status = when (pinnedRows.pin(checkNotNull(currentUserId()), contentAccess(userAccessDao), id)) {
            null -> NotFound
            true -> NoContent
            false -> Conflict
        }
        call.respond(status)
    }

    suspend fun RoutingContext.unpinRow() {
        val id = pinnedRowId() ?: return call.respond(NotFound)
        homeLayoutDao.unpin(checkNotNull(currentUserId()), setOf(id))
        call.respond(NoContent)
    }

    private fun RoutingContext.pinnedRowId(): PinnedRowId? = PinnedRowId.parse(call.parameters["rowId"].orEmpty())

    suspend fun RoutingContext.getWatching() {
        val watching = watchingQueries.findWatching(
            userId = checkNotNull(currentUserId()),
            access = contentAccess(userAccessDao),
            watchingLimit = CURRENTLY_WATCHING_ITEM_LIMIT,
            nextUpLimit = 0,
        )
        call.respond(watching.currentlyWatching)
    }

    suspend fun RoutingContext.getPopular() {
        call.respond(Popular(emptyMap(), emptyList()))
    }
}
