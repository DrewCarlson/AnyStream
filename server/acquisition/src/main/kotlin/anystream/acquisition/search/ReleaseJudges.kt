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
import anystream.acquisition.decision.LibraryState
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.decision.SpaceSnapshot
import anystream.acquisition.decision.WantedItemState
import anystream.acquisition.decision.WantedRelease
import anystream.acquisition.decision.countPoints
import anystream.acquisition.decision.hasAired
import anystream.acquisition.decision.isSameAs
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.importing.FREE_BYTES_KEPT
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.importing.UnknownEpisodes
import anystream.acquisition.importing.UnknownFiles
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
import anystream.acquisition.wanted.isRenumbered
import anystream.acquisition.wanted.isWanted
import anystream.acquisition.wanted.toProfile
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.db.BlockedReleaseDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.ReplaceableFile
import anystream.db.TagsDao
import anystream.db.TitleNamesRow
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.Genre
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.ReleaseNumbering
import anystream.models.TitleAliasRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.PresentFileInfo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.nio.file.FileSystem
import kotlin.io.path.exists
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A search doesn't have to wait for a slow client, the space is checked again before the download. */
private val CLIENT_TIME = 5.seconds

private const val OTHER_NAMES_SEARCHED = 3
private val LATIN_LETTER = Regex("\\p{IsLatin}")
private val DIGIT = Regex("\\d")

private const val ANIME_LANGUAGE = "jpn"

/** The id of TMDB, as the name depends on the language. */
private const val ANIMATION_GENRE = 16

private const val MAX_BAD_ATTEMPTS = 5
private val ATTEMPT_TIME = 24.hours

/** The database only takes a limited number of values. */
private const val QUERY_IDS = 500

/** What doesn't have to be loaded again for each title of a round, like the names of all titles. */
class JudgingRound internal constructor(
    internal val names: Map<MediaType, List<TitleNamesRow>>,
    internal val aliases: Map<MediaType, List<TitleAliasRow>>,
    internal val blocked: List<BlockedReleaseRow>,
    /** What the clients have left on their disk. Missing when it isn't known. */
    internal val freeBytes: Map<DownloadProtocol, Long>,
    internal val space: SpaceSnapshot,
)

