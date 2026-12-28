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
package anystream.service.imports.programs

import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.EpisodeToMonitor
import anystream.acquisition.migration.SonarrEpisode
import anystream.acquisition.migration.SonarrFile
import anystream.acquisition.migration.SonarrHistory
import anystream.acquisition.migration.SonarrShow
import anystream.acquisition.migration.SonarrShowDetails
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.findSeasonValues
import anystream.acquisition.migration.merge
import anystream.acquisition.migration.readRelease
import anystream.acquisition.migration.toInfo
import anystream.acquisition.release.ReleaseParser
import anystream.db.StoredChoices
import anystream.db.WantedTitle
import anystream.json
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.PROGRAM_NOTES_MAX
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue
import anystream.util.ObjectId
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import kotlin.time.Clock

private const val SHOWS_AT_ONCE = 20
private const val NOT_FOUND = "AnyStream couldn't find this show. Add it by hand and import again."
private const val OTHER_IDS = "Its ids belong to different shows in AnyStream."

/** Which show of the server one of Sonarr is. */
private class FoundShow(
    /** Null when the server doesn't have it. */
    val id: MetadataId?,
    val tmdbId: Int?,
    val problem: String? = null,
)

/** What the server knows of a group of shows. */
private class ShowsHere(
    val episodes: Map<MetadataId, List<EpisodeInfo>>,
    val wanted: Map<MetadataId, WantedTitle>,
    val choices: Map<MetadataId, StoredChoices>,
    val withChosenFile: Set<Pair<WantedVersionId, MetadataId>>,
    /** By the ids of the files of the program. */
    val files: Map<Int, KnownFileRow>,
    val furtherEpisodes: Map<MediaLinkId, List<MetadataId>>,
) {
    fun findEpisodes(file: KnownFileRow): Set<MetadataId> = setOfNotNull(file.link.metadataId) + furtherEpisodes[file.link.id].orEmpty()
}

/**
 * Compares shows with the server. Doesn't change anything.
 *
 * It's also needed while importing, as the episodes of a show aren't known before it was added. So it doesn't keep what was read.
 */
