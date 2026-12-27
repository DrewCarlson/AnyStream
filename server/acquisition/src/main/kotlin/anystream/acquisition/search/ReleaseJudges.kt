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
package anystream.acquisition.search

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.ActiveDownload
import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.DecisionState
import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.WantedItemState
import anystream.acquisition.decision.WantedRelease
import anystream.acquisition.decision.checkPreferences
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.importing.FREE_BYTES_KEPT
import anystream.acquisition.importing.FileOperations
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.importing.decodeRelease
import anystream.acquisition.release.KnownTitle
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.TITLE_COUNTRIES
import anystream.acquisition.release.TitleMatcher
import anystream.acquisition.release.searchText
import anystream.acquisition.release.titleKeys
import anystream.acquisition.tracking.AcquisitionTargets
import anystream.acquisition.tracking.FoundTarget
import anystream.acquisition.tracking.readRelease
import anystream.acquisition.wanted.toProfile
import anystream.db.AcquisitionDao
import anystream.db.BlockedReleaseDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReplaceableFile
import anystream.db.TitleSearchDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TitleAliasRow
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.normalizeLanguage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.io.IOException
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** A search doesn't have to wait for a slow client, the space is checked again before the download. */
private val CLIENT_TIME = 5.seconds

private const val OTHER_NAMES_SEARCHED = 3
private val LATIN_LETTER = Regex("\\p{IsLatin}")
private val DIGIT = Regex("\\d")

/** Not the official code, but the metadata has it. */
private const val CANTONESE = "cn"

