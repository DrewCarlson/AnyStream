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
import anystream.acquisition.migration.toRow
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.tables.records.BlockedReleaseRecord
import anystream.db.tables.records.ImportRecordRecord
import anystream.db.tables.records.ImportSourceRecord
import anystream.db.tables.records.LibraryImportRecord
import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.records.QualityProfileRecord
import anystream.db.tables.records.ReleaseProviderRecord
import anystream.db.tables.records.WantedTitleRecord
import anystream.db.tables.records.WantedVersionRecord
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
import anystream.models.LibraryImportRow
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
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
import kotlinx.serialization.encodeToString
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

private const val VALUES_AT_ONCE = 1000
private const val CHANGED_HERE = "It was changed in AnyStream since the preview. Import it again."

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
    ): Set<MetadataId> =
        ids
            .chunked(VALUES_AT_ONCE)
            .flatMap { chunk ->
                db
                    .select(METADATA.asterisk())
                    .from(METADATA)
                    .leftJoin(TITLE_SEARCH_INFO)
                    .on(TITLE_SEARCH_INFO.METADATA_ID.eq(METADATA.ID))
                    .where(METADATA.ID.`in`(chunk), TITLE_SEARCH_INFO.DATES_LOADED_AT.isNull)
                    .awaitInto<Metadata>()
            }.filter { movie -> movie.firstAvailableAt.let { it != null && it <= now } }
            .mapTo(mutableSetOf()) { it.id }

    /**
     * The program itself, and everything that movies need.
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
        movies: List<PlannedTitle>,
        selection: ProgramSelection,
        now: Instant,
        userId: UserId?,
        titles: Map<Int, MetadataId> = emptyMap(),
    ): StoredTitles =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val step = Step(tx, sourceId, now)
            val ids = movies.mapNotNull { titles[it.tmdbId] ?: it.metadataId }
            val current = Current(
                versions = tx.selectFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.`in`(ids)).awaitInto(),
                titles = tx
                    .selectFrom(WANTED_TITLE)
                    .where(WANTED_TITLE.METADATA_ID.`in`(ids))
                    .awaitInto<WantedTitleRow>()
                    .associateBy { it.metadataId },
                links = tx
                    .selectFrom(MEDIA_LINK)
                    .where(MEDIA_LINK.ID.`in`(movies.mapNotNull { it.file?.link?.id }))
                    .awaitInto<MediaLink>()
                    .associateBy { it.id },
                releases = tx.findReleases(movies.mapNotNull { it.file?.link?.id }),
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
                val id = titles[movie.tmdbId] ?: movie.metadataId
                if (selection.isSelected(movie.item, usesGroups = true)) {
                    id.takeIf { step.save(movie, id, current, userId) }?.let { movie.tmdbId to it }
                } else {
                    val isRemembered =
                        movie.item.group == ProgramPreviewGroup.UNCHANGED || movie.item.group == ProgramPreviewGroup.NOT_POSSIBLE
                    if (isRemembered) step.saveRecords(movie)
                    null
                }
            }
            StoredTitles(step.result(), stored.toMap())
        }

    /** A movie couldn't be added. */
    internal suspend fun saveProblem(
        sourceId: ImportSourceId,
        movie: PlannedTitle,
        problem: String,
        now: Instant,
    ) {
        db.transactionCoroutine { configuration -> Step(configuration.dsl(), sourceId, now).saveProblem(movie, problem) }
    }

    /** @param titles of the movies that they are blocked for, by their TMDB ids. */
    internal suspend fun saveBlocked(
        sourceId: ImportSourceId,
        releases: Map<Int, List<BlockedByProgram>>,
        titles: Map<Int, Pair<MetadataId, TitleTarget>>,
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
            for ((tmdbId, blocked) in releases) {
                val (metadataId, target) = titles[tmdbId] ?: continue
                for (release in blocked) {
                    if (known.add(metadataId to release.title)) {
                        val row = BlockedReleaseRow(
                            metadataId = metadataId,
                            libraryId = target.libraryId,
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
        val links: Map<MediaLinkId, MediaLink>,
        val releases: Map<MediaLinkId, MediaLinkReleaseRow>,
        val profiles: Map<QualityProfileId, QualityProfile>,
        val directoryIds: Set<Any>,
    ) {
        /** Whether it's still as the person has seen it in the preview. */
        fun isSame(
            movie: PlannedTitle,
            metadataId: MetadataId,
        ): Boolean {
            val target = movie.target ?: return versions.any { it == movie.version }
            val isVersionSame = if (movie.version == null) {
                versions.none { it.metadataId == metadataId && it.libraryId == target.libraryId }
            } else {
                movie.version in versions
            }
            return isVersionSame &&
                titles[metadataId] == movie.title &&
                target.profileId in profiles &&
                (target.folder.directoryId == null || target.folder.directoryId in directoryIds)
        }

        fun isSame(file: PlannedFile): Boolean {
            val link = links[file.link.id] ?: return false
            return link.filePath == file.link.filePath &&
                link.sizeBytes == file.link.sizeBytes &&
                link.metadataId == file.link.metadataId &&
                link.missingSince == file.link.missingSince &&
                releases[link.id] == file.present
        }
    }

    private class Step(
        private val tx: DSLContext,
        private val sourceId: ImportSourceId,
        private val now: Instant,
    ) {
        private val counts = mutableMapOf<ImportRecordKind, Int>()
        private var skipped = 0

        fun result() = StoredImport(counts.toMap(), skipped)

        fun count(kind: ImportRecordKind) {
            counts[kind] = (counts[kind] ?: 0) + 1
        }

        suspend fun save(record: PlannedRecord) {
            val row = ImportRecordRecord(record.toRow(sourceId, now))
            tx
                .insertInto(IMPORT_RECORD)
                .set(row)
                .onConflict(IMPORT_RECORD.SOURCE_ID, IMPORT_RECORD.KIND, IMPORT_RECORD.REMOTE_KEY)
                .doUpdate()
                .set(row)
                .awaitFirstOrNull()
        }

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

        private fun skip() {
            skipped++
        }

        /** @return whether it wasn't skipped. */
        suspend fun save(
            movie: PlannedTitle,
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
                addVersion(movie, metadataId, target, userId)
            } else {
                changeVersion(movie, movie.version, target)
            }
            movie.record?.let { save(it) }
            count(ImportRecordKind.MOVIE)
            if (movie.hasNewFileRecord) saveFile(movie, current)
            return true
        }

        private suspend fun addVersion(
            movie: PlannedTitle,
            metadataId: MetadataId,
            target: TitleTarget,
            userId: UserId?,
        ) {
            val title = WantedTitleRow(metadataId = metadataId, availability = target.availability, addedBy = userId, addedAt = now)
            tx
                .insertInto(WANTED_TITLE)
                .set(WantedTitleRecord(title))
                .onConflictDoNothing()
                .awaitFirstOrNull()
            val version = WantedVersionRow(
                id = movie.versionId,
                metadataId = metadataId,
                libraryId = target.libraryId,
                directoryId = target.folder.directoryId,
                folder = target.folder.name,
                qualityProfileId = target.profileId,
                createdAt = now,
                isMonitored = target.isMonitored,
                monitoredAt = now.takeIf { target.isMonitored },
                managedBy = sourceId,
            )
            tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version)).awaitFirstOrNull()
            rememberManaging()
        }

        private suspend fun changeVersion(
            movie: PlannedTitle,
            version: WantedVersionRow,
            target: TitleTarget,
        ) {
            val isLinked = movie.presentRecord?.localId != version.id.value
            val isTurnedOn = target.isMonitored && version.isMonitored != true
            val changed = version.copy(
                directoryId = target.folder.directoryId,
                folder = target.folder.name,
                qualityProfileId = target.profileId,
                isMonitored = target.isMonitored,
                monitoredAt = if (isTurnedOn) now else version.monitoredAt,
                managedBy = if (isLinked) sourceId else version.managedBy,
            )
            if (changed != version) save(changed)
            if (isLinked) rememberManaging()
            val title = movie.title ?: return
            if (movie.item.group == ProgramPreviewGroup.CHANGED && title.availability != target.availability) {
                tx
                    .update(WANTED_TITLE)
                    .set(WANTED_TITLE.AVAILABILITY, target.availability)
                    .where(WANTED_TITLE.METADATA_ID.eq(title.metadataId))
                    .awaitFirstOrNull()
            }
        }

        private suspend fun save(version: WantedVersionRow) {
            tx
                .update(WANTED_VERSION)
                .set(WantedVersionRecord(version))
                .where(WANTED_VERSION.ID.eq(version.id))
                .awaitFirstOrNull()
        }

        /** Something can be switched over again. */
        private suspend fun rememberManaging() {
            tx
                .update(IMPORT_SOURCE)
                .setNull(IMPORT_SOURCE.HANDED_OVER_AT)
                .where(IMPORT_SOURCE.ID.eq(sourceId), IMPORT_SOURCE.HANDED_OVER_AT.isNotNull)
                .awaitFirstOrNull()
        }

        private suspend fun stopMonitoring(movie: PlannedTitle) {
            movie.version?.let { save(it.copy(isMonitored = false, managedBy = null)) }
            count(ImportRecordKind.MOVIE)
            saveRecords(movie)
        }

        private suspend fun saveFile(
            movie: PlannedTitle,
            current: Current,
        ) {
            val file = movie.file
            when {
                file == null -> {
                    saveFileRecord(movie)
                }

                current.isSame(file) -> {
                    val profile = current.profiles.getValue(checkNotNull(movie.target).profileId)
                    val row = file.release.toRow(
                        mediaLinkId = file.link.id,
                        versionId = movie.versionId,
                        profile = profile,
                        originalLanguage = file.originalLanguage,
                        sizeBytes = file.link.sizeBytes ?: 0,
                        importedAt = file.importedAt,
                    )
                    val record = MediaLinkReleaseRecord(row)
                    tx
                        .insertInto(MEDIA_LINK_RELEASE)
                        .set(record)
                        .onConflict(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
                        .doUpdate()
                        .set(record)
                        .awaitFirstOrNull()
                    saveFileRecord(movie)
                    count(ImportRecordKind.FILE)
                }

                else -> {
                    movie.fileRecord?.let { save(it.copy(localId = null, problem = CHANGED_HERE)) }
                    skip()
                }
            }
        }

        private suspend fun saveFileRecord(movie: PlannedTitle) {
            val record = movie.fileRecord
            if (record != null) {
                save(record)
            } else {
                movie.presentFileRecord?.let { tx.deleteRecord(sourceId, it.kind, it.remoteKey) }
            }
        }

        /** Without changing the movie itself. */
        suspend fun saveRecords(movie: PlannedTitle) {
            if (!movie.hasNewRecords) return
            if (movie.record != null) {
                if (!movie.record.isSame(movie.presentRecord)) save(movie.record)
            } else {
                movie.presentRecord?.let { tx.deleteRecord(sourceId, it.kind, it.remoteKey) }
            }
            if (movie.hasNewFileRecord) saveFileRecord(movie)
        }

        /** What was taken over before stays known. */
        suspend fun saveProblem(
            movie: PlannedTitle,
            problem: String,
        ) {
            skip()
            val present = movie.presentRecord
            val record = if (present != null) {
                PlannedRecord(present.kind, present.remoteKey, present.localId, present.value, problem)
            } else {
                val value = json.decodeFromString<MovieRecord>(checkNotNull(movie.record?.value)).copy(values = null)
                checkNotNull(movie.record).copy(localId = null, value = json.encodeToString(value), problem = problem)
            }
            save(record)
        }
    }
}

private suspend fun DSLContext.findReleases(ids: Collection<MediaLinkId>): Map<MediaLinkId, MediaLinkReleaseRow> =
    ids
        .chunked(VALUES_AT_ONCE)
        .flatMap { selectFrom(MEDIA_LINK_RELEASE).where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.`in`(it)).awaitInto<MediaLinkReleaseRow>() }
        .associateBy { it.mediaLinkId }

private suspend fun DSLContext.findVersionsById(ids: Collection<WantedVersionId>): Map<String, WantedVersionRow> =
    ids
        .chunked(VALUES_AT_ONCE)
        .flatMap { selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.`in`(it)).awaitInto<WantedVersionRow>() }
        .associateBy { it.id.value }

private suspend fun DSLContext.deleteRecord(
    sourceId: ImportSourceId,
    kind: ImportRecordKind,
    key: String,
) {
    deleteFrom(IMPORT_RECORD)
        .where(IMPORT_RECORD.SOURCE_ID.eq(sourceId), IMPORT_RECORD.KIND.eq(kind), IMPORT_RECORD.REMOTE_KEY.eq(key))
        .awaitFirstOrNull()
}
