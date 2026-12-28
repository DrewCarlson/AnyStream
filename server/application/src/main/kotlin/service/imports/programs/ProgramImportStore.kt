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

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.toRow
import anystream.acquisition.wanted.Availability
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.tables.records.BlockedReleaseRecord
import anystream.db.tables.records.ImportSourceRecord
import anystream.db.tables.records.LibraryImportRecord
import anystream.db.tables.records.QualityProfileRecord
import anystream.db.tables.records.ReleaseProviderRecord
import anystream.db.tables.records.WantedTitleRecord
import anystream.db.tables.references.BLOCKED_RELEASE
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.IMPORT_RECORD
import anystream.db.tables.references.IMPORT_SOURCE
import anystream.db.tables.references.LIBRARY_IMPORT
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.QUALITY_PROFILE
import anystream.db.tables.references.RELEASE_PROVIDER
import anystream.db.tables.references.TITLE_RELEASE_DATE
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.json
import anystream.models.AcquisitionReason
import anystream.models.BlockedReleaseRow
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseProviderRow
import anystream.models.TitleAvailability
import anystream.models.TitleReleaseDateRow
import anystream.models.UserId
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

private const val VALUES_AT_ONCE = 1000

/** A video of the server and the release that it's from. */
internal class KnownFileRow(
    val link: MediaLink,
    val release: MediaLinkReleaseRow?,
)

/** What was stored of one step. */
internal class StoredImport(
    val counts: Map<ImportRecordKind, Int>,
    /** What has changed since the preview. */
    val skippedCount: Int,
)

/** @property titles by their TMDB ids. */
internal class StoredTitles(
    val import: StoredImport,
    val titles: Map<Int, MetadataId>,
)

