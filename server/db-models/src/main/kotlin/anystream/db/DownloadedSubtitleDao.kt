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
package anystream.db

import anystream.db.tables.references.DOWNLOADED_SUBTITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.SUBTITLE_SEARCH
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.api.DownloadedSubtitle
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Instant

/** The subtitles from online providers, whose files are stored somewhere else. */
@SingleIn(ServerScope::class)
@Inject
class DownloadedSubtitleDao(
    private val db: DSLContext,
) {
    suspend fun find(mediaLinkId: MediaLinkId): List<DownloadedSubtitle> = find(listOf(mediaLinkId))[mediaLinkId].orEmpty()

    /** By [mediaLinkIds], without files that have none. */
    suspend fun find(mediaLinkIds: Collection<MediaLinkId>): Map<MediaLinkId, List<DownloadedSubtitle>> =
        db
            .selectFrom(DOWNLOADED_SUBTITLE)
            .where(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID.`in`(mediaLinkIds))
            .orderBy(DOWNLOADED_SUBTITLE.CREATED_AT, DOWNLOADED_SUBTITLE.ID)
            .fetchAsync()
            .await()
            .groupBy({ it.mediaLinkId }) { record ->
                DownloadedSubtitle(
                    id = record.id,
                    provider = record.provider,
                    fileId = record.providerFileId,
                    language = record.language,
                    title = record.title,
                    isForced = record.isForced,
                    isHearingImpaired = record.isHearingImpaired,
                    createdAt = record.createdAt,
                )
            }

    /** Those of [mediaLinkIds] with a subtitle. */
    suspend fun findSubtitled(mediaLinkIds: Collection<MediaLinkId>): Set<MediaLinkId> =
        db
            .select(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID)
            .from(DOWNLOADED_SUBTITLE)
            .where(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID.`in`(mediaLinkIds))
            .fetchAsync()
            .await()
            .map { it.value1()!! }
            .toSet()

    suspend fun findAllIds(): Set<String> =
        db
            .select(DOWNLOADED_SUBTITLE.ID)
            .from(DOWNLOADED_SUBTITLE)
            .awaitInto<String>()
            .toSet()

    suspend fun insert(
        mediaLinkId: MediaLinkId,
        subtitle: DownloadedSubtitle,
    ) {
        db
            .insertInto(DOWNLOADED_SUBTITLE)
            .set(DOWNLOADED_SUBTITLE.ID, subtitle.id)
            .set(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID, mediaLinkId)
            .set(DOWNLOADED_SUBTITLE.PROVIDER, subtitle.provider)
            .set(DOWNLOADED_SUBTITLE.PROVIDER_FILE_ID, subtitle.fileId)
            .set(DOWNLOADED_SUBTITLE.LANGUAGE, subtitle.language)
            .set(DOWNLOADED_SUBTITLE.TITLE, subtitle.title)
            .set(DOWNLOADED_SUBTITLE.IS_FORCED, subtitle.isForced)
            .set(DOWNLOADED_SUBTITLE.IS_HEARING_IMPAIRED, subtitle.isHearingImpaired)
            .set(DOWNLOADED_SUBTITLE.CREATED_AT, subtitle.createdAt)
            .awaitFirstOrNull()
    }

    /** @return false when [mediaLinkId] has no such subtitle. */
    suspend fun delete(
        mediaLinkId: MediaLinkId,
        id: String,
    ): Boolean =
        db
            .deleteFrom(DOWNLOADED_SUBTITLE)
            .where(DOWNLOADED_SUBTITLE.ID.eq(id), DOWNLOADED_SUBTITLE.MEDIA_LINK_ID.eq(mediaLinkId))
            .awaitFirstOrNull() == 1

    /** Videos with a title that were added after [addedAfter], the newest first. */
    suspend fun findNewVideos(addedAfter: Instant): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.CREATED_AT.gt(addedAfter),
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                MEDIA_LINK.LIFECYCLE_STATE.`in`(LifecycleState.ENRICHED.name, LifecycleState.READY.name),
                MEDIA_LINK.METADATA_ID.isNotNull,
                isPresent(),
            ).orderBy(MEDIA_LINK.CREATED_AT.desc())
            .awaitInto()

    /** The files and languages that were searched after [time]. */
    suspend fun findSearches(time: Instant): Set<Pair<MediaLinkId, String>> =
        db
            .select(SUBTITLE_SEARCH.MEDIA_LINK_ID, SUBTITLE_SEARCH.LANGUAGE)
            .from(SUBTITLE_SEARCH)
            .where(SUBTITLE_SEARCH.SEARCHED_AT.gt(time))
            .fetchAsync()
            .await()
            .map { (id, language) -> id!! to language!! }
            .toSet()

    suspend fun saveSearch(
        mediaLinkId: MediaLinkId,
        language: String,
        time: Instant = Clock.System.now(),
    ) {
        db
            .insertInto(SUBTITLE_SEARCH)
            .set(SUBTITLE_SEARCH.MEDIA_LINK_ID, mediaLinkId)
            .set(SUBTITLE_SEARCH.LANGUAGE, language)
            .set(SUBTITLE_SEARCH.SEARCHED_AT, time)
            .onConflict(SUBTITLE_SEARCH.MEDIA_LINK_ID, SUBTITLE_SEARCH.LANGUAGE)
            .doUpdate()
            .set(SUBTITLE_SEARCH.SEARCHED_AT, time)
            .awaitFirstOrNull()
    }
}
