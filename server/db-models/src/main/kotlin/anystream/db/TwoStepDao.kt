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

import anystream.db.tables.references.USER_RECOVERY_CODE
import anystream.db.tables.references.USER_TWO_STEP
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine

/** The secrets and recovery codes of users who enter a code after their password. */
@SingleIn(ServerScope::class)
@Inject
class TwoStepDao(
    private val db: DSLContext,
) {
    /** Null for users who only need their password. */
    suspend fun fetchSecret(userId: UserId): String? =
        db
            .select(USER_TWO_STEP.SECRET)
            .from(USER_TWO_STEP)
            .where(USER_TWO_STEP.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1()

    suspend fun fetchUserIds(): Set<UserId> =
        db
            .selectFrom(USER_TWO_STEP)
            .fetchAsync()
            .await()
            .map { it.userId }
            .toSet()

    suspend fun countRecoveryCodes(userId: UserId): Int = db.fetchCountAsync(USER_RECOVERY_CODE, USER_RECOVERY_CODE.USER_ID.eq(userId))

    /**
     * Also refuses logins that began when the password was enough.
     *
     * @param step of the code that confirmed the [secret], which can't be used again.
     * @return false when the user has a secret already.
     */
    suspend fun enable(
        userId: UserId,
        secret: String,
        step: Long,
        recoveryCodes: Collection<String>,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isEnabled = tx
                .insertInto(USER_TWO_STEP)
                .set(USER_TWO_STEP.USER_ID, userId)
                .set(USER_TWO_STEP.SECRET, secret)
                .set(USER_TWO_STEP.LAST_STEP, step)
                .onConflictDoNothing()
                .awaitFirstOrNull() == 1
            if (isEnabled) {
                tx.insertRecoveryCodes(userId, recoveryCodes)
                tx.refuseUnfinishedLogins(userId)
            }
            isEnabled
        }

    /** @return false when a code of this [step] or a later one was used already, or when the secret has changed. */
    suspend fun useStep(
        userId: UserId,
        secret: String,
        step: Long,
    ): Boolean =
        db
            .update(USER_TWO_STEP)
            .set(USER_TWO_STEP.LAST_STEP, step)
            .where(USER_TWO_STEP.USER_ID.eq(userId))
            .and(USER_TWO_STEP.SECRET.eq(secret))
            .and(USER_TWO_STEP.LAST_STEP.lt(step))
            .awaitFirstOrNull() == 1

    /** @return false when there is no such code any more. */
    suspend fun useRecoveryCode(
        userId: UserId,
        hash: String,
    ): Boolean =
        db
            .deleteFrom(USER_RECOVERY_CODE)
            .where(USER_RECOVERY_CODE.USER_ID.eq(userId))
            .and(USER_RECOVERY_CODE.CODE_HASH.eq(hash))
            .awaitFirstOrNull() == 1

    /** @return false when the user has no secret. */
    suspend fun replaceRecoveryCodes(
        userId: UserId,
        hashes: Collection<String>,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isEnabled = tx.fetchCountAsync(USER_TWO_STEP, USER_TWO_STEP.USER_ID.eq(userId)) > 0
            if (isEnabled) {
                tx.deleteFrom(USER_RECOVERY_CODE).where(USER_RECOVERY_CODE.USER_ID.eq(userId)).awaitFirstOrNull()
                tx.insertRecoveryCodes(userId, hashes)
            }
            isEnabled
        }

    /** Also deletes the recovery codes. */
    suspend fun remove(userId: UserId) {
        db.deleteSecret(userId)
    }

    /** Like [remove], and deletes the sessions of the user when there was something to remove. */
    suspend fun removeAndEndLogins(userId: UserId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.deleteSecret(userId)) tx.endLogins(userId)
        }
    }

    private suspend fun DSLContext.deleteSecret(userId: UserId): Boolean =
        deleteFrom(USER_TWO_STEP).where(USER_TWO_STEP.USER_ID.eq(userId)).awaitFirstOrNull() == 1

    private suspend fun DSLContext.insertRecoveryCodes(
        userId: UserId,
        hashes: Collection<String>,
    ) {
        hashes.forEach { hash ->
            insertInto(USER_RECOVERY_CODE)
                .set(USER_RECOVERY_CODE.USER_ID, userId)
                .set(USER_RECOVERY_CODE.CODE_HASH, hash)
                .awaitFirstOrNull()
        }
    }
}