internal class ShowPlanner(
    basics: PlannerBasics,
    private val lookup: ShowLookup,
    private val history: SonarrHistory,
    private val parser: ReleaseParser,
    private val clock: Clock,
) : TitlePlanner<PlannedShow>(basics, ImportRecordKind.SHOW, titleName = "show", itemName = "episode") {
    suspend fun plan(
        shows: List<SonarrShowDetails>,
        onProgress: ProgramProgress,
    ): List<PlannedShow> {
        val found = findShows(shows.map { it.show }, onProgress)
        return shows.chunked(SHOWS_AT_ONCE).flatMapIndexed { index, group ->
            onProgress("Comparing the shows", index * SHOWS_AT_ONCE, shows.size)
            plan(group, found)
        }
    }

    /** The same for one that was added since. */
    suspend fun planAdded(
        show: PlannedShow,
        id: MetadataId,
    ): PlannedShow {
        val details = checkNotNull(show.details)
        // Sonarr can have a wrong TMDB id.
        val isOther = lookup.findShows(listOf(id)).any { it.contradicts(details.show) }
        val found = FoundShow(id, show.tmdbId, OTHER_IDS.takeIf { isOther })
        return plan(listOf(details), mapOf(details.show.id to found)).single()
    }

    /** Only by ids, as several shows can have the same name. */
    private suspend fun findShows(
        shows: List<SonarrShow>,
        onProgress: ProgramProgress,
    ): Map<Int, FoundShow> {
        val takenVersions = shows.associate { it.id to findRecord(it.toTitle())?.localId }
        val versions = lookup.findVersions(takenVersions.values.filterNotNull())
        val known = lookup.findShows(
            tmdbIds = shows.map { it.tmdbId }.filter { it > 0 },
            tvdbIds = shows.map { it.tvdbId }.filter { it > 0 },
            imdbIds = shows.mapNotNull { it.knownImdbId },
        )
        val byTmdbId = known.filter { it.tmdbId != null }.distinctBy { it.tmdbId }.associateBy { it.tmdbId }
        val byTvdbId = known.groupBy { it.tvdbId }
        val byImdbId = known.groupBy { it.imdbId }
        val found = shows.withIndex().associate { (index, show) ->
            onProgress("Looking for the shows", index, shows.size)
            val taken = versions[takenVersions[show.id]]
            val others = (byTvdbId[show.tvdbId.takeIf { it > 0 } ?: -1].orEmpty() + byImdbId[show.knownImdbId ?: ""].orEmpty())
                .distinctBy { it.id }
            show.id to when {
                taken != null -> FoundShow(taken.metadataId, show.tmdbId.takeIf { it > 0 })
                else -> findShow(show, byTmdbId[show.tmdbId.takeIf { it > 0 }], others)
            }
        }
        val same = found.values
            .filter { it.problem == null }
            .groupingBy { it.id?.value ?: it.tmdbId }
            .eachCount()
        return found.mapValues { (_, show) ->
            val count = same[show.id?.value ?: show.tmdbId] ?: 0
            if (show.problem != null || count < 2) {
                show
            } else {
                FoundShow(show.id, show.tmdbId, "Sonarr has it as $count shows. AnyStream has it as one.")
            }
        }
    }

    private suspend fun findShow(
        show: SonarrShow,
        withTmdbId: KnownShowIds?,
        others: List<KnownShowIds>,
    ): FoundShow {
        val all = (listOfNotNull(withTmdbId) + others).distinctBy { it.id }
        val only = all.singleOrNull()
        return when {
            only != null && only.contradicts(show) -> FoundShow(only.id, only.tmdbId, OTHER_IDS)
            only != null -> FoundShow(only.id, only.tmdbId)
            all.isNotEmpty() -> FoundShow(null, null, OTHER_IDS)
            show.tmdbId > 0 -> FoundShow(null, show.tmdbId)
            else -> askProvider(show)
        }
    }

    private fun KnownShowIds.contradicts(show: SonarrShow): Boolean =
        (tvdbId != null && show.tvdbId > 0 && tvdbId != show.tvdbId) || (tmdbId != null && show.tmdbId > 0 && tmdbId != show.tmdbId)

    private suspend fun askProvider(show: SonarrShow): FoundShow {
        val tmdbId = lookup.findTmdbId(show.title, show.year.takeIf { it > 0 }, show.tvdbId.takeIf { it > 0 }, show.knownImdbId)
            ?: return FoundShow(null, null, NOT_FOUND)
        val present = lookup.findShows(listOf(tmdbId), emptyList(), emptyList()).firstOrNull()
        return FoundShow(present?.id, tmdbId)
    }

    private suspend fun plan(
        shows: List<SonarrShowDetails>,
        found: Map<Int, FoundShow>,
    ): List<PlannedShow> {
        val ids = shows.mapNotNull { found.getValue(it.show.id).id }.distinct()
        val wanted = lookup.findWanted(ids)
        val paths = shows
            .flatMap { details -> details.files.map { it to details.show } }
            .mapNotNull { (file, show) -> basics.folders.toServer(file.findPath(show))?.let { file.id to "$it" } }
            .toMap()
        val files = lookup.findFiles(paths.values.toSet())
        val here = ShowsHere(
            episodes = lookup.findEpisodes(ids),
            wanted = wanted,
            choices = lookup.findChoices(ids),
            withChosenFile = lookup.findWithChosenFile(wanted.values.flatMap { it.versions }.map { it.id }),
            files = paths.mapNotNull { (id, path) -> files[path]?.let { id to it } }.toMap(),
            furtherEpisodes = lookup.findFurtherEpisodes(files.values.map { it.link.id }),
        )
        return shows.map { plan(it, found.getValue(it.show.id), here) }
    }

    private suspend fun plan(
        details: SonarrShowDetails,
        found: FoundShow,
        here: ShowsHere,
    ): PlannedShow {
        val show = details.show
        val there = show.toTitle()
        val place = basics.folders.findPlace(show.path)
        val problem = when {
            show.tvdbId <= 0 -> "Sonarr has no TheTVDB id for it."
            found.problem != null -> found.problem
            else -> findProblem(there, place)
        }
        if (problem != null || place == null) return planImpossible(there, found.id, problem)
        val id = found.id ?: return planNew(details, found, place)
        val row = findRecord(there)
        val known = row?.read<ShowRecord>()?.values

        val episodes = here.episodes[id].orEmpty()
        val orders = lookup.findOrders(id, episodes)
        val map = map(details, found, id, episodes, orders, here)
        if (!map.isPossible) {
            val otherNumbers = "Its episodes are numbered differently in Sonarr, and most of them couldn't be matched."
            return planImpossible(there, id, otherNumbers)
        }

        val wanted = here.wanted[id]
        val owners = details.files.mapNotNullTo(mutableSetOf()) { here.files[it.id]?.release?.versionId }
        val match = findVersion(there, place, wanted, owners)
        if (match.problem != null) return planImpossible(there, id, match.problem)
        val version = match.version
        val knownIfTaken = known.takeIf { match.taken != null }
        val merged = MergedShow(knownIfTaken, merge(there, place, match, known), show.numbering, wanted?.title)
        val choices = here.choices[id] ?: StoredChoices()
        val present = PresentMonitoring(wanted != null, wanted?.title?.rule, wanted?.title?.ruleSetAt, orders.applied, choices)
        val monitoring = findMonitoring(details, episodes, map)
        val episodesMerged = monitoring.merge(knownIfTaken?.episodes, present, clock.now())

        val versionId = version?.id ?: WantedVersionId(ObjectId.next())
        val files = FilePlanner(details, map, id, match, wanted, here).plan()
        val presentFileRecords = findFileRecords(there)
        val presentByKey = presentFileRecords.associateBy { it.remoteKey }
        val hasNewFiles = files.any { it.record.isNew(presentByKey) } || files.size < presentByKey.size
        val changes = merged.changes + episodesMerged.changes + if (hasNewFiles) ValueChange.THERE else ValueChange.NONE
        val group = findGroup(known, match, changes)
        val notes = findNotes(monitoring, episodesMerged, map, files)
        val texts = ValueTexts(basics.program, isFirst = known == null)
        return PlannedShow(
            item = createItem(
                there = there,
                group = group,
                metadataId = id,
                values = merged.describe(texts, basics.profileNames) + episodesMerged.describe(texts, present, monitoring),
                problem = otherLibrary.takeIf { match.isInOtherLibrary },
                notes = notes.take(PROGRAM_NOTES_MAX),
                noteCount = notes.size,
                isPreselected = isPreselected(group, version),
            ),
            remoteId = show.tvdbId,
            tmdbId = found.tmdbId,
            metadataId = id,
            versionId = versionId,
            version = version,
            title = wanted?.title,
            choices = choices,
            episodes = episodes.fingerprint(),
            target = merged.toTarget(version?.libraryId ?: place.libraryId, episodesMerged, orders.applied),
            files = files.mapNotNull { it.file },
            record = PlannedRecord(
                kind = ImportRecordKind.SHOW,
                remoteKey = there.key,
                localId = versionId.value,
                value = json.encodeToString(ShowRecord(show.title, show.year, show.id, merged.toKnown(episodesMerged.known))),
            ),
            fileRecords = files.map { it.record },
            presentRecord = row,
            presentFileRecords = presentFileRecords,
            unknownSourceCount = files.count {
                it.file
                    ?.release
                    ?.release
                    ?.quality
                    ?.let { quality -> quality.source == null } == true
            },
        )
    }

    private suspend fun map(
        details: SonarrShowDetails,
        found: FoundShow,
        id: MetadataId,
        episodes: List<EpisodeInfo>,
        orders: StoredOrders,
        here: ShowsHere,
    ): EpisodeMap {
        val sideThere = details.episodes.map { EpisodeThere(it.id, it.seasonNumber, it.episodeNumber, it.title, it.airsOn) }
        val sideHere = episodes.mapNotNull { episode ->
            val (season, number) = orders.usual[episode.id] ?: return@mapNotNull null
            EpisodeHere(episode.id, season, number, episode.title, episode.airsAt?.toLocalDateTime(TimeZone.UTC)?.date)
        }
        val byFile = details.episodes.groupBy({ it.episodeFileId }, { it.id })
        val shared = details.files.mapNotNull { file ->
            val present = here.files[file.id]?.takeIf { it.isPresent && it.link.sizeBytes == file.size && it.link.rootMetadataId == id }
            val idsHere = present?.let(here::findEpisodes).orEmpty()
            val idsThere = byFile[file.id].orEmpty()
            if (idsHere.isEmpty() || idsThere.isEmpty()) null else SharedFile(idsThere.toSet(), idsHere)
        }
        val map = EpisodeMapper.map(sideThere, sideHere, shared, orders.others)
        if (!map.needsAiredOrder || found.tmdbId == null) return map
        val aired = lookup.findAiredOrder(found.tmdbId, episodes) ?: return map
        return EpisodeMapper.map(sideThere, sideHere, shared, orders.others, aired)
    }

    private fun findMonitoring(
        details: SonarrShowDetails,
        episodes: List<EpisodeInfo>,
        map: EpisodeMap,
    ): RemoteMonitoring {
        val there = mutableMapOf<MetadataId, MutableList<SonarrEpisode>>()
        for (episode in details.episodes) {
            for (id in map.certain[episode.id].orEmpty()) there.getOrPut(id) { mutableListOf() } += episode
        }
        val pairs = episodes.flatMap { episode ->
            val season = episode.season
            if (season == null) emptyList() else there[episode.id].orEmpty().map { season to it }
        }
        return RemoteMonitoring(
            episodes = episodes.map { episode ->
                EpisodeToMonitor(
                    id = episode.id,
                    season = episode.season,
                    airsAt = episode.airsAt,
                    isMonitored = there[episode.id]?.any { it.monitored },
                    isUnclear = episode.id !in there && episode.id in map.unclearHere,
                )
            },
            seasons = details.show.findSeasonValues(pairs),
            monitorsNewSeasons = details.show.monitorsNewSeasons,
        )
    }

    private fun findNotes(
        monitoring: RemoteMonitoring,
        merged: MergedMonitoring,
        map: EpisodeMap,
        files: List<FoundFile>,
    ): List<String> {
        val now = clock.now()
        val onlyHere = monitoring.episodes.count { episode ->
            episode.isMonitored == null && !episode.isUnclear && episode.season != 0 && episode.airsAt.let { it != null && it <= now }
        }
        val own = merged.changes.count { it == ValueChange.BOTH } + merged.episodes.values.count { it.change == ValueChange.HERE }
        val deleted = files.count { it.isDeleted }
        val summary = listOfNotNull(
            when (onlyHere) {
                0 -> null
                1 -> "1 episode isn't monitored because Sonarr doesn't have it."
                else -> "$onlyHere episodes aren't monitored because Sonarr doesn't have them."
            },
            when (own) {
                0 -> null
                1 -> "1 choice stays as it was set in AnyStream."
                else -> "$own choices stay as they were set in AnyStream."
            },
            when (deleted) {
                0 -> null
                1 -> "1 episode was deleted in Sonarr. It isn't downloaded again."
                else -> "$deleted episodes were deleted in Sonarr. They aren't downloaded again."
            },
        )
        val unclear = map.unclear
            .sortedWith(compareBy({ it.episode.season }, { it.episode.number }))
            .map { "${toLabel(it.episode.season, it.episode.number)}: ${it.reason.text}" }
        return summary + unclear + files.mapNotNull { file -> file.record.problem?.let { "${file.label}: $it" } }
    }

    private fun planNew(
        details: SonarrShowDetails,
        found: FoundShow,
        place: TitlePlace,
    ): PlannedShow {
        val show = details.show
        val there = show.toTitle()
        val row = findRecord(there)
        val nothing = VersionHere(taken = null, version = null, isInOtherLibrary = false)
        val merged = MergedShow(null, merge(there, place, nothing, known = null), show.numbering, present = null)
        val regular = details.episodes.filter { it.seasonNumber > 0 }
        val wasTaken = row?.read<ShowRecord>()?.values != null
        return PlannedShow(
            item = createItem(
                there = there,
                group = if (wasTaken) ProgramPreviewGroup.REMOVED_HERE else ProgramPreviewGroup.NEW,
                metadataId = null,
                values = merged.describe(ValueTexts(basics.program, isFirst = true), basics.profileNames) +
                    ProgramPreviewValue("Monitored episodes", "${regular.count { it.monitored }} of ${regular.size}"),
            ),
            remoteId = show.tvdbId,
            tmdbId = found.tmdbId,
            metadataId = null,
            versionId = WantedVersionId(row?.localId.orEmpty()),
            target = merged.toTarget(place.libraryId, episodes = null, order = ""),
            record = PlannedRecord(
                kind = ImportRecordKind.SHOW,
                remoteKey = there.key,
                localId = null,
                value = createValue(there, known = null),
            ),
            presentRecord = row,
            presentFileRecords = findFileRecords(there),
            details = details,
        )
    }

    override fun createUntaken(
        remoteId: Int,
        item: ProgramPreviewItem,
        version: WantedVersionRow?,
        versionId: WantedVersionId,
        record: PlannedRecord?,
        fileRecords: List<PlannedRecord>,
        presentRecord: ImportRecordRow?,
        presentFileRecords: List<ImportRecordRow>,
    ) = PlannedShow(
        item = item,
        remoteId = remoteId,
        metadataId = item.metadataId,
        versionId = versionId,
        version = version,
        record = record,
        fileRecords = fileRecords,
        presentRecord = presentRecord,
        presentFileRecords = presentFileRecords,
    )

    override fun createValue(
        there: TitleThere,
        known: TitleRecord?,
    ): String = json.encodeToString(ShowRecord(there.title, there.year, there.id, (known as? ShowRecord)?.values))

    /** One file of the program, or an episode that somebody has deleted there. */
    private class FoundFile(
        val label: String,
        val record: PlannedRecord,
        /** Null when nothing is stored for the file itself. */
        val file: PlannedFile? = null,
        val isDeleted: Boolean = false,
    )

    private inner class FilePlanner(
        private val details: SonarrShowDetails,
        map: EpisodeMap,
        private val showId: MetadataId,
        private val match: VersionHere,
        private val wanted: WantedTitle?,
        private val here: ShowsHere,
    ) {
        private val show = details.show
        private val there = show.toTitle()
        private val certain = map.certain
        private val unclear = map.unclear.associateBy { it.episode.id }
        private val present = findFileRecords(there).associateBy { it.remoteKey }
        private val originalLanguage = show.originalLanguage?.let { ArrValues.SONARR.findLanguage(it.id) }

        fun plan(): List<FoundFile> {
            val order = compareBy<SonarrEpisode>({ it.seasonNumber }, { it.episodeNumber })
            val byFile = details.episodes
                .filter { it.episodeFileId > 0 }
                .sortedWith(order)
                .groupBy { it.episodeFileId }
            val filesById = details.files.associateBy { it.id }
            val files = byFile.map { (id, episodes) -> filesById[id]?.let { plan(it, episodes) } ?: planUnknown(id, episodes) }
            val unknown = details.episodes.filter { it.hasFile && it.episodeFileId <= 0 }.map { planUnknown(0, listOf(it)) }
            val deleted = details.episodes
                .filterNot { it.hasAnyFile() }
                .sortedWith(order)
                .mapNotNull(::planDeleted)
            return (files + unknown + deleted).distinctBy { it.record.remoteKey }
        }

        private fun plan(
            file: SonarrFile,
            episodes: List<SonarrEpisode>,
        ): FoundFile {
            val found = here.files[file.id]
            val mapped = episodes.flatMapTo(mutableSetOf()) { certain[it.id].orEmpty() }
            val problem = findProblem(file, found, episodes, mapped)
            val record = episodes.toRecord(file.id, file.size, problem, found?.link?.id.takeIf { problem == null })
            val isTaken = problem == null && record.isNew(present) && found?.release?.origin != ReleaseOrigin.IMPORTED
            val planned = found?.takeIf { isTaken }?.let {
                val titles = listOf(show.title) + episodes.map { episode -> episode.title }
                PlannedFile(
                    linkId = it.link.id,
                    path = checkNotNull(it.link.filePath),
                    sizeBytes = file.size,
                    titleIds = mapped,
                    release = file.toInfo(history, titles.filter { title -> title.isNotEmpty() }).readRelease(parser, ArrValues.SONARR),
                    originalLanguage = originalLanguage,
                    importedAt = file.dateAdded,
                    present = it.release,
                    record = record,
                )
            }
            return FoundFile(episodes.first().label, record, planned)
        }

        /** Sonarr says that there is a file, but not which. */
        private fun planUnknown(
            fileId: Int,
            episodes: List<SonarrEpisode>,
        ) = FoundFile(episodes.first().label, episodes.toRecord(fileId, 0, unknownFile, linkId = null))

        /** Once somebody has deleted a file there, it stays deleted, also when Sonarr has forgotten its history. */
        private fun planDeleted(episode: SonarrEpisode): FoundFile? {
            val isDeleted = episode.id in history.deletedEpisodes ||
                present[listOf(episode).key]?.read<FileRecord>()?.isDeleted == true
            if (!isDeleted) return null
            val record = listOf(episode).toRecord(0, 0, problem = null, linkId = null, isDeleted = true)
            return FoundFile(episode.label, record, isDeleted = true)
        }

        private fun findProblem(
            file: SonarrFile,
            found: KnownFileRow?,
            episodes: List<SonarrEpisode>,
            mapped: Set<MetadataId>,
        ): String? {
            val version = match.version
            val hasOthers = found == null || episodes.any { it.id !in certain } || here.findEpisodes(found) != mapped
            val isOtherChosen = version != null && mapped.any { (version.id to it) in here.withChosenFile }
            return findFileProblem(found, file.size, found?.link?.rootMetadataId, showId, match)
                ?: "Its file has other episodes in AnyStream, or it isn't certain which ones.".takeIf { hasOthers }
                ?: findChoice(found, version, wanted, "it".takeIf { isOtherChosen })
        }

        private fun List<SonarrEpisode>.toRecord(
            fileId: Int,
            size: Long,
            problem: String?,
            linkId: MediaLinkId?,
            isDeleted: Boolean = false,
        ): PlannedRecord {
            // It could be any of them, so none is downloaded in its place later.
            val ids = flatMap { certain[it.id] ?: unclear[it.id]?.candidates.orEmpty() }.distinct().sortedBy { it.value }
            return PlannedRecord(
                kind = ImportRecordKind.FILE,
                remoteKey = key,
                localId = linkId?.value,
                value = json.encodeToString(FileRecord("${show.title} ${first().label}", fileId, size, ids, isDeleted)),
                problem = problem,
            )
        }

        private val List<SonarrEpisode>.key: String get() = first().let { "${there.key}:${it.seasonNumber}x${it.episodeNumber}" }
    }
}

private fun SonarrShow.toTitle() =
    TitleThere(
        key = if (tvdbId > 0) "$tvdbId" else "id-$id",
        id = id,
        title = title,
        year = year,
        path = path,
        isMonitored = monitored,
        profileId = qualityProfileId,
    )

internal fun List<SonarrShow>.findShowIds(): Map<Int, Int> = filter { it.tvdbId > 0 }.associate { it.tvdbId to it.id }

private val SonarrShow.knownImdbId: String? get() = imdbId?.ifBlank { null }

private val SonarrEpisode.label: String get() = toLabel(seasonNumber, episodeNumber)

private fun toLabel(
    season: Int,
    number: Int,
): String = "S${"$season".padStart(2, '0')}E${"$number".padStart(2, '0')}"

private fun SonarrFile.findPath(show: SonarrShow): String = path.ifEmpty { "${show.path.trimEnd('/', '\\')}/$relativePath" }

private val KnownFileRow.isPresent: Boolean get() = link.missingSince == null

/** @param present by their keys. */
private fun PlannedRecord.isNew(present: Map<String, ImportRecordRow>): Boolean = !isSame(present[remoteKey])