/** Loads everything that decides about releases: the title, its files and downloads, and the clients. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseJudges(
    private val targets: AcquisitionTargets,
    private val titles: TitleLoader,
    private val searchDao: TitleSearchDao,
    private val metadataDao: MetadataDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val dateDao: TitleReleaseDateDao,
    private val profileDao: QualityProfileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val acquisitionDao: AcquisitionDao,
    private val storedDao: ReleaseSearchDao,
    private val blockedDao: BlockedReleaseDao,
    private val tagsDao: TagsDao,
    private val clients: DownloadClients,
    private val space: SpaceCheck,
    private val unknownFiles: UnknownFiles,
    private val unknownEpisodes: UnknownEpisodes,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)
    private val locks = TitleLocks()

    /**
     * Nothing else is chosen for the title until the [action] has added its download, so that both don't take the same decision.
     * Must not be called again in the [action].
     */
    internal suspend fun <T> decide(
        titleId: MetadataId,
        action: suspend () -> T,
    ): T = locks.withLock(titleId, action)

    /** For looking at many titles one after the other, and not for longer than that. */
    suspend fun openRound(): JudgingRound = openRound(findConnections(), hasTitle = true)

    private suspend fun openRound(
        connections: Map<DownloadProtocol, ConnectedDownloadClient>,
        hasTitle: Boolean,
    ): JudgingRound {
        val types = if (hasTitle) listOf(MediaType.MOVIE, MediaType.TV_SHOW) else emptyList()
        return JudgingRound(
            names = types.associateWith { searchDao.findAllNames(it) },
            aliases = types.associateWith { searchDao.findAllAliases(it) },
            blocked = blockedDao.findAll(clock.now()),
            freeBytes = findFreeBytes(connections),
            space = space.openSnapshot(),
        )
    }

    private suspend fun findConnections(): Map<DownloadProtocol, ConnectedDownloadClient> =
        DownloadProtocol.entries.mapNotNull { protocol -> clients.findEnabled(protocol)?.let { protocol to it } }.toMap()

    /**
     * Throws an [AcquisitionException] when nothing can be downloaded for the target.
     *
     * @param target null for a search without a title.
     * @param chosenOrder the order that a person has just chosen for the episodes, before it's stored.
     * @param round null to load everything for this title.
     * @param firstFoundAt when its first good release was found. Null for what is stored with the title.
     * @param excludedItems episodes that may not be downloaded now, whatever a release has.
     * @param agreedFiles what a person has agreed to replace, as it was shown. Changed files aren't those anymore.
     */
    internal suspend fun load(
        target: AcquisitionTarget?,
        access: ContentAccess,
        chosenBy: ChosenBy = ChosenBy.PERSON,
        chosenOrder: String? = null,
        round: JudgingRound? = null,
        firstFoundAt: Instant? = null,
        excludedItems: Set<MetadataId> = emptySet(),
        agreedFiles: Collection<PresentFileInfo> = emptyList(),
    ): ReleaseJudge {
        val now = clock.now()
        val found = target?.let { targets.find(it, access) }
        val connections = findConnections()
        val present = round ?: openRound(connections, hasTitle = found != null)
        val library = found?.let { space.findOfLibrary(it.libraryId, it.version, present.space) }
        val items = found?.version?.let { version -> itemDao.findAll(found.items).filter { it.versionId == version.id } }.orEmpty()
        val foundAt = firstFoundAt ?: items.firstNotNullOfOrNull { it.storedSearchId }?.let { storedDao.find(it) }?.foundAt
        // Downloads of a person don't have to leave room for others.
        val isOfPerson = chosenBy == ChosenBy.PERSON
        val comingBytes = if (isOfPerson) 0 else space.countComingBytes(present.space)
        val state = DecisionState(
            now = now,
            chosenBy = chosenBy,
            protocols = connections.keys,
            library = library?.state ?: LibraryState.READY,
            freeLibraryBytes = library?.space?.let { it.freeBytes - if (isOfPerson) 0 else it.reservedBytes },
            reservedBytes = if (isOfPerson) FREE_BYTES_KEPT else maxOf(present.space.keptBytes, FREE_BYTES_KEPT),
            // One in the future comes from a wrong clock.
            firstFoundAt = foundAt?.coerceAtMost(now),
        )
        val subject = found?.let { loadTitle(it, target.keepsOthers, chosenOrder, state, items, present, excludedItems) }
        val agreed = subject?.files.orEmpty().filter { file -> agreedFiles.any { it.isSameAs(file) } }
        return ReleaseJudge(
            subject = subject,
            state = state.copy(agreedFiles = agreed.mapTo(mutableSetOf()) { it.id }),
            freeBytes = present.freeBytes.mapValues { (_, bytes) -> bytes - comingBytes },
            blocked = present.blocked
                .filter { it.metadataId == null || it.metadataId == found?.title?.id }
                .groupBy { it.protocol },
            parser = parser,
            chosenOrder = chosenOrder,
        )
    }

    /** Those of the [items] that are still there. Episodes can be gone from the metadata since they were stored. */
    internal suspend fun findExisting(items: Collection<MetadataId>): List<MetadataId> {
        val present = items
            .chunked(QUERY_IDS)
            .flatMap { metadataDao.findAllByIds(it) }
            .map { it.id }
            .toSet()
        return items.filter { it in present }
    }

    /** @param searchedRows of the movie or episodes that were searched. */
    private suspend fun loadTitle(
        found: FoundTarget,
        keepsOthers: Boolean,
        chosenOrder: String?,
        state: DecisionState,
        searchedRows: List<WantedItemRow>,
        round: JudgingRound,
        excludedItems: Set<MetadataId>,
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
        // A pack also has the others, and one of those can have been deleted or restored.
        val rows = if (isShow) found.version?.let { itemDao.findByVersions(listOf(it.id)) }.orEmpty() else searchedRows
        val rowsById = rows.associateBy { it.metadataId }
        val videosByItem = mutableMapOf<MetadataId, MutableList<ReplaceableFile>>()
        val otherVersions = wantedTitle?.versions.orEmpty().map { it.id } - setOfNotNull(found.version?.id)
        val videos = releaseDao
            .findVideos(found.libraryId, items.map { it.id })
            // Those of another version aren't touched.
            .filter { it.release?.versionId !in otherVersions }
        for (video in videos) for (id in video.titleIds) videosByItem.getOrPut(id, ::mutableListOf) += video
        val files = videos.map { it.toPresentFile(found.version?.id, profile, language, it.readName()) }
        val downloads = findDownloads(found, profile, language)
        val deleted = findDeleted(videos, state)
        // A person who picks a release sees the folder, or wants another file in any case.
        val canHaveUnknownFile = state.chosenBy != ChosenBy.PERSON && state.library != LibraryState.DISCONNECTED
        val unknownItems = when {
            !canHaveUnknownFile -> emptySet()
            isShow -> unknownEpisodes.find(found.libraryId, found.version, title, videos)
            unknownFiles.hasAny(found.libraryId, found.version, title, videos) -> setOf(found.title.id)
            else -> emptySet()
        }
        val filesByItem = mutableMapOf<MetadataId, MutableList<PresentFile>>()
        for (file in files) for (id in file.items) filesByItem.getOrPut(id, ::mutableListOf) += file
        val earlier = found.version?.let { acquisitionDao.findByVersion(it.id) }.orEmpty()
        val wanted = WantedRelease(
            items = items.map { item ->
                val row = rowsById[item.id]
                // For movies it depends on several dates, and on what the user wants.
                val availableAt = if (isShow) item.firstAvailableAt else row?.availableAt
                val videosOfItem = videosByItem[item.id].orEmpty()
                val filesOfItem = filesByItem[item.id].orEmpty()
                // A request never brings another file, also when the row doesn't know about the present one yet.
                val wantedRow = if (videosOfItem.isEmpty()) row else row?.copy(requestGrantedAt = null)
                val wasThere = videosOfItem.isNotEmpty() || (row != null && row.fileState != WantedFileState.NONE)
                WantedItemState(
                    id = item.id,
                    seasonId = item.parentId.takeIf { isShow },
                    number = item.index.takeIf { isShow },
                    isMonitored = found.version != null && (!isShow || row != null) && isWanted(found.version, wantedRow),
                    isAvailable = if (isShow) hasAired(availableAt, state.now) else availableAt != null && availableAt <= state.now,
                    availableAt = availableAt,
                    runtime = title.findEpisode(item.id)?.runtime ?: item.runtime ?: title.runtime,
                    file = if (keepsOthers) null else filesOfItem.minWithOrNull(FILE_ORDER),
                    hasUnboundFile = !keepsOthers && filesOfItem.any { it.isBound } && filesOfItem.any { !it.isBound },
                    downloads = downloads[item.id].orEmpty(),
                    isFileGone = wasThere && videosOfItem.all { it.link.id in deleted },
                    hasUnknownFile = item.id in unknownItems,
                    keepsFile = row?.keepsFile == true,
                    hasTooManyAttempts = earlier.count { it.isBadAttempt(item.id, state.now, row?.attemptsResetAt) } >= MAX_BAD_ATTEMPTS,
                    isFileUnclear = isShow && row?.fileState == WantedFileState.UNCLEAR,
                    isOnlySuggested = isShow && row?.suggestsBecause != null,
                    isRenumbered = isShow && row?.isRenumbered == true,
                )
            },
            searchedItems = found.items.toSet(),
            isShow = isShow,
            originalLanguage = language,
            isManagedElsewhere = found.version?.managedBy != null,
            excludedItems = excludedItems,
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
            matcher = TitleMatcher(known, findNamesakes(found.title.id, known, round)),
            numbers = if (chosenOrder == null) title.numbers else title.numbers?.withConfirmedOrder(chosenOrder),
            importedReleases = videos
                .filter { file -> isShow || file.titleIds.any { it in searched } }
                .mapNotNull { file -> file.release?.releaseTitle?.let { it.lowercase() to file.titleIds } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, ids) -> ids.flatten().toSet() },
            earlierDownloads = earlier.findUnwanted(videos.filter { it.link.id !in deleted }, rowsById, state.now, isShow),
            numbering = wantedTitle?.title?.numbering ?: if (isShow) recognizeNumbering(title, language) else null,
            searchNames = SearchNames(
                title = title.title,
                others = findOtherNames(title, aliases, language, profile),
                year = title.year,
                otherYears = if (isShow) emptySet() else findYearsOfReleases(title.id, title.year),
                imdbId = title.imdbId ?: info?.imdbId,
                tmdbId = title.tmdbId,
                tvdbId = info?.tvdbId,
                originalLanguage = language,
            ),
            hasNamesake = isShow && wantedTitle?.title?.namesake == Namesake.FOUND,
        )
    }

    private suspend fun recognizeNumbering(
        title: ImportTitle,
        language: String?,
    ): ReleaseNumbering? =
        when {
            title.isDaily -> ReleaseNumbering.DAILY
            language == ANIME_LANGUAGE && tagsDao.findGenresForMetadata(title.id).any { it.isAnimation } -> ReleaseNumbering.ABSOLUTE
            else -> null
        }

    /** Many movies come to some countries only in the year after the first ones, and their releases can have either year. */
    private suspend fun findYearsOfReleases(
        id: MetadataId,
        first: Int?,
    ): Set<Int> {
        if (first == null) return emptySet()
        return dateDao
            .findAll(listOf(id))[id]
            .orEmpty()
            .map { it.date.year }
            .filterTo(mutableSetOf()) { it in findOtherYears(first, isShow = false) }
    }

    /** Only shown to people, as such a file belongs to no version. A name without a source says too little. */
    private fun ReplaceableFile.readName(): ReleaseName? =
        link.filePath
            ?.takeIf { release == null }
            ?.let { parser.parseFile(it.replace('\\', '/').substringAfterLast('/')) }
            ?.takeIf { it.quality.source != null }

    /**
     * Files that the library still knows and that aren't on its disk anymore. Only looked for when nobody has picked the release,
     * and a disk that isn't connected says nothing about them.
     */
    private suspend fun findDeleted(
        videos: List<ReplaceableFile>,
        state: DecisionState,
    ): Set<MediaLinkId> {
        if (state.chosenBy == ChosenBy.PERSON || state.library == LibraryState.DISCONNECTED) return emptySet()
        return runInterruptible(Dispatchers.IO) {
            videos
                .map { it.link }
                .filter { link -> link.filePath?.let(fs::getPath)?.exists() == false }
                .map { it.id }
                .toSet()
        }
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
                    points = acquisition.points ?: name?.let { profile.countPoints(it, acquisition.sizeBytes, language) } ?: 0,
                    release = name,
                    isStalled = acquisition.isSuperseded,
                )
                items.filter { it.state == AcquisitionItemState.WANTED }.map { it.metadataId to download }
            }.groupBy({ it.first }, { it.second })
    }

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
    private fun findNamesakes(
        id: MetadataId,
        wanted: KnownTitle,
        round: JudgingRound,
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

        return round.names.flatMap { (type, rows) ->
            val aliases = round.aliases[type]
                .orEmpty()
                .filter { it.metadataId != id && canBeSame(it.title) }
                .groupBy({ it.metadataId }, { it.title })
            rows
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

    /** Throws a [DownloadClientException] when the client doesn't answer. */
    internal suspend fun checkClient(protocol: DownloadProtocol) {
        clients.findEnabled(protocol)?.ask { list(onlyOwn = true) }
    }

    /** Whether all clients tell what they have left on their disk. */
    internal suspend fun isFreeSpaceKnown(): Boolean {
        val connections = findConnections()
        return findFreeBytes(connections).keys == connections.keys
    }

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

private val Genre.isAnimation: Boolean get() = tmdbId == ANIMATION_GENRE || name.equals("Animation", ignoreCase = true)

/** When it was over. One in the future comes from a wrong clock, and counts as now. */
private fun AcquisitionRow.findEnd(now: Instant): Instant = (finishedAt ?: importedAt ?: completedAt ?: createdAt).coerceAtMost(now)

/** Whether the server downloaded something for the [item] lately that wasn't good enough. */
private fun AcquisitionEntry.isBadAttempt(
    item: MetadataId,
    now: Instant,
    resetAt: Instant?,
): Boolean {
    if (acquisition.chosenBy != ChosenBy.SERVER) return false
    val state = items.find { it.metadataId == item }?.state ?: return false
    val isFailed = acquisition.state == AcquisitionState.FAILED && acquisition.reason?.isFaultOfRelease == true
    val end = acquisition.findEnd(now)
    return (isFailed || state == AcquisitionItemState.SKIPPED) && end > now - ATTEMPT_TIME && (resetAt == null || end > resetAt)
}

/**
 * Those that a person cancelled, that weren't better than the file, or whose file is still there. Failed ones can be blocked instead.
 * For episodes also those that had it before or didn't have it at all, while the same pack can still come for one that it left out.
 */
private fun List<AcquisitionEntry>.findUnwanted(
    present: List<ReplaceableFile>,
    rows: Map<MetadataId, WantedItemRow>,
    now: Instant,
    isShow: Boolean,
): List<EarlierDownload> {
    val ofFiles = present
        .mapNotNull { file -> file.release?.acquisitionId?.let { it to file.titleIds } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, ids) -> ids.flatten().toSet() }
    return map { (acquisition, items) ->
        val end = acquisition.findEnd(now)
        val unwanted = items.filter { item ->
            val resetAt = rows[item.metadataId]?.releasesResetAt
            val isUnwanted = acquisition.state == AcquisitionState.CANCELLED ||
                ofFiles[acquisition.id]?.contains(item.metadataId) == true ||
                item.state == AcquisitionItemState.SKIPPED ||
                (isShow && item.state != AcquisitionItemState.WANTED)
            isUnwanted && (resetAt == null || end > resetAt)
        }
        EarlierDownload(acquisition, unwanted.map { it.metadataId }.toSet())
    }.filter { it.items.isNotEmpty() }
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
    compareBy<PresentFile> { !it.isBound }.thenBy { it.tier ?: Int.MAX_VALUE }.thenByDescending { it.points ?: 0 }.thenBy { it.id.value }
