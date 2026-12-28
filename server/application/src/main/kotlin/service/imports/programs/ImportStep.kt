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
import anystream.db.tables.records.ImportRecordRecord
import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.records.WantedVersionRecord
import anystream.db.tables.references.IMPORT_RECORD
import anystream.db.tables.references.IMPORT_SOURCE
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import kotlin.time.Instant

internal const val CHANGED_HERE = "It was changed in AnyStream since the preview. Import it again."

/** What the server has of some files at the moment. */
internal class FilesHere(
    private val links: Map<MediaLinkId, MediaLink>,
    private val releases: Map<MediaLinkId, MediaLinkReleaseRow>,
    /** Those that files have besides the first one. */
    private val furtherEpisodes: Map<MediaLinkId, List<MetadataId>> = emptyMap(),
) {
    /** Whether it's still as it was at the preview. */
    fun isSame(file: PlannedFile): Boolean {
        val link = links[file.linkId] ?: return false
        return link.filePath == file.path &&
            link.sizeBytes == file.sizeBytes &&
            link.missingSince == null &&
            setOfNotNull(link.metadataId) + furtherEpisodes[link.id].orEmpty() == file.titleIds &&
            releases[link.id] == file.present
    }
}

/** What movies and shows have in common when they're stored, in one transaction. */
internal open class ImportStep(
    protected val tx: DSLContext,
    protected val sourceId: ImportSourceId,
    protected val now: Instant,
) {
    private val counts = mutableMapOf<ImportRecordKind, Int>()
    private var skipped = 0

    fun result() = StoredImport(counts.toMap(), skipped)

    fun count(kind: ImportRecordKind) {
        counts[kind] = (counts[kind] ?: 0) + 1
    }

    fun skip() {
        skipped++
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

    suspend fun save(version: WantedVersionRow) {
        tx
            .update(WANTED_VERSION)
            .set(WantedVersionRecord(version))
            .where(WANTED_VERSION.ID.eq(version.id))
            .awaitFirstOrNull()
    }

    suspend fun save(release: MediaLinkReleaseRow) {
        val record = MediaLinkReleaseRecord(release)
        tx
            .insertInto(MEDIA_LINK_RELEASE)
            .set(record)
            .onConflict(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /**
     * Whether the version is still as the person has seen it in the preview.
     *
     * @param present all versions that the title has at the moment.
     */
    protected fun isVersionSame(
        title: PlannedTitle,
        present: List<WantedVersionRow>,
    ): Boolean {
        val version = title.version
        val target = title.target
        return if (version == null && target != null) present.none { it.libraryId == target.libraryId } else version in present
    }

    protected suspend fun addVersion(
        title: PlannedTitle,
        metadataId: MetadataId,
        target: TitleTarget,
    ) {
        val version = WantedVersionRow(
            id = title.versionId,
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

    protected suspend fun changeVersion(
        title: PlannedTitle,
        version: WantedVersionRow,
        target: TitleTarget,
    ) {
        val changed = version.copy(
            directoryId = target.folder.directoryId,
            folder = target.folder.name,
            qualityProfileId = target.profileId,
            isMonitored = target.isMonitored,
            monitoredAt = if (isTurnedOn(version, target)) now else version.monitoredAt,
            managedBy = findManager(title, version),
        )
        if (changed != version) save(changed)
        if (isNew(title, version)) rememberManaging()
    }

    protected fun isTurnedOn(
        version: WantedVersionRow,
        target: TitleTarget,
    ): Boolean = target.isMonitored && version.isMonitored != true

    /** Whether the [version] wasn't taken over until now. */
    private fun isNew(
        title: PlannedTitle,
        version: WantedVersionRow,
    ): Boolean = title.presentRecord?.localId != version.id.value

    /** The program that takes care of the [version] afterwards. Null when it's the server, also after switching over. */
    protected fun findManager(
        title: PlannedTitle,
        version: WantedVersionRow,
    ): ImportSourceId? = if (isNew(title, version)) sourceId else version.managedBy

    /** What is missing of the [version] isn't downloaded by itself, unless a person has asked for it. */
    protected suspend fun onlySuggest(
        version: WantedVersionRow,
        which: Condition = noCondition(),
    ) {
        tx
            .update(WANTED_ITEM)
            .set(WANTED_ITEM.SUGGESTS_BECAUSE, SuggestReason.EXISTING)
            .where(
                WANTED_ITEM.VERSION_ID.eq(version.id),
                WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE),
                WANTED_ITEM.SUGGESTS_BECAUSE.isNull,
                which,
            ).awaitFirstOrNull()
    }

    /** The other program doesn't have it anymore. */
    protected suspend fun stopMonitoring(title: PlannedTitle) {
        title.version?.let { save(it.copy(isMonitored = false, managedBy = null)) }
        count(title.kind)
        saveRecords(title)
    }

    /**
     * @param files some of the [title].
     * @return the keys of those that have changed since the preview.
     */
    protected suspend fun saveFiles(
        title: PlannedTitle,
        files: List<PlannedFile>,
        here: FilesHere,
        origin: ReleaseOrigin,
        profile: QualityProfile,
    ): Set<String> {
        val (same, changed) = files.partition(here::isSame)
        for (file in same) {
            save(
                file.release.toRow(
                    mediaLinkId = file.linkId,
                    versionId = title.versionId,
                    origin = origin,
                    profile = profile,
                    originalLanguage = file.originalLanguage,
                    sizeBytes = file.sizeBytes,
                    importedAt = file.importedAt,
                ),
            )
            count(ImportRecordKind.FILE)
        }
        for (file in changed) {
            save(file.record.copy(localId = null, problem = CHANGED_HERE))
            skip()
        }
        return changed.mapTo(mutableSetOf()) { it.record.remoteKey }
    }

    /** @param exceptFor the keys of those that are stored already. */
    protected suspend fun saveFileRecords(
        title: PlannedTitle,
        exceptFor: Set<String> = emptySet(),
    ) {
        title.outdatedFileRecords.forEach { tx.deleteRecord(sourceId, it.kind, it.remoteKey) }
        title.changedFileRecords.filter { it.remoteKey !in exceptFor }.forEach { save(it) }
    }

    /** Without changing the title itself. */
    suspend fun saveRecords(title: PlannedTitle) {
        val record = title.record
        if (record != null) {
            if (!record.isSame(title.presentRecord)) save(record)
        } else {
            title.presentRecord?.let { tx.deleteRecord(sourceId, it.kind, it.remoteKey) }
        }
        saveFileRecords(title)
    }

    /** What was taken over before stays known. */
    suspend fun saveProblem(
        title: PlannedTitle,
        problem: String,
    ) {
        skip()
        val present = title.presentRecord
        val record = if (present != null) {
            PlannedRecord(present.kind, present.remoteKey, present.localId, present.value, problem)
        } else {
            checkNotNull(title.record).withoutValues(problem)
        }
        save(record)
    }

    /** Something can be switched over again. */
    private suspend fun rememberManaging() {
        tx
            .update(IMPORT_SOURCE)
            .setNull(IMPORT_SOURCE.HANDED_OVER_AT)
            .where(IMPORT_SOURCE.ID.eq(sourceId), IMPORT_SOURCE.HANDED_OVER_AT.isNotNull)
            .awaitFirstOrNull()
    }
}
