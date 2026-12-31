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
package anystream.acquisition.provider

import kotlin.time.Instant

/**
 * Finds releases of movies, episodes and everything else.
 *
 * All functions throw a [ReleaseProviderException] when the provider can't answer.
 */
public interface ReleaseProvider : AutoCloseable {
    /** Never changes, settings and blocked releases are stored with it. */
    public val id: String
    public val name: String
    public val protocol: ReleaseProtocol
    public val abilities: ReleaseProviderAbilities

    /** Whether it has to be asked at all. Otherwise nothing can be found there. */
    public fun canSearch(query: ReleaseQuery): Boolean = abilities.canSearch(query)

    /** Everything that fits the [query]. The server checks the names itself. */
    public suspend fun search(query: ReleaseQuery): ReleasePage

    /**
     * The newest releases, the latest one first. Only called for one of [ReleaseProviderAbilities.latestCategories].
     *
     * @param page starts with 1. Others are only asked for when [ReleaseProviderAbilities.hasLatestPages] is true.
     */
    public suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): ReleasePage = ReleasePage(emptyList())

    /**
     * Loads what the download client needs. Only called for a release that was chosen.
     *
     * Throws a [SeveralFilesException] when it has several files and none was chosen.
     *
     * @param fileId the [ReleaseFile] that was chosen.
     */
    public suspend fun open(
        release: ReleaseMatch,
        fileId: String? = null,
    ): DownloadSource

    /** Ends its session at the site. Nothing can be asked afterwards. */
    public override fun close() {}
}

public class ReleasePage(
    public val releases: List<ReleaseMatch>,
    /** Whether the site has more of them on the next page. */
    public val hasMore: Boolean = false,
)

/** One of the files of a release, like the same movie in another quality. */
public class ReleaseFile(
    /** Known to the site only. */
    public val id: String,
    public val title: String,
    public val sizeBytes: Long? = null,
)

/** Somebody has to choose one of the [files] before the release can be loaded. */
public class SeveralFilesException(
    public val files: List<ReleaseFile>,
) : Exception("The release has several files")

public enum class ReleaseProtocol { TORRENT, USENET }

public enum class ReleaseCategory { MOVIES, SHOWS, ANIME, MUSIC, BOOKS, AUDIOBOOKS, GAMES, SOFTWARE, ADULT, OTHER }

public class ReleaseProviderAbilities {
    /** Those that it can search. The server doesn't ask for others. */
    public var categories: Set<ReleaseCategory> = emptySet()

    /** Those of the [categories] that it has no filter for, so that one request answers for all of them. */
    public var unfilteredCategories: Set<ReleaseCategory> = emptySet()

    /** Whether it can search in all categories at once, for a [ReleaseQuery.category] of null. */
    public var hasAllCategories: Boolean = false
    public var hasTextSearch: Boolean = true

    /** Those that [ReleaseProvider.findLatest] can be asked for, empty when it isn't possible. */
    public var latestCategories: Set<ReleaseCategory> = emptySet()

    /** Whether the newest releases of all [latestCategories] are in the same list, so that it's only read once. */
    public var hasOneLatestList: Boolean = false

    /** Whether there are more of the newest releases on the next pages. */
    public var hasLatestPages: Boolean = false
    public var hasPages: Boolean = false
    public var findsImdbIds: Boolean = false
    public var findsTmdbIds: Boolean = false
    public var findsTvdbIds: Boolean = false

    /** Whether [findsImdbIds] is only true for movies. */
    public var showsNeedTvdbIds: Boolean = false

    /** Whether [ReleaseQuery.season] and [ReleaseQuery.episode] are used, or have to be part of the text. */
    public var findsEpisodeNumbers: Boolean = false
    public var secondsBetweenRequests: Int = 2
}

public class ReleaseQuery(
    /** Null for everything, which only people search. */
    public val category: ReleaseCategory?,
) {
    /** What is also wanted from the same answer, see [ReleaseProviderAbilities.unfilteredCategories]. */
    public var otherCategories: Set<ReleaseCategory> = emptySet()

    /** Null when only the ids are searched. */
    public var text: String? = null
    public var year: Int? = null
    public var season: Int? = null
    public var episode: Int? = null

    /** Through all seasons, for anime. */
    public var absoluteEpisode: Int? = null

    /** For daily shows, like 2026-12-27. */
    public var airDate: String? = null

    /** Of the movie or the show, like the next two. */
    public var imdbId: String? = null
    public var tmdbId: Int? = null
    public var tvdbId: Int? = null

    /** Starts with 1. Others are only asked for when [ReleaseProviderAbilities.hasPages] is true. */
    public var page: Int = 1
}