/** Loads everything that decides about releases: the title, its files and downloads, and the clients. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseJudges(
    private val targets: AcquisitionTargets,
    private val titles: TitleLoader,
    private val searchDao: TitleSearchDao,
    private val metadataDao: MetadataDao,
    private val libraryDao: LibraryDao,
    private val wantedDao: WantedTitleDao,
    private val profileDao: QualityProfileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val acquisitionDao: AcquisitionDao,
    private val blockedDao: BlockedReleaseDao,
    private val clients: DownloadClients,
    private val operations: FileOperations,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)
    private val locks = TitleLocks()

    /** Nothing else is chosen for the title until the [action] has added its download, so that both don't take the same decision. */
    internal suspend fun <T> decide(
        titleId: MetadataId,
        action: suspend () -> T,
    ): T = locks.withLock(titleId, action)

    /**
     * Throws an [AcquisitionException] when nothing can be downloaded for the target.
     *
     * @param target null for a search without a title.
     * @param chosenOrder the order that a person has just chosen for the episodes, before it's stored.
     */
    internal suspend fun load(
        target: AcquisitionTarget?,
        access: ContentAccess,
        isByHand: Boolean = true,
        chosenOrder: String? = null,
    ): ReleaseJudge {
        val now = clock.now()
        val found = target?.let { targets.find(it, access) }
        val connections = DownloadProtocol.entries.mapNotNull { protocol -> clients.findEnabled(protocol)?.let { protocol to it } }.toMap()
        val state = DecisionState(
            now = now,
            isByHand = isByHand,
            protocols = connections.keys,
            freeLibraryBytes = found?.let { findFreeBytes(it.libraryId) },
            reservedBytes = FREE_BYTES_KEPT,
        )
        return ReleaseJudge(
            subject = found?.let { loadTitle(it, target?.keepsOthers == true, chosenOrder, state) },
            state = state,
            freeBytes = findFreeBytes(connections),
            blocked = DownloadProtocol.entries.associateWith { blockedDao.findFor(found?.title?.id, it, now) },
            parser = parser,
            chosenOrder = chosenOrder,
        )
    }

    private suspend fun loadTitle(
        found: FoundTarget,
        keepsOthers: Boolean,
        chosenOrder: String?,
        state: DecisionState,
    ): SearchedTitle {
        val title = titles.load(found.title.id) ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        val wantedTitle = wantedDao.find(found.title.id)
        val ofVersion = found.version?.let { profileDao.find(it.qualityProfileId) }
        val profile = (ofVersion ?: profileDao.findDefault() ?: profileDao.findAll().first()).toProfile()
        val info = searchDao.findInfo(found.title.id)
        val aliases = searchDao.findAliases(found.title.id)
        val language = toLanguage(info?.originalLanguage)
        val isShow = title.kind != MediaKind.MOVIE

        val items = if (isShow) metadataDao.findAllByRootIdAndType(title.id, MediaType.TV_EPISODE) else listOf(found.title)
        val otherVersions = wantedTitle?.versions.orEmpty().map { it.id } - setOfNotNull(found.version?.id)
        val videos = releaseDao
            .findVideos(found.libraryId, items.map { it.id })
            // Those of another version aren't touched.
            .filter { it.release?.versionId !in otherVersions }
        val files = videos.map { it.toPresentFile(found.version?.id, profile, language) }
        val downloads = findDownloads(found, profile, language)
        val wanted = WantedRelease(
            items = items.map { item ->
                val availableAt = item.firstAvailableAt
                WantedItemState(
                    id = item.id,
                    seasonId = item.parentId.takeIf { isShow },
                    isMonitored = wantedTitle?.title?.isMonitored == true,
                    isAvailable = availableAt != null && availableAt <= state.now,
                    availableAt = availableAt,
                    runtime = title.findEpisode(item.id)?.runtime ?: item.runtime ?: title.runtime,
                    file = if (keepsOthers) null else files.filter { item.id in it.items }.minWithOrNull(FILE_ORDER),
                    downloads = downloads[item.id].orEmpty(),
                )
            },
            searchedItems = found.items.toSet(),
            isShow = isShow,
            originalLanguage = language,
        )
        val names = setOfNotNull(title.title, title.originalTitle, found.title.title) + aliases.map { it.title }
        val known = KnownTitle(
            names = names,
            isShow = isShow,
            year = title.year,
            otherYears = findOtherYears(title.year, isShow),
            countries = findCountries(names, isShow),
            seasonNames = title.findSeasonNames(),
        )
        val searched = found.items.toSet()
        return SearchedTitle(
            found = found,
            title = title,
            profile = profile,
            wanted = wanted,
            files = files,
            keepsOthers = keepsOthers,
            matcher = TitleMatcher(known, findNamesakes(found.title.id, known)),
            numbers = if (chosenOrder == null) title.numbers else title.numbers?.withConfirmedOrder(chosenOrder),
            importedReleases = videos
                .filter { file -> file.titleIds.any { it in searched } }
                .mapNotNull { it.release?.releaseTitle?.lowercase() }
                .toSet(),
            numbering = wantedTitle?.title?.numbering,
            searchNames = SearchNames(
                title = title.title,
                others = findOtherNames(title, aliases, language, profile),
                year = title.year,
                imdbId = title.imdbId ?: info?.imdbId,
                tmdbId = title.tmdbId,
                tvdbId = info?.tvdbId,
                originalLanguage = language,
            ),
        )
    }

    private fun ReplaceableFile.toPresentFile(
        versionId: WantedVersionId?,
        profile: QualityProfile,
        language: String?,
    ): PresentFile {
        val stored = release?.release?.let(::decodeRelease)
        // Only shown to people, as such a file belongs to no version. A name without a source says too little.
        val name = stored ?: link.filePath
            ?.takeIf { release == null }
            ?.let { parser.parseFile(it.replace('\\', '/').substringAfterLast('/')) }
            ?.takeIf { it.quality.source != null }
        return PresentFile(
            id = link.id,
            items = titleIds,
            isBound = versionId != null && release?.versionId == versionId,
            release = name,
            // The profile can have changed since the import.
            tier = if (name == null) release?.tier else profile.tierOf(name.quality),
            points = release?.points ?: name?.let { profile.countPoints(it, language) } ?: 0,
            importedAt = release?.importedAt,
        )
    }

    /** What is loading for each movie or episode of the version. */
    private suspend fun findDownloads(
        found: FoundTarget,
        profile: QualityProfile,
        language: String?,
    ): Map<MetadataId, List<ActiveDownload>> {
        if (found.version == null) return emptyMap()
        return acquisitionDao
            .findOpenByTitles(listOf(found.title.id))
            .filter { it.acquisition.versionId == found.version.id && it.acquisition.state != AcquisitionState.SEEDING }
            .flatMap { (acquisition, items) ->
                val name = acquisition.readRelease()
                val download = ActiveDownload(
                    tier = if (name == null) acquisition.tier else profile.tierOf(name.quality),
                    points = acquisition.points ?: name?.let { profile.countPoints(it, language) } ?: 0,
                    release = name,
                    isStalled = acquisition.isSuperseded,
                )
                items.filter { it.state == AcquisitionItemState.WANTED }.map { it.metadataId to download }
            }.groupBy({ it.first }, { it.second })
    }

    private fun QualityProfile.countPoints(
        release: ReleaseName,
        language: String?,
    ): Int = checkPreferences(PreferenceSubject(release, originalLanguage = language)).points

    /** Seasons with a name of their own. Others are only "Season 2" in some language. */
    private fun ImportTitle.findSeasonNames(): Map<String, Int> {
        val titleKey = titleKeys(title)
        return episodes
            .filter { it.season > 0 }
            .mapNotNull { episode -> episode.seasonTitle?.let { it to episode.season } }
            .distinct()
            .filter { (name, _) -> !DIGIT.containsMatchIn(name) }
            .associate { (name, season) ->
                val hasTitle = titleKeys(name).any { key -> titleKey.any { key.startsWith(it) } }
                (if (hasTitle) name else "$title $name") to season
            }
    }

    /** Other titles whose releases can have the same name. */
    private suspend fun findNamesakes(
        id: MetadataId,
        wanted: KnownTitle,
    ): List<KnownTitle> {
        val keys = wanted.names.flatMap(::titleKeys).toSet()
        val firstLetters = keys.map { it.first() }.toSet()

        fun canBeSame(name: String): Boolean {
            // Keys take time, and most titles start with another letter.
            val first = name.lowercase().firstOrNull(Char::isLetterOrDigit) ?: return false
            val isOther = first.code < 128 && first !in firstLetters && !name.startsWith("and", ignoreCase = true)
            // The year behind a title can be a part of another one, like in "Winter 1984".
            return !isOther && titleKeys(name).any { key -> keys.any { key == it || key.isWithYear(it) || it.isWithYear(key) } }
        }

        return listOf(MediaType.MOVIE, MediaType.TV_SHOW).flatMap { type ->
            val aliases = searchDao
                .findAllAliases(type)
                .filter { it.metadataId != id && canBeSame(it.title) }
                .groupBy({ it.metadataId }, { it.title })
            searchDao
                .findAllNames(type)
                .filter { it.id != id }
                .mapNotNull { row ->
                    val names = setOfNotNull(row.title, row.originalTitle).filter(::canBeSame) + aliases[row.id].orEmpty()
                    if (names.isEmpty()) return@mapNotNull null
                    val year = row.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year
                    val isShow = type == MediaType.TV_SHOW
                    KnownTitle(
                        names = names.toSet(),
                        isShow = isShow,
                        year = year,
                        otherYears = findOtherYears(year, isShow),
                        countries = findCountries(names, isShow),
                    )
                }
        }
    }

    /** The original title and two others, first those that most releases have. */
    private fun findOtherNames(
        title: ImportTitle,
        aliases: List<TitleAliasRow>,
        language: String?,
        profile: QualityProfile,
    ): List<String> {
        val languages = listOfNotNull("eng", (profile.audioLanguage as? AudioLanguage.Chosen)?.code, language)
        val sorted = aliases.sortedWith(
            compareBy<TitleAliasRow> { !LATIN_LETTER.containsMatchIn(it.title) }
                .thenBy { alias -> languages.indexOf(toLanguage(alias.language)).let { if (it < 0) languages.size else it } }
                .thenBy { it.title.length }
                .thenBy { it.title },
        )
        val main = searchText(title.title)
        return (listOfNotNull(title.originalTitle) + sorted.map { it.title })
            .distinctBy(::searchText)
            .filter { name -> searchText(name).let { it.isNotEmpty() && it != main } }
            .take(OTHER_NAMES_SEARCHED)
    }

    /** On the disk with the most space, as nobody knows yet where it goes. Null when none of them can be asked. */
    private suspend fun findFreeBytes(libraryId: LibraryId): Long? =
        libraryDao
            .fetchLibraryRootDirectories(libraryId)
            .mapNotNull { directory ->
                try {
                    operations.findFreeBytes(fs.getPath(directory.filePath))
                } catch (_: IOException) {
                    null
                }
            }.maxOrNull()

    private suspend fun findFreeBytes(connections: Map<DownloadProtocol, ConnectedDownloadClient>): Map<DownloadProtocol, Long> =
        coroutineScope {
            connections
                .map { (protocol, connection) ->
                    async {
                        val free = withTimeoutOrNull(CLIENT_TIME) {
                            try {
                                connection.ask { listOfNotNull(findFreeBytes()) }
                            } catch (_: DownloadClientException) {
                                null
                            }
                        }
                        free?.firstOrNull()?.let { protocol to it }
                    }
                }.awaitAll()
                .filterNotNull()
                .toMap()
        }
}

