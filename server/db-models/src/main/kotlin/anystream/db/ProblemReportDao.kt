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
package anystream.db

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PROBLEM_REPORT
import anystream.db.tables.references.USER
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.ProblemType
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ProblemDetails
import anystream.models.api.ProblemReport
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectCount
import org.jooq.impl.DSL.`val`
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

private const val MAX_REPORTS_PER_DAY = 20

/** What the server knows about the player of someone who reports a problem. */
class ReportedPlayback(
    val position: Duration? = null,
    val method: PlaybackMethod? = null,
    val reasons: Set<PlaybackReason> = emptySet(),
    val device: String? = null,
    val client: String? = null,
)

enum class ProblemReportResult {
    CREATED,

    /** The user can't see the title or the file. */
    UNKNOWN_TITLE,

    /** The user has reported enough for a day. */
    TOO_MANY,
}

/** The problems that users have reported, also after their title or file is gone. */
@SingleIn(ServerScope::class)
@Inject
class ProblemReportDao(
    private val db: DSLContext,
) {
    suspend fun create(
        userId: UserId,
        report: ProblemReportBody,
        playback: ReportedPlayback,
        access: ContentAccess,
    ): ProblemReportResult {
        val file = report.mediaLinkId?.let { findFile(it, access) ?: return ProblemReportResult.UNKNOWN_TITLE }
        val metadataId = report.metadataId ?: file?.value2() ?: return ProblemReportResult.UNKNOWN_TITLE
        val show = METADATA.`as`("show")
        val (type, title, showTitle, parentIndex, index) = db
            .select(METADATA.MEDIA_TYPE, METADATA.TITLE, show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX)
            .from(METADATA)
            .leftJoin(show)
            .on(show.ID.eq(METADATA.ROOT_ID))
            .where(METADATA.ID.eq(metadataId), access.allowsTitle())
            .awaitFirstOrNull() ?: return ProblemReportResult.UNKNOWN_TITLE
        val season = when (type) {
            MediaType.TV_SEASON -> index

            MediaType.TV_EPISODE -> parentIndex

            // Music has the numbers of discs and tracks there.
            else -> null
        }
        val now = Clock.System.now()
        val recentReports = selectCount()
            .from(PROBLEM_REPORT)
            .where(PROBLEM_REPORT.USER_ID.eq(userId), PROBLEM_REPORT.CREATED_AT.gt(now - 1.days))
        // One statement, so that several requests at once can't exceed the limit.
        val inserted = db
            .insertInto(
                PROBLEM_REPORT,
                PROBLEM_REPORT.USER_ID,
                PROBLEM_REPORT.TYPE,
                PROBLEM_REPORT.MESSAGE,
                PROBLEM_REPORT.METADATA_ID,
                PROBLEM_REPORT.TITLE,
                PROBLEM_REPORT.SHOW_TITLE,
                PROBLEM_REPORT.SEASON,
                PROBLEM_REPORT.EPISODE,
                PROBLEM_REPORT.MEDIA_LINK_ID,
                PROBLEM_REPORT.FILE_PATH,
                PROBLEM_REPORT.POSITION_MS,
                PROBLEM_REPORT.METHOD,
                PROBLEM_REPORT.REASONS,
                PROBLEM_REPORT.DEVICE,
                PROBLEM_REPORT.CLIENT,
                PROBLEM_REPORT.CREATED_AT,
            ).select(
                select(
                    `val`(userId, PROBLEM_REPORT.USER_ID),
                    `val`(report.type ?: ProblemType.OTHER, PROBLEM_REPORT.TYPE),
                    `val`(report.text, PROBLEM_REPORT.MESSAGE),
                    `val`(metadataId, PROBLEM_REPORT.METADATA_ID),
                    `val`(title.orEmpty(), PROBLEM_REPORT.TITLE),
                    `val`(showTitle, PROBLEM_REPORT.SHOW_TITLE),
                    `val`(season, PROBLEM_REPORT.SEASON),
                    `val`(index.takeIf { type == MediaType.TV_EPISODE }, PROBLEM_REPORT.EPISODE),
                    `val`(report.mediaLinkId, PROBLEM_REPORT.MEDIA_LINK_ID),
                    `val`(file?.value1(), PROBLEM_REPORT.FILE_PATH),
                    `val`(playback.position?.inWholeMilliseconds, PROBLEM_REPORT.POSITION_MS),
                    `val`(playback.method, PROBLEM_REPORT.METHOD),
                    `val`(playback.reasons.joinToString(",") { it.name }.ifEmpty { null }, PROBLEM_REPORT.REASONS),
                    `val`(playback.device, PROBLEM_REPORT.DEVICE),
                    `val`(playback.client, PROBLEM_REPORT.CLIENT),
                    `val`(now, PROBLEM_REPORT.CREATED_AT),
                ).where(field(recentReports).lt(MAX_REPORTS_PER_DAY)),
            ).awaitFirstOrNull()
        return if (inserted == 1) ProblemReportResult.CREATED else ProblemReportResult.TOO_MANY
    }

    /** Its path and title. */
    private suspend fun findFile(
        id: MediaLinkId,
        access: ContentAccess,
    ) = db
        .select(MEDIA_LINK.FILE_PATH, coalesce(MEDIA_LINK.METADATA_ID, MEDIA_LINK.ROOT_METADATA_ID))
        .from(MEDIA_LINK)
        .where(MEDIA_LINK.ID.eq(id), access.allowsFile())
        .awaitFirstOrNull()

    /**
     * What a user has reported. With limits it doesn't contain titles that are gone, as nobody knows whether they would be visible.
     *
     * @param before the id of the last report of the previous page.
     */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
        before: Int? = null,
    ): ProblemReportsResponse = findPage(PROBLEM_REPORT.USER_ID.eq(userId).and(access.allowsTitle()), limit, before, hasDetails = false)

    /**
     * What all users have reported, only for those who can solve it.
     *
     * @param isClosed null for all.
     * @param type null for all.
     */
    suspend fun findAll(
        limit: Int,
        before: Int? = null,
        isClosed: Boolean? = null,
        type: ProblemType? = null,
    ): ProblemReportsResponse {
        val hasState = when (isClosed) {
            true -> PROBLEM_REPORT.CLOSED_AT.isNotNull
            false -> PROBLEM_REPORT.CLOSED_AT.isNull
            null -> noCondition()
        }
        val hasType = if (type == null) noCondition() else PROBLEM_REPORT.TYPE.eq(type)
        return findPage(hasState.and(hasType), limit, before, hasDetails = true)
    }

    private suspend fun findPage(
        condition: Condition,
        limit: Int,
        before: Int?,
        hasDetails: Boolean,
    ): ProblemReportsResponse {
        val reports = db
            .select(PROBLEM_REPORT, METADATA.ID, USER.USERNAME, USER.DISPLAY_NAME)
            .from(PROBLEM_REPORT)
            .join(USER)
            .on(USER.ID.eq(PROBLEM_REPORT.USER_ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(PROBLEM_REPORT.METADATA_ID))
            .where(condition, before?.let(PROBLEM_REPORT.ID::lt) ?: noCondition())
            .orderBy(PROBLEM_REPORT.ID.desc())
            .limit(limit + 1)
            .fetchAsync()
            .await()
            .map { (report, metadataId, username, displayName) ->
                ProblemReport(
                    id = report.id!!,
                    type = report.type,
                    text = report.message,
                    title = report.title,
                    showTitle = report.showTitle,
                    season = report.season,
                    episode = report.episode,
                    metadataId = metadataId,
                    createdAt = report.createdAt,
                    answer = report.answer,
                    isClosed = report.closedAt != null,
                    details = if (hasDetails) {
                        val reasons = report.reasons?.split(",").orEmpty()
                        ProblemDetails(
                            user = UserPublic(report.userId, username!!, displayName!!),
                            filePath = report.filePath,
                            position = report.positionMs?.milliseconds,
                            method = report.method,
                            reasons = PlaybackReason.entries.filterTo(mutableSetOf()) { it.name in reasons },
                            device = report.device,
                            client = report.client,
                        )
                    } else {
                        null
                    },
                )
            }
        val page = reports.take(limit)
        return ProblemReportsResponse(
            page,
            nextCursor = page
                .lastOrNull()
                ?.takeIf { reports.size > limit }
                ?.id
                ?.toString(),
        )
    }

    suspend fun countOpen(): Int = db.fetchCountAsync(PROBLEM_REPORT, PROBLEM_REPORT.CLOSED_AT.isNull)

    /**
     * @param answer null to keep the one it has, empty to remove it.
     * @return false when there is no such report.
     */
    suspend fun answer(
        id: Int,
        answer: String?,
        isClosed: Boolean,
    ): Boolean {
        val closedAt = if (isClosed) {
            coalesce(PROBLEM_REPORT.CLOSED_AT, Clock.System.now())
        } else {
            `val`(null, PROBLEM_REPORT.CLOSED_AT)
        }
        val newAnswer = if (answer == null) {
            PROBLEM_REPORT.ANSWER
        } else {
            `val`(answer.ifEmpty { null }, PROBLEM_REPORT.ANSWER)
        }
        return db
            .update(PROBLEM_REPORT)
            .set(PROBLEM_REPORT.ANSWER, newAnswer)
            .set(PROBLEM_REPORT.CLOSED_AT, closedAt)
            .where(PROBLEM_REPORT.ID.eq(id))
            .awaitFirstOrNull() == 1
    }
}