public class ReleaseMatch(
    /** Known to this provider only. It's shown and logged, so it must not contain a secret. */
    public val id: String,
    /** The complete name of the release. */
    public val title: String,
) {
    /** A link that needs nothing else, like the magnet link of a public site. It's never stored, shown or logged. */
    public var link: String? = null

    /** What the provider needs to find the release again, also after a restart and with another key. It's stored encrypted. */
    public var reference: String? = null

    /** What the provider still knows about it since it was found. Only in memory. */
    internal var origin: Any? = null
    public var category: ReleaseCategory? = null

    /** Null when unknown, like all others. */
    public var sizeBytes: Long? = null
    public var publishedAt: Instant? = null
    public var fileCount: Int? = null
    public var detailsUrl: String? = null

    /** How often it was downloaded. */
    public var grabs: Int? = null
    public var imdbId: String? = null
    public var tmdbId: Int? = null
    public var tvdbId: Int? = null

    /** 40 hexadecimal digits in lower case. This and everything below is only for torrents. */
    public var infoHash: String? = null
    public var seeders: Int? = null

    /** Without the seeders. */
    public var leechers: Int? = null

    /** What the site asks for before the torrent is removed. */
    public var minimumRatio: Double? = null
    public var minimumSeedMinutes: Int? = null

    /** 0.0 for freeleech. */
    public var downloadFactor: Double? = null

    /** Needs a password to be unpacked. Only for Usenet. */
    public var hasPassword: Boolean? = null

    override fun toString(): String = "ReleaseMatch($id, $title)"

    /** The same release with only this [file], to decide about it. It can't be opened. */
    internal fun withFile(file: ReleaseFile): ReleaseMatch {
        val release = this
        return ReleaseMatch(id, file.title).apply {
            sizeBytes = file.sizeBytes ?: release.sizeBytes
            category = release.category
            publishedAt = release.publishedAt
            detailsUrl = release.detailsUrl
            grabs = release.grabs
            imdbId = release.imdbId
            tmdbId = release.tmdbId
            tvdbId = release.tvdbId
            seeders = release.seeders
            leechers = release.leechers
            minimumRatio = release.minimumRatio
            minimumSeedMinutes = release.minimumSeedMinutes
            downloadFactor = release.downloadFactor
            hasPassword = release.hasPassword
        }
    }
}

/** What a download client needs to download a release. Can contain the key of a user, so it's never logged. */
public class DownloadSource private constructor(
    public val protocol: ReleaseProtocol,
    public val magnetLink: String? = null,
    /** The content of a .torrent file. */
    public val torrentFile: ByteArray? = null,
    /** The content of an .nzb file. */
    public val nzbFile: ByteArray? = null,
    /** The address of an .nzb file that the client loads itself. It has to reach that address, so a file is better. */
    public val nzbLink: String? = null,
) {
    /** Which one it is, when the release has several. */
    internal var file: ReleaseFile? = null

    override fun toString(): String = "DownloadSource($protocol)"

    public companion object {
        public fun ofMagnetLink(link: String): DownloadSource = DownloadSource(ReleaseProtocol.TORRENT, magnetLink = link)

        public fun ofTorrentFile(content: ByteArray): DownloadSource = DownloadSource(ReleaseProtocol.TORRENT, torrentFile = content)

        public fun ofNzbFile(content: ByteArray): DownloadSource = DownloadSource(ReleaseProtocol.USENET, nzbFile = content)

        public fun ofNzbLink(link: String): DownloadSource = DownloadSource(ReleaseProtocol.USENET, nzbLink = link)
    }
}

/** Why a provider couldn't answer. The server decides by the [problem] when it asks again. */
public class ReleaseProviderException(
    public val problem: ReleaseProviderProblem,
    message: String,
    public val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

public enum class ReleaseProviderProblem {
    UNREACHABLE,
    BLOCKED,

    /** The site sends the server to another address, which can be its new one. It isn't followed there. */
    MOVED,
    LIMIT_REACHED,
    LOGIN_REFUSED,
    UNEXPECTED_ANSWER,
    NOT_FOUND,

    /** The site only gives its files to those who post thanks, which has to be allowed first. */
    THANKS_NEEDED,
}
