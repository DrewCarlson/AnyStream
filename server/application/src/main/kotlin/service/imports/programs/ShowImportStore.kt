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
import anystream.acquisition.migration.ShowMonitoring
import anystream.acquisition.migration.toRow
import anystream.acquisition.wanted.toProfile
import anystream.db.tables.records.MonitoredEpisodeRecord
import anystream.db.tables.records.MonitoredSeasonRecord
import anystream.db.tables.records.WantedTitleRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MONITORED_EPISODE
import anystream.db.tables.references.MONITORED_SEASON
import anystream.db.tables.references.QUALITY_PROFILE
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.QualityProfileRow
import anystream.models.UserId
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

private const val FILES_AT_ONCE = 500

/** Stores each show in a transaction of its own, as it can have a thousand files. Only what still is like at the preview. */
@SingleIn(ServerScope::class)
@Inject
class ShowImportStore(
    private val db: DSLContext,
) {
    /** @return what was stored, and whether the show itself was. */
    internal suspend fun save(
        sourceId: ImportSourceId,
        show: PlannedShow,
        now: Instant,
        userId: UserId?,
    ): Pair<StoredImport, Boolean> =
        db.transactionCoroutine { configuration ->
            val step = ShowStep(configuration.dsl(), sourceId, now)
            val isStored = step.save(show, userId)
            step.result() to isStored
        }

    /** Without changing the show itself. */
    internal suspend fun saveRecords(
        sourceId: ImportSourceId,
        show: PlannedShow,
        now: Instant,
    ) {
        if (!show.hasNewRecords) return
        db.transactionCoroutine { configuration -> ShowStep(configuration.dsl(), sourceId, now).saveRecords(show) }
    }

    internal suspend fun saveProblem(
        sourceId: ImportSourceId,
        show: PlannedShow,
        problem: String,
        now: Instant,
    ) {
        db.transactionCoroutine { configuration -> ShowStep(configuration.dsl(), sourceId, now).saveProblem(show, problem) }
    }
}

