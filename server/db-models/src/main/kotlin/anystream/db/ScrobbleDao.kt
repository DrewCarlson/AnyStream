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

import anystream.db.tables.records.ScrobbleAccountRecord
import anystream.db.tables.references.SCROBBLE
import anystream.db.tables.references.SCROBBLE_ACCOUNT
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ScrobbleAccount
import anystream.models.UserId
import anystream.models.api.ScrobbleService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.selectOne
import kotlin.time.Instant

/** A title that still has to be sent. */
class QueuedScrobble(
    val id: Int,
    val title: ScrobbleTitle,
    val playedAt: Instant,
)

/** The accounts of users at other services, and what still has to be sent there. */
@SingleIn(ServerScope::class)
@Inject
class ScrobbleDao(
    private val db: DSLContext,
) {
    suspend fun findAccounts(userId: UserId): List<ScrobbleAccount> =
        db.selectFrom(SCROBBLE_ACCOUNT).where(SCROBBLE_ACCOUNT.USER_ID.eq(userId)).awaitInto()

    suspend fun countWaiting(userId: UserId): Map<ScrobbleService, Int> =
        db
            .select(SCROBBLE.SERVICE, count())
            .from(SCROBBLE)
            .where(SCROBBLE.USER_ID.eq(userId))
            .groupBy(SCROBBLE.SERVICE)
            .fetchAsync()
            .await()
            .associate { it.value1()!! to it.value2() }

    /** Those that something can be sent to at the moment. */
    suspend fun findDue(now: Instant): List<ScrobbleAccount> =
        db
            .selectFrom(SCROBBLE_ACCOUNT)
            .where(
                SCROBBLE_ACCOUNT.IS_REJECTED.eq(false),
                SCROBBLE_ACCOUNT.RETRY_AT.isNull.or(SCROBBLE_ACCOUNT.RETRY_AT.le(now)),
            ).andExists(
                selectOne()
                    .from(SCROBBLE)
                    .where(SCROBBLE.USER_ID.eq(SCROBBLE_ACCOUNT.USER_ID), SCROBBLE.SERVICE.eq(SCROBBLE_ACCOUNT.SERVICE)),
            ).awaitInto()

    /** Keeps what is waiting when the user connects the same account again. Another one doesn't get it. */
    suspend fun connect(
        userId: UserId,
        service: ScrobbleService,
        name: String,
        credentials: String,
    ) {
        val account = ScrobbleAccount(
            userId = userId,
            service = service,
            name = name,
            credentials = credentials,
            isRejected = false,
            failures = 0,
            problem = null,
            retryAt = null,
        )
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val otherAccount = selectOne()
                .from(SCROBBLE_ACCOUNT)
                .where(
                    SCROBBLE_ACCOUNT.USER_ID.eq(userId),
                    SCROBBLE_ACCOUNT.SERVICE.eq(service),
                    SCROBBLE_ACCOUNT.NAME.notEqualIgnoreCase(name),
                )
            tx
                .deleteFrom(SCROBBLE)
                .where(SCROBBLE.USER_ID.eq(userId), SCROBBLE.SERVICE.eq(service))
                .andExists(otherAccount)
                .awaitFirstOrNull()
            tx
                .insertInto(SCROBBLE_ACCOUNT)
                .set(ScrobbleAccountRecord(account))
                .onConflict(SCROBBLE_ACCOUNT.USER_ID, SCROBBLE_ACCOUNT.SERVICE)
                .doUpdate()
                .set(SCROBBLE_ACCOUNT.NAME, account.name)
                .set(SCROBBLE_ACCOUNT.CREDENTIALS, account.credentials)
                .set(SCROBBLE_ACCOUNT.IS_REJECTED, account.isRejected)
                .set(SCROBBLE_ACCOUNT.FAILURES, account.failures)
                .set(SCROBBLE_ACCOUNT.PROBLEM, account.problem)
                .set(SCROBBLE_ACCOUNT.RETRY_AT, account.retryAt)
                .awaitFirstOrNull()
        }
    }

    /** Also removes what is waiting. */
    suspend fun disconnect(
        userId: UserId,
        service: ScrobbleService,
    ) {
        db
            .deleteFrom(SCROBBLE_ACCOUNT)
            .where(SCROBBLE_ACCOUNT.USER_ID.eq(userId), SCROBBLE_ACCOUNT.SERVICE.eq(service))
            .awaitFirstOrNull()
    }

    /** The oldest ones first. None when the user has changed the connection in the meantime. */
    suspend fun findWaiting(
        account: ScrobbleAccount,
        limit: Int,
    ): List<QueuedScrobble> =
        db
            .select(SCROBBLE.ID, SCROBBLE.TITLE, SCROBBLE.PLAYED_AT)
            .from(SCROBBLE)
            .where(SCROBBLE.USER_ID.eq(account.userId), SCROBBLE.SERVICE.eq(account.service))
            .andExists(selectOne().from(SCROBBLE_ACCOUNT).where(isUnchanged(account)))
            .orderBy(SCROBBLE.ID)
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (id, title, playedAt) -> QueuedScrobble(id!!, scrobbleJson.decodeFromString(title!!), playedAt!!) }

    suspend fun removeWaiting(ids: Collection<Int>) {
        db.deleteFrom(SCROBBLE).where(SCROBBLE.ID.`in`(ids)).awaitFirstOrNull()
    }

    /** @return false when the user has changed the connection in the meantime. */
    suspend fun updateCredentials(
        account: ScrobbleAccount,
        credentials: String,
    ): Boolean =
        db
            .update(SCROBBLE_ACCOUNT)
            .set(SCROBBLE_ACCOUNT.CREDENTIALS, credentials)
            .where(isUnchanged(account))
            .awaitFirstOrNull() == 1

    /**
     * Remembers how the last attempt went.
     *
     * @param problem null when it worked.
     * @param isRejected when nothing can be sent until the user connects the account again.
     */
    suspend fun saveResult(
        account: ScrobbleAccount,
        problem: String? = null,
        isRejected: Boolean = false,
        retryAt: Instant? = null,
    ) {
        db
            .update(SCROBBLE_ACCOUNT)
            .set(SCROBBLE_ACCOUNT.FAILURES, if (problem == null) 0 else account.failures + 1)
            .set(SCROBBLE_ACCOUNT.PROBLEM, problem)
            .set(SCROBBLE_ACCOUNT.IS_REJECTED, isRejected)
            .set(SCROBBLE_ACCOUNT.RETRY_AT, retryAt)
            .where(isUnchanged(account))
            .awaitFirstOrNull()
    }

    private fun isUnchanged(account: ScrobbleAccount): Condition =
        SCROBBLE_ACCOUNT.USER_ID
            .eq(account.userId)
            .and(SCROBBLE_ACCOUNT.SERVICE.eq(account.service))
            .and(SCROBBLE_ACCOUNT.CREDENTIALS.eq(account.credentials))
}
