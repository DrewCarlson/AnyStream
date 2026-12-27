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

import anystream.db.tables.records.WebhookRecord
import anystream.db.tables.references.WEBHOOK
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Webhook
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.`when`
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@Inject
class WebhookDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<Webhook> = db.selectFrom(WEBHOOK).awaitInto<Webhook>().sortedBy(Webhook::createdAt)

    suspend fun find(id: String): Webhook? = db.selectFrom(WEBHOOK).where(WEBHOOK.ID.eq(id)).awaitFirstOrNullInto()

    suspend fun insert(webhook: Webhook) {
        db.insertInto(WEBHOOK).set(WebhookRecord(webhook)).awaitFirstOrNull()
    }

    /**
     * Also forgets the failures, as somebody took care of them. Returns false when it doesn't exist.
     *
     * @param events null to leave them.
     */
    suspend fun update(
        id: String,
        name: String,
        url: String,
        events: String?,
        isEnabled: Boolean,
    ): Boolean {
        return db
            .update(WEBHOOK)
            .set(WEBHOOK.NAME, name)
            .set(WEBHOOK.URL, url)
            .run { if (events == null) this else set(WEBHOOK.EVENTS, events) }
            .set(WEBHOOK.IS_ENABLED, isEnabled)
            .set(WEBHOOK.FAILURES, 0)
            .where(WEBHOOK.ID.eq(id))
            .awaitFirstOrNull() == 1
    }

    /** @param event null for a test. */
    suspend fun updateResult(
        id: String,
        event: String?,
        sentAt: Instant,
        problem: String?,
    ) {
        db
            .update(WEBHOOK)
            .set(WEBHOOK.LAST_EVENT, event)
            .set(WEBHOOK.LAST_SENT_AT, sentAt)
            .set(WEBHOOK.LAST_PROBLEM, problem)
            .where(WEBHOOK.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun resetFailures(id: String) {
        db
            .update(WEBHOOK)
            .set(WEBHOOK.FAILURES, 0)
            .where(WEBHOOK.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** Counts an event that didn't arrive, and turns the webhook off when there were [limit] in a row. */
    suspend fun addFailure(
        id: String,
        limit: Int,
    ) {
        db
            .update(WEBHOOK)
            .set(WEBHOOK.FAILURES, WEBHOOK.FAILURES.plus(1))
            .set(
                WEBHOOK.IS_ENABLED,
                `when`(WEBHOOK.FAILURES.plus(1).ge(limit), inline(false)).otherwise(WEBHOOK.IS_ENABLED),
            ).where(WEBHOOK.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun delete(id: String): Boolean {
        return db
            .deleteFrom(WEBHOOK)
            .where(WEBHOOK.ID.eq(id))
            .awaitFirstOrNull() == 1
    }
}