/** Festivals and other countries can have a movie a year earlier or later. The metadata only has one of the years. */
private fun findOtherYears(
    year: Int?,
    isShow: Boolean,
): Set<Int> = if (year == null || isShow) emptySet() else setOf(year - 1, year + 1)

/** The metadata doesn't say where a show is from, but some have a name like "Title (US)". */
private fun findCountries(
    names: Collection<String>,
    isShow: Boolean,
): Set<String> {
    if (!isShow) return emptySet()
    val keys = names.flatMap(::titleKeys).toSet()
    return names
        .mapNotNull { name ->
            val words = name.split(NAME_SEPARATOR).filter { it.isNotEmpty() }
            val hasOther = titleKeys(words.dropLast(1).joinToString(" ")).any { it in keys }
            words.lastOrNull()?.takeIf { it in TITLE_COUNTRIES && hasOther }
        }.toSet()
}

private val NAME_SEPARATOR = Regex("[ ()]+")

private fun String.isWithYear(title: String): Boolean = length == title.length + 4 && startsWith(title)

/** Files of the version first, then the best one. */
private val FILE_ORDER: Comparator<PresentFile> =
    compareBy<PresentFile> { !it.isBound }.thenBy { it.tier ?: Int.MAX_VALUE }.thenByDescending { it.points }.thenBy { it.id.value }

/** An ISO 639-2/T code, null when the metadata doesn't know it. */
private fun toLanguage(code: String?): String? = normalizeLanguage(if (code == CANTONESE) "zh" else code)