private class ShowStep(
    tx: DSLContext,
    sourceId: ImportSourceId,
    now: Instant,
) : ImportStep(tx, sourceId, now) {
    /** @return whether it wasn't skipped. */
    suspend fun save(
        show: PlannedShow,
        userId: UserId?,
    ): Boolean {
        val metadataId = show.metadataId
        if (metadataId == null || !isSame(show, metadataId)) {
            saveProblem(show, CHANGED_HERE)
            return false
        }
        val target = show.target
        if (target == null) {
            stopMonitoring(show)
            return true
        }
        val profile = tx
            .selectFrom(QUALITY_PROFILE)
            .where(QUALITY_PROFILE.ID.eq(target.profileId))
            .awaitFirstOrNullInto<QualityProfileRow>()
            ?.toProfile()
        if (profile == null) {
            saveProblem(show, CHANGED_HERE)
            return false
        }
        saveTitle(show, metadataId, target, userId)
        if (show.version == null) addVersion(show, metadataId, target) else changeVersion(show, show.version, target)
        target.monitoring?.let { saveChoices(metadataId, it, target.episodeOrder) }
        if (show.version != null) keepOldOnes(show, show.version, target)
        show.record?.let { save(it) }
        count(ImportRecordKind.SHOW)
        saveFiles(show, profile)
        return true
    }

    /** Whether it's still as the person has seen it in the preview. */
    private suspend fun isSame(
        show: PlannedShow,
        metadataId: MetadataId,
    ): Boolean {
        val versions = tx.selectFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.eq(metadataId)).awaitInto<WantedVersionRow>()
        if (!isVersionSame(show, versions)) return false
        val target = show.target ?: return true
        val title = tx
            .selectFrom(WANTED_TITLE)
            .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
            .awaitFirstOrNullInto<WantedTitleRow>()
        if (title != show.title) return false
        val seasons = tx
            .selectFrom(MONITORED_SEASON)
            .where(MONITORED_SEASON.METADATA_ID.eq(metadataId))
            .awaitInto<MonitoredSeasonRow>()
        val episodes = tx
            .selectFrom(MONITORED_EPISODE)
            .where(MONITORED_EPISODE.METADATA_ID.eq(metadataId))
            .awaitInto<MonitoredEpisodeRow>()
        if (seasons.toSet() != show.choices.seasons.toSet() || episodes.toSet() != show.choices.episodes.toSet()) return false
        if (tx.findEpisodes(listOf(metadataId)).fingerprint() != show.episodes) return false
        val directoryId = target.folder.directoryId ?: return true
        return tx.fetchCountAsync(DIRECTORY, DIRECTORY.ID.eq(directoryId)) > 0
    }

    private suspend fun saveTitle(
        show: PlannedShow,
        metadataId: MetadataId,
        target: ShowTarget,
        userId: UserId?,
    ) {
        val present = show.title
        val title = (present ?: WantedTitleRow(metadataId = metadataId, addedBy = userId, addedAt = now)).copy(
            numbering = target.numbering,
            rule = target.monitoring?.rule ?: present?.rule,
            ruleSetAt = target.monitoring?.ruleSetAt ?: present?.ruleSetAt,
        )
        when (present) {
            title -> {
                return
            }

            null -> {
                tx.insertInto(WANTED_TITLE).set(WantedTitleRecord(title)).awaitFirstOrNull()
            }

            else -> {
                tx
                    .update(WANTED_TITLE)
                    .set(WantedTitleRecord(title))
                    .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
                    .awaitFirstOrNull()
            }
        }
    }

    /**
     * Once the server takes care of the show, nothing keeps old episodes from being downloaded when they're turned on. Nobody was asked
     * whether the missing ones are wanted, so they are only suggested.
     */
    private suspend fun keepOldOnes(
        show: PlannedShow,
        version: WantedVersionRow,
        target: ShowTarget,
    ) {
        val isTurnedOn = isTurnedOn(version, target)
        if (findManager(show, version) != null || (!isTurnedOn && target.monitoring == null)) return
        // Those that were on already are searched as before.
        val wasOff = if (isTurnedOn) noCondition() else WANTED_ITEM.IS_MONITORED.eq(false)
        onlySuggest(version, WANTED_ITEM.AVAILABLE_AT.le(now).and(wasOff))
    }

    /** Those of people stay, unless they were made in another order, where they don't count anymore. */
    private suspend fun saveChoices(
        metadataId: MetadataId,
        monitoring: ShowMonitoring,
        order: String,
    ) {
        tx
            .deleteFrom(MONITORED_SEASON)
            .where(MONITORED_SEASON.METADATA_ID.eq(metadataId), MONITORED_SEASON.USER_ID.isNull)
            .awaitFirstOrNull()
        tx
            .deleteFrom(MONITORED_EPISODE)
            .where(MONITORED_EPISODE.METADATA_ID.eq(metadataId), MONITORED_EPISODE.USER_ID.isNull)
            .awaitFirstOrNull()
        tx
            .deleteFrom(MONITORED_SEASON)
            .where(
                MONITORED_SEASON.METADATA_ID.eq(metadataId),
                MONITORED_SEASON.SEASON.`in`(monitoring.seasons.keys),
                MONITORED_SEASON.EPISODE_ORDER.ne(order),
            ).awaitFirstOrNull()
        for ((season, isMonitored) in monitoring.seasons) {
            tx
                .insertInto(MONITORED_SEASON)
                .set(MonitoredSeasonRecord(season.toRow(isMonitored, order, now, metadataId)))
                .onConflictDoNothing()
                .awaitFirstOrNull()
        }
        for ((episodeId, isMonitored) in monitoring.episodes) {
            tx
                .insertInto(MONITORED_EPISODE)
                .set(MonitoredEpisodeRecord(MonitoredEpisodeRow(episodeId, metadataId, isMonitored, chosenAt = now)))
                .onConflictDoNothing()
                .awaitFirstOrNull()
        }
    }

    private suspend fun saveFiles(
        show: PlannedShow,
        profile: QualityProfile,
    ) {
        val failed = mutableSetOf<String>()
        for (group in show.files.chunked(FILES_AT_ONCE)) {
            val ids = group.map { it.linkId }
            val links = tx
                .selectFrom(MEDIA_LINK)
                .where(MEDIA_LINK.ID.`in`(ids))
                .awaitInto<MediaLink>()
                .associateBy { it.id }
            val further = tx.findFurtherEpisodes(ids).groupBy({ it.mediaLinkId }, { it.metadataId })
            failed += saveFiles(show, group, FilesHere(links, tx.findReleases(ids), further), ArrValues.SONARR.origin, profile)
        }
        saveFileRecords(show, failed)
    }
}