/** Stores each step of an import in one transaction, and only what still is like at the preview. */
@SingleIn(ServerScope::class)
@Inject
class ProgramImportStore(
    private val db: DSLContext,
) {
    /** Also those that are missing at the moment. */
    internal suspend fun findFiles(paths: Set<String>): Map<String, KnownFileRow> {
        val links = paths.chunked(VALUES_AT_ONCE).flatMap { chunk ->
            db.selectFrom(MEDIA_LINK).where(MEDIA_LINK.FILE_PATH.`in`(chunk)).awaitInto<MediaLink>()
        }
        val releases = db.findReleases(links.map { it.id })
        return links.associate { checkNotNull(it.filePath) to KnownFileRow(it, releases[it.id]) }
    }

    /** The present videos with any of the [sizes]. */
    internal suspend fun findVideos(sizes: Set<Long>): List<KnownVideo> =
        sizes.chunked(VALUES_AT_ONCE).flatMap { chunk ->
            db
                .selectFrom(MEDIA_LINK)
                .where(
                    MEDIA_LINK.SIZE_BYTES.`in`(chunk),
                    MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                    MEDIA_LINK.MISSING_SINCE.isNull,
                    MEDIA_LINK.FILE_PATH.isNotNull,
                ).awaitInto<MediaLink>()
                .map { KnownVideo(checkNotNull(it.filePath), checkNotNull(it.sizeBytes)) }
        }

    internal suspend fun findVersions(ids: Collection<String>): Map<String, WantedVersionRow> =
        db.findVersionsById(ids.map(::WantedVersionId))

    internal suspend fun findTitles(profiles: Collection<QualityProfileId>): List<MetadataId> =
        db
            .selectDistinct(WANTED_VERSION.METADATA_ID)
            .from(WANTED_VERSION)
            .where(WANTED_VERSION.QUALITY_PROFILE_ID.`in`(profiles))
            .awaitInto()

    /** Movies that are out, but whose release dates weren't loaded yet. Until then they count as available much later. */
    internal suspend fun findWithoutDates(
        ids: Collection<MetadataId>,
        now: Instant,
    ): Set<MetadataId> = ids.chunked(VALUES_AT_ONCE).flatMapTo(mutableSetOf()) { db.findWithoutDates(it, now) }

    /** Movies that are searched at any time, and whose first release is still ahead. */
    internal suspend fun findUpcoming(
        ids: Collection<MetadataId>,
        now: Instant,
    ): Set<MetadataId> {
        val searched = ids.chunked(VALUES_AT_ONCE).flatMap { chunk ->
            db
                .selectFrom(WANTED_TITLE)
                .where(WANTED_TITLE.METADATA_ID.`in`(chunk), WANTED_TITLE.AVAILABILITY.eq(TitleAvailability.ANY_TIME))
                .awaitInto<WantedTitleRow>()
        }
        return searched.filterNot { db.isOut(it, now) }.mapTo(mutableSetOf()) { it.metadataId }
    }

    /**
     * The program itself, and everything that movies and shows need.
     *
     * @param readAt when it was read. The import counts as interrupted until it's finished with the same time.
     */
    internal suspend fun saveBasics(
        plan: ImportPlan,
        selection: ProgramSelection,
        neededProfiles: Set<QualityProfileId>,
        readAt: Instant,
        now: Instant,
    ): Pair<ImportSourceId, StoredImport> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = plan.source?.let { source ->
                tx.selectFrom(IMPORT_SOURCE).where(IMPORT_SOURCE.ID.eq(source.id)).awaitFirstOrNullInto<ImportSourceRow>()
            }
            val source = ImportSourceRow(
                id = present?.id ?: ImportSourceId(ObjectId.next()),
                program = plan.program,
                name = plan.name,
                address = plan.address,
                version = plan.version,
                folders = plan.folders,
                createdAt = present?.createdAt ?: now,
                startedAt = readAt,
                importedAt = present?.importedAt,
                handedOverAt = present?.handedOverAt,
            )
            val record = ImportSourceRecord(source)
            tx
                .insertInto(IMPORT_SOURCE)
                .set(record)
                .onConflict(IMPORT_SOURCE.ID)
                .doUpdate()
                .set(record)
                .awaitFirstOrNull()
            plan.outdatedRecords.forEach { tx.deleteRecord(source.id, it.kind, it.remoteKey) }

            val step = Step(tx, source.id, now)
            plan.profiles.forEach { step.save(it, selection, isNeeded = it.localId in neededProfiles) }
            plan.names.filter { selection.isSelected(it.item, canReplace = true) }.forEach { step.save(it) }
            // An entry that isn't used can have the values of one that is, until that is stored.
            plan.sites.sortedBy { it.item.group == ProgramPreviewGroup.NOT_POSSIBLE }.forEach { step.save(it, selection) }
            source.id to step.result()
        }

    /** @param titles of movies that were added since the preview, by their TMDB ids. */
    internal suspend fun saveTitles(
        sourceId: ImportSourceId,
        movies: List<PlannedMovie>,
        selection: ProgramSelection,
        now: Instant,
        userId: UserId?,
        titles: Map<Int, MetadataId> = emptyMap(),
    ): StoredTitles =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val step = Step(tx, sourceId, now)
            val ids = movies.mapNotNull { titles[it.remoteId] ?: it.metadataId }
            val fileIds = movies.flatMap { movie -> movie.files.map { it.linkId } }
            val current = Current(
                versions = tx.selectFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.`in`(ids)).awaitInto(),
                titles = tx
                    .selectFrom(WANTED_TITLE)
                    .where(WANTED_TITLE.METADATA_ID.`in`(ids))
                    .awaitInto<WantedTitleRow>()
                    .associateBy { it.metadataId },
                files = FilesHere(
                    links = tx
                        .selectFrom(MEDIA_LINK)
                        .where(MEDIA_LINK.ID.`in`(fileIds))
                        .awaitInto<MediaLink>()
                        .associateBy { it.id },
                    releases = tx.findReleases(fileIds),
                ),
                profiles = tx
                    .selectFrom(QUALITY_PROFILE)
                    .awaitInto<QualityProfileRow>()
                    .associate { it.id to it.toProfile() },
                directoryIds = tx
                    .selectFrom(DIRECTORY)
                    .where(DIRECTORY.ID.`in`(movies.mapNotNull { it.target?.folder?.directoryId }.toSet()))
                    .awaitInto<Directory>()
                    .mapTo(mutableSetOf()) { it.id },
            )
            val stored = movies.mapNotNull { movie ->
                val id = titles[movie.remoteId] ?: movie.metadataId
                if (selection.isSelected(movie.item, usesGroups = true)) {
                    id.takeIf { step.save(movie, id, current, userId) }?.let { movie.remoteId to it }
                } else {
                    if (movie.isAlwaysRemembered) step.saveRecords(movie)
                    null
                }
            }
            StoredTitles(step.result(), stored.toMap())
        }

    /** A movie couldn't be added. */
    internal suspend fun saveProblem(
        sourceId: ImportSourceId,
        movie: PlannedMovie,
        problem: String,
        now: Instant,
    ) {
        db.transactionCoroutine { configuration -> Step(configuration.dsl(), sourceId, now).saveProblem(movie, problem) }
    }

    /** @param titles that they are blocked for, with their library, by their TMDB or TheTVDB ids. */
    internal suspend fun saveBlocked(
        sourceId: ImportSourceId,
        releases: Map<Int, List<BlockedByProgram>>,
        titles: Map<Int, Pair<MetadataId, LibraryId>>,
        now: Instant,
        userId: UserId?,
    ): StoredImport =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val step = Step(tx, sourceId, now)
            val known = tx
                .selectFrom(BLOCKED_RELEASE)
                .where(BLOCKED_RELEASE.METADATA_ID.`in`(titles.values.map { it.first }))
                .awaitInto<BlockedReleaseRow>()
                .mapTo(mutableSetOf()) { it.metadataId to it.releaseTitle }
            for ((id, blocked) in releases) {
                val (metadataId, libraryId) = titles[id] ?: continue
                for (release in blocked) {
                    if (known.add(metadataId to release.title)) {
                        val row = BlockedReleaseRow(
                            metadataId = metadataId,
                            libraryId = libraryId,
                            protocol = release.protocol,
                            releaseTitle = release.title,
                            reason = AcquisitionReason.BLOCKED_BEFORE,
                            blockedAt = release.blockedAt ?: now,
                            userId = userId,
                        )
                        tx.insertInto(BLOCKED_RELEASE).set(BlockedReleaseRecord(row)).awaitFirstOrNull()
                        step.count(ImportRecordKind.BLOCKED_RELEASE)
                    }
                    val value = json.encodeToString(BlockedRecord(release.title))
                    step.save(PlannedRecord(ImportRecordKind.BLOCKED_RELEASE, "${release.id}", null, value))
                }
            }
            step.result()
        }

    /** What the program has changed since [readAt] isn't imported. */
    internal suspend fun finish(
        id: ImportSourceId,
        readAt: Instant,
    ) {
        db
            .update(IMPORT_SOURCE)
            .set(IMPORT_SOURCE.IMPORTED_AT, readAt)
            .where(IMPORT_SOURCE.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** What the server has at the moment, for one group of movies. */
    private class Current(
        val versions: List<WantedVersionRow>,
        val titles: Map<MetadataId, WantedTitleRow>,
        val files: FilesHere,
        val profiles: Map<QualityProfileId, QualityProfile>,
        val directoryIds: Set<Any>,
    )

    private class Step(
        tx: DSLContext,
        sourceId: ImportSourceId,
        now: Instant,
    ) : ImportStep(tx, sourceId, now) {
        private suspend fun find(record: PlannedRecord): ImportRecordRow? =
            tx
                .selectFrom(IMPORT_RECORD)
                .where(
                    IMPORT_RECORD.SOURCE_ID.eq(sourceId),
                    IMPORT_RECORD.KIND.eq(record.kind),
                    IMPORT_RECORD.REMOTE_KEY.eq(record.remoteKey),
                ).awaitFirstOrNullInto<ImportRecordRow>()

        /** Writes nothing when it's known already. */
        private suspend fun saveNew(record: PlannedRecord) {
            if (!record.isSame(find(record))) save(record)
        }

        suspend fun save(
            planned: PlannedProfile,
            selection: ProgramSelection,
            isNeeded: Boolean,
        ) {
            val item = planned.item
            val profile = planned.profile
            val isStored = profile != null && item != null && (selection.isSelected(item) || (planned.isNew && isNeeded))
            if (!isStored) {
                val isRemembered = item == null || (profile == null && item.group != ProgramPreviewGroup.BOTH_CHANGED)
                if (isRemembered) saveNew(planned.record)
                return
            }
            val present = tx
                .selectFrom(QUALITY_PROFILE)
                .where(QUALITY_PROFILE.ID.eq(profile.id))
                .awaitFirstOrNullInto<QualityProfileRow>()
            if (present != planned.present) return skip()
            val record = QualityProfileRecord(profile.toRow())
            if (present == null) {
                tx.insertInto(QUALITY_PROFILE).set(record).awaitFirstOrNull()
            } else {
                tx
                    .update(QUALITY_PROFILE)
                    .set(record)
                    .where(QUALITY_PROFILE.ID.eq(profile.id))
                    .awaitFirstOrNull()
            }
            save(planned.record)
            count(ImportRecordKind.PROFILE)
        }

        suspend fun save(planned: PlannedNames) {
            val id = planned.row.libraryId
            val present = tx.selectFrom(LIBRARY_IMPORT).where(LIBRARY_IMPORT.LIBRARY_ID.eq(id)).awaitFirstOrNullInto<LibraryImportRow>()
            if (present != planned.present) return skip()
            val record = LibraryImportRecord(planned.row)
            tx
                .insertInto(LIBRARY_IMPORT)
                .set(record)
                .onConflict(LIBRARY_IMPORT.LIBRARY_ID)
                .doUpdate()
                .set(record)
                .awaitFirstOrNull()
        }

        suspend fun save(
            planned: PlannedSite,
            selection: ProgramSelection,
        ) {
            val isSelected = selection.isSelected(planned.item)
            if (!isSelected || planned.row == null) {
                val group = planned.item.group
                if (group == ProgramPreviewGroup.UNCHANGED || group == ProgramPreviewGroup.NOT_POSSIBLE) remember(planned)
                return
            }
            val present = tx
                .selectFrom(RELEASE_PROVIDER)
                .where(RELEASE_PROVIDER.ID.eq(planned.row.id))
                .awaitFirstOrNullInto<ReleaseProviderRow>()
            if (present != planned.present) return skip()
            val record = ReleaseProviderRecord(planned.row)
            tx
                .insertInto(RELEASE_PROVIDER)
                .set(record)
                .onConflict(RELEASE_PROVIDER.ID)
                .doUpdate()
                .set(record)
                .awaitFirstOrNull()
            remember(planned)
            count(ImportRecordKind.SITE)
        }

        private suspend fun remember(planned: PlannedSite) {
            planned.replacedKeys.forEach { tx.deleteRecord(sourceId, ImportRecordKind.SITE, it) }
            val record = planned.record ?: return
            val isStillNeeded = planned.usedSiteId != null && find(record)?.localId == planned.usedSiteId.value
            if (!isStillNeeded) saveNew(record)
        }

        /** Whether it's still as the person has seen it in the preview. */
        private fun Current.isSame(
            movie: PlannedMovie,
            metadataId: MetadataId,
        ): Boolean {
            if (!isVersionSame(movie, versions.filter { it.metadataId == metadataId })) return false
            val target = movie.target ?: return true
            return titles[metadataId] == movie.title &&
                target.profileId in profiles &&
                (target.folder.directoryId == null || target.folder.directoryId in directoryIds)
        }

        /** @return whether it wasn't skipped. */
        suspend fun save(
            movie: PlannedMovie,
            metadataId: MetadataId?,
            current: Current,
            userId: UserId?,
        ): Boolean {
            if (metadataId == null || !current.isSame(movie, metadataId)) {
                saveProblem(movie, CHANGED_HERE)
                return false
            }
            val target = movie.target
            if (target == null) {
                stopMonitoring(movie)
                return true
            }
            if (movie.version == null) {
                addTitle(metadataId, target, userId)
                addVersion(movie, metadataId, target)
            } else {
                changeVersion(movie, movie.version, target)
                changeTitle(movie, target)
                keepOldOne(movie, movie.version, target)
            }
            movie.record?.let { save(it) }
            count(ImportRecordKind.MOVIE)
            val profile = current.profiles.getValue(target.profileId)
            saveFileRecords(movie, exceptFor = saveFiles(movie, movie.files, current.files, ArrValues.RADARR.origin, profile))
            return true
        }

        private suspend fun addTitle(
            metadataId: MetadataId,
            target: MovieTarget,
            userId: UserId?,
        ) {
            val title = WantedTitleRow(metadataId = metadataId, availability = target.availability, addedBy = userId, addedAt = now)
            tx
                .insertInto(WANTED_TITLE)
                .set(WantedTitleRecord(title))
                .onConflictDoNothing()
                .awaitFirstOrNull()
        }

        private suspend fun changeTitle(
            movie: PlannedMovie,
            target: MovieTarget,
        ) {
            val title = movie.title ?: return
            if (movie.item.group == ProgramPreviewGroup.CHANGED && title.availability != target.availability) {
                tx
                    .update(WANTED_TITLE)
                    .set(WANTED_TITLE.AVAILABILITY, target.availability)
                    .where(WANTED_TITLE.METADATA_ID.eq(title.metadataId))
                    .awaitFirstOrNull()
            }
        }

        /** The same as for the episodes of shows. Movies that aren't out yet are downloaded once they are. */
        private suspend fun keepOldOne(
            movie: PlannedMovie,
            version: WantedVersionRow,
            target: MovieTarget,
        ) {
            if (findManager(movie, version) != null || !isTurnedOn(version, target)) return
            // The date of the wanted movie doesn't know yet that its availability was changed.
            val title = tx
                .selectFrom(WANTED_TITLE)
                .where(WANTED_TITLE.METADATA_ID.eq(version.metadataId))
                .awaitFirstOrNullInto<WantedTitleRow>() ?: return
            if (tx.isOut(title, now)) onlySuggest(version)
        }
    }
}

private suspend fun DSLContext.isOut(
    movie: WantedTitleRow,
    now: Instant,
): Boolean {
    val id = movie.metadataId
    if (findWithoutDates(listOf(id), now).isNotEmpty()) return true
    val firstDate = selectFrom(METADATA)
        .where(METADATA.ID.eq(id))
        .awaitFirstOrNullInto<Metadata>()
        ?.firstAvailableAt
    val dates = selectFrom(TITLE_RELEASE_DATE)
        .where(TITLE_RELEASE_DATE.METADATA_ID.eq(id))
        .awaitInto<TitleReleaseDateRow>()
    val year = firstDate?.toLocalDateTime(TimeZone.UTC)?.year
    // One that is searched at any time is available from the start, so its first release in public counts.
    val isAnyTime = movie.availability == TitleAvailability.ANY_TIME
    val rule = if (isAnyTime) TitleAvailability.CINEMA else movie.availability
    // Without a date it would be downloaded right away, and the others wouldn't.
    val availableAt = Availability.find(rule, dates, year, movie.addedAt, now).at ?: return isAnyTime
    return availableAt <= now
}

/** See [ProgramImportStore.findWithoutDates]. */
private suspend fun DSLContext.findWithoutDates(
    ids: List<MetadataId>,
    now: Instant,
): List<MetadataId> =
    select(METADATA.asterisk())
        .from(METADATA)
        .leftJoin(TITLE_SEARCH_INFO)
        .on(TITLE_SEARCH_INFO.METADATA_ID.eq(METADATA.ID))
        .where(METADATA.ID.`in`(ids), TITLE_SEARCH_INFO.DATES_LOADED_AT.isNull)
        .awaitInto<Metadata>()
        .filter { movie -> movie.firstAvailableAt.let { it != null && it <= now } }
        .map { it.id }

internal suspend fun DSLContext.findReleases(ids: Collection<MediaLinkId>): Map<MediaLinkId, MediaLinkReleaseRow> =
    ids
        .chunked(VALUES_AT_ONCE)
        .flatMap { selectFrom(MEDIA_LINK_RELEASE).where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.`in`(it)).awaitInto<MediaLinkReleaseRow>() }
        .associateBy { it.mediaLinkId }

private suspend fun DSLContext.findVersionsById(ids: Collection<WantedVersionId>): Map<String, WantedVersionRow> =
    ids
        .chunked(VALUES_AT_ONCE)
        .flatMap { selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.`in`(it)).awaitInto<WantedVersionRow>() }
        .associateBy { it.id.value }

internal suspend fun DSLContext.deleteRecord(
    sourceId: ImportSourceId,
    kind: ImportRecordKind,
    key: String,
) {
    deleteFrom(IMPORT_RECORD)
        .where(IMPORT_RECORD.SOURCE_ID.eq(sourceId), IMPORT_RECORD.KIND.eq(kind), IMPORT_RECORD.REMOTE_KEY.eq(key))
        .awaitFirstOrNull()
}
