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

import anystream.db.tables.references.HOUSEHOLD_BLOCK
import anystream.db.tables.references.HOUSEHOLD_REQUEST
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_IDENTITY
import anystream.db.tables.references.USER_PERMISSION
import anystream.db.tables.references.USER_PRIVACY
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.HouseholdRequest
import anystream.models.HouseholdRequestState
import anystream.models.Permission
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.JoinProblem
import anystream.models.api.MANAGED_PROFILES_MAX
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** An answer that never came. */
private val OPEN_DURATION = 14.days

/** For the news that somebody has joined. */
private val JOINED_DURATION = 14.days

/** Until the same user can be asked again after a no. */
val ASK_AGAIN_AFTER = 7.days

const val OPEN_JOIN_REQUESTS_MAX = 5
const val JOIN_REQUESTS_PER_DAY = 10

sealed interface AskToJoinResult {
    data object Asked : AskToJoinResult

    data class Refused(
        val problem: JoinProblem,
        val until: Instant? = null,
    ) : AskToJoinResult
}

/** Ends what others have asked the user, and what they have asked others. */
internal suspend fun DSLContext.endHouseholdRequests(userId: UserId) {
    update(HOUSEHOLD_REQUEST)
        .set(HOUSEHOLD_REQUEST.STATE, HouseholdRequestState.ENDED)
        .set(HOUSEHOLD_REQUEST.DECIDED_AT, Clock.System.now())
        .where(HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.OPEN))
        .and(HOUSEHOLD_REQUEST.OWNER_ID.eq(userId).or(HOUSEHOLD_REQUEST.USER_ID.eq(userId)))
        .awaitFirstOrNull()
}

/** Users who ask others to join their household. Only the asked one decides. */
@SingleIn(ServerScope::class)
@Inject
class HouseholdRequestDao(
    private val db: DSLContext,
) {
    /**
     * Everyone who [askerId] can ask, whose username is [name], or for [isPart] has it somewhere in one of their names. All others
     * look the same as users who don't exist. Whoever has exactly this username comes first.
     */
    suspend fun findUsers(
        askerId: UserId,
        name: String,
        isPart: Boolean,
        limit: Int,
        now: Instant = Clock.System.now(),
    ): List<User> {
        val isNamed = if (isPart) {
            USER.USERNAME.containsIgnoreCase(name).or(USER.DISPLAY_NAME.containsIgnoreCase(name))
        } else {
            USER.USERNAME.eq(name.lowercase())
        }
        return db
            .selectFrom(USER)
            .where(isNamed, canBeAsked(askerId, now))
            .orderBy(field(USER.USERNAME.eq(name.lowercase())).desc(), USER.DISPLAY_NAME, USER.ID)
            .limit(limit)
            .awaitInto()
    }

    private fun canBeAsked(
        askerId: UserId,
        now: Instant,
    ): Condition {
        val canWatch = exists(
            selectOne()
                .from(USER_PERMISSION)
                .where(USER_PERMISSION.USER_ID.eq(USER.ID))
                .and(USER_PERMISSION.VALUE.`in`(Permission.Global, Permission.ViewCollection)),
        ).or(exists(selectOne().from(USER_IDENTITY).where(USER_IDENTITY.USER_ID.eq(USER.ID), USER_IDENTITY.IS_ADMIN.isTrue)))
        val isHidden = exists(
            selectOne().from(USER_PRIVACY).where(USER_PRIVACY.USER_ID.eq(USER.ID), USER_PRIVACY.CAN_BE_FOUND.isFalse),
        )
        // Otherwise they would disappear at once, which tells it.
        val isWaiting = exists(
            selectOne().from(HOUSEHOLD_REQUEST).where(HOUSEHOLD_REQUEST.USER_ID.eq(USER.ID), isWaitingFor(askerId, now)),
        )
        return USER.ID
            .ne(askerId)
            .and(USER.HOUSEHOLD_ID.isNull)
            .and(USER.DISABLED.isFalse)
            .and(USER.JOINED_HOUSEHOLD_ID.isDistinctFrom(askerId))
            .and(canWatch)
            .andNot(isHidden)
            .and(isWaiting.or(notExists(selectBlock(USER.ID, askerId))))
    }

    private fun selectBlock(
        userId: Field<UserId?>,
        askerId: UserId,
    ) = selectOne().from(HOUSEHOLD_BLOCK).where(HOUSEHOLD_BLOCK.USER_ID.eq(userId), HOUSEHOLD_BLOCK.BLOCKED_USER_ID.eq(askerId))

    private fun isOpen(now: Instant): Condition =
        HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.OPEN).and(HOUSEHOLD_REQUEST.CREATED_AT.gt(now - OPEN_DURATION))

    /** What [ownerId] sees as unanswered. They aren't told that somebody has blocked them. */
    private fun isWaitingFor(
        ownerId: UserId,
        now: Instant,
    ): Condition {
        val isBlocked = HOUSEHOLD_REQUEST.STATE
            .eq(HouseholdRequestState.DECLINED)
            .and(exists(selectBlock(HOUSEHOLD_REQUEST.USER_ID, ownerId)))
        return HOUSEHOLD_REQUEST.OWNER_ID
            .eq(ownerId)
            .and(HOUSEHOLD_REQUEST.CREATED_AT.gt(now - OPEN_DURATION))
            .and(HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.OPEN).or(isBlocked))
    }

    /** @param ownerPinHash for an owner who has no PIN. */
    suspend fun ask(
        ownerId: UserId,
        userId: UserId,
        ownerPinHash: String?,
        now: Instant = Clock.System.now(),
    ): AskToJoinResult =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val owner = tx.fetchUser(ownerId)
            val problem = when {
                owner == null || owner.householdId != null || owner.joinedHouseholdId != null -> JoinProblem.NOT_FOUND
                owner.pinHash == null && ownerPinHash == null && tx.needsPin(ownerId) -> JoinProblem.OWNER_PIN_REQUIRED
                else -> tx.findProblem(ownerId, userId, now)
            }
            if (problem != null) return@transactionCoroutine AskToJoinResult.Refused(problem)
            val declinedAt = tx.fetchDeclined(ownerId, now).find { it.userId == userId }?.decidedAt
            if (declinedAt != null) {
                return@transactionCoroutine AskToJoinResult.Refused(JoinProblem.DECLINED, declinedAt + ASK_AGAIN_AFTER)
            }
            // One that is too old still counts as open for the index.
            tx
                .update(HOUSEHOLD_REQUEST)
                .set(HOUSEHOLD_REQUEST.STATE, HouseholdRequestState.ENDED)
                .set(HOUSEHOLD_REQUEST.DECIDED_AT, now)
                .where(HOUSEHOLD_REQUEST.OWNER_ID.eq(ownerId), HOUSEHOLD_REQUEST.USER_ID.eq(userId))
                .and(HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.OPEN))
                .awaitFirstOrNull()
            if (ownerPinHash != null) tx.setMissingPin(ownerId, ownerPinHash)
            tx
                .insertInto(HOUSEHOLD_REQUEST)
                .set(HOUSEHOLD_REQUEST.OWNER_ID, ownerId)
                .set(HOUSEHOLD_REQUEST.USER_ID, userId)
                .set(HOUSEHOLD_REQUEST.STATE, HouseholdRequestState.OPEN)
                .set(HOUSEHOLD_REQUEST.CREATED_AT, now)
                .awaitFirstOrNull()
            AskToJoinResult.Asked
        }

    /** The limits come before the user, so that they don't tell whether there is one. */
    private suspend fun DSLContext.findProblem(
        ownerId: UserId,
        userId: UserId,
        now: Instant,
    ): JoinProblem? {
        val isWaiting = isWaitingFor(ownerId, now)
        val isMade = HOUSEHOLD_REQUEST.OWNER_ID.eq(ownerId)
        return when {
            fetchCountAsync(HOUSEHOLD_REQUEST, isWaiting.and(HOUSEHOLD_REQUEST.USER_ID.eq(userId))) > 0 -> {
                JoinProblem.ALREADY_ASKED
            }

            fetchCountAsync(USER, isMember(ownerId)) > MANAGED_PROFILES_MAX -> {
                JoinProblem.TOO_MANY_PROFILES
            }

            fetchCountAsync(HOUSEHOLD_REQUEST, isWaiting) >= OPEN_JOIN_REQUESTS_MAX -> {
                JoinProblem.TOO_MANY_REQUESTS
            }

            fetchCountAsync(HOUSEHOLD_REQUEST, isMade.and(HOUSEHOLD_REQUEST.CREATED_AT.gt(now - 1.days))) >= JOIN_REQUESTS_PER_DAY -> {
                JoinProblem.TOO_MANY_TODAY
            }

            fetchCountAsync(USER, USER.ID.eq(userId).and(canBeAsked(ownerId, now))) == 0 -> {
                JoinProblem.NOT_FOUND
            }

            else -> {
                null
            }
        }
    }

    private suspend fun DSLContext.fetchDeclined(
        ownerId: UserId,
        now: Instant,
    ): List<HouseholdRequest> =
        selectFrom(HOUSEHOLD_REQUEST)
            .where(HOUSEHOLD_REQUEST.OWNER_ID.eq(ownerId), HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.DECLINED))
            .and(HOUSEHOLD_REQUEST.DECIDED_AT.gt(now - ASK_AGAIN_AFTER))
            .and(notExists(selectBlock(HOUSEHOLD_REQUEST.USER_ID, ownerId)))
            .orderBy(HOUSEHOLD_REQUEST.ID.desc())
            .awaitInto()

    /** What the user has to answer, the newest first. */
    suspend fun fetchReceived(
        userId: UserId,
        now: Instant = Clock.System.now(),
    ): List<HouseholdRequest> {
        val hasOwner = exists(
            selectOne().from(USER).where(USER.ID.eq(HOUSEHOLD_REQUEST.OWNER_ID), USER.DISABLED.isFalse, USER.JOINED_HOUSEHOLD_ID.isNull),
        )
        return db
            .selectFrom(HOUSEHOLD_REQUEST)
            .where(HOUSEHOLD_REQUEST.USER_ID.eq(userId), isOpen(now), hasOwner)
            .orderBy(HOUSEHOLD_REQUEST.ID.desc())
            .awaitInto()
    }

    /** What isn't answered, as far as the user knows. */
    suspend fun fetchWaiting(
        ownerId: UserId,
        now: Instant = Clock.System.now(),
    ): List<HouseholdRequest> =
        db
            .selectFrom(HOUSEHOLD_REQUEST)
            .where(isWaitingFor(ownerId, now))
            .orderBy(HOUSEHOLD_REQUEST.ID.desc())
            .awaitInto()

    /** Who has declined so lately that they can't be asked again. */
    suspend fun fetchDeclined(
        ownerId: UserId,
        now: Instant = Clock.System.now(),
    ): List<HouseholdRequest> = db.fetchDeclined(ownerId, now)

    /** Who has joined lately and is still there. */
    suspend fun fetchJoined(
        ownerId: UserId,
        now: Instant = Clock.System.now(),
    ): List<HouseholdRequest> =
        db
            .selectFrom(HOUSEHOLD_REQUEST)
            .where(HOUSEHOLD_REQUEST.OWNER_ID.eq(ownerId), HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.ACCEPTED))
            .and(HOUSEHOLD_REQUEST.DECIDED_AT.gt(now - JOINED_DURATION))
            .and(exists(selectOne().from(USER).where(USER.ID.eq(HOUSEHOLD_REQUEST.USER_ID), USER.JOINED_HOUSEHOLD_ID.eq(ownerId))))
            .orderBy(HOUSEHOLD_REQUEST.ID.desc())
            .awaitInto()

    /** Everyone with an open request from or to the user. */
    suspend fun fetchInvolved(userId: UserId): Set<UserId> =
        db
            .selectFrom(HOUSEHOLD_REQUEST)
            .where(HOUSEHOLD_REQUEST.STATE.eq(HouseholdRequestState.OPEN))
            .and(HOUSEHOLD_REQUEST.OWNER_ID.eq(userId).or(HOUSEHOLD_REQUEST.USER_ID.eq(userId)))
            .awaitInto<HouseholdRequest>()
            .flatMapTo(mutableSetOf()) { listOf(it.ownerId, it.userId) }

    /**
     * The user joins the household that they were asked to.
     *
     * @param pinHash for a user who has no PIN.
     * @return why it isn't possible, null when it is done.
     */
    suspend fun accept(
        id: Int,
        userId: UserId,
        pinHash: String?,
        now: Instant = Clock.System.now(),
    ): JoinProblem? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val request = tx.fetchOpen(id, userId, now) ?: return@transactionCoroutine JoinProblem.NOT_FOUND
            val owner = tx.fetchUser(request.ownerId)?.takeIf { it.disabled != true }
                ?: return@transactionCoroutine JoinProblem.NOT_FOUND
            // Without it, everyone could switch to them.
            if (owner.pinHash == null && tx.needsPin(owner.id)) return@transactionCoroutine JoinProblem.OWNER_HAS_NO_PIN
            val accountPinHash = tx.fetchUser(userId)?.pinHash ?: pinHash
            if (accountPinHash == null && tx.needsPin(userId)) return@transactionCoroutine JoinProblem.PIN_REQUIRED
            when (tx.addToHousehold(owner.id, userId, ownerPinHash = null, accountPinHash)) {
                AddAccountResult.ADDED -> {
                    tx.decide(id, HouseholdRequestState.ACCEPTED, now)
                    null
                }

                AddAccountResult.NOT_FOUND -> {
                    JoinProblem.NOT_FOUND
                }

                AddAccountResult.TOO_MANY_PROFILES -> {
                    JoinProblem.TOO_MANY_PROFILES
                }

                AddAccountResult.IN_HOUSEHOLD -> {
                    JoinProblem.IN_HOUSEHOLD
                }

                AddAccountResult.HAS_PROFILES -> {
                    JoinProblem.HAS_PROFILES
                }
            }
        }

    private suspend fun DSLContext.fetchOpen(
        id: Int,
        userId: UserId,
        now: Instant,
    ): HouseholdRequest? =
        selectFrom(HOUSEHOLD_REQUEST)
            .where(HOUSEHOLD_REQUEST.ID.eq(id), HOUSEHOLD_REQUEST.USER_ID.eq(userId), isOpen(now))
            .awaitFirstOrNullInto()

    private suspend fun DSLContext.decide(
        id: Int,
        state: HouseholdRequestState,
        now: Instant,
    ) {
        update(HOUSEHOLD_REQUEST)
            .set(HOUSEHOLD_REQUEST.STATE, state)
            .set(HOUSEHOLD_REQUEST.DECIDED_AT, now)
            .where(HOUSEHOLD_REQUEST.ID.eq(id))
            .awaitFirstOrNull()
    }

    /**
     * @param isBlocking whether the same user can't ask again.
     * @return who had asked, null when the request isn't open anymore.
     */
    suspend fun decline(
        id: Int,
        userId: UserId,
        isBlocking: Boolean,
        now: Instant = Clock.System.now(),
    ): UserId? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val request = tx.fetchOpen(id, userId, now) ?: return@transactionCoroutine null
            tx.decide(id, HouseholdRequestState.DECLINED, now)
            if (isBlocking) {
                tx
                    .insertInto(HOUSEHOLD_BLOCK)
                    .set(HOUSEHOLD_BLOCK.USER_ID, userId)
                    .set(HOUSEHOLD_BLOCK.BLOCKED_USER_ID, request.ownerId)
                    .set(HOUSEHOLD_BLOCK.CREATED_AT, now)
                    .onConflictDoNothing()
                    .awaitFirstOrNull()
            }
            request.ownerId
        }

    /** @return who was asked, null when there is nothing to take back. */
    suspend fun withdraw(
        id: Int,
        ownerId: UserId,
        now: Instant = Clock.System.now(),
    ): UserId? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val request = tx
                .selectFrom(HOUSEHOLD_REQUEST)
                .where(HOUSEHOLD_REQUEST.ID.eq(id), isWaitingFor(ownerId, now))
                .awaitFirstOrNullInto<HouseholdRequest>()
                ?: return@transactionCoroutine null
            tx.decide(id, HouseholdRequestState.WITHDRAWN, now)
            request.userId
        }

    suspend fun fetchBlocked(userId: UserId): List<User> =
        db
            .select(*USER.fields())
            .from(USER)
            .join(HOUSEHOLD_BLOCK)
            .on(HOUSEHOLD_BLOCK.BLOCKED_USER_ID.eq(USER.ID))
            .where(HOUSEHOLD_BLOCK.USER_ID.eq(userId))
            .orderBy(USER.DISPLAY_NAME, USER.ID)
            .awaitInto()

    suspend fun unblock(
        userId: UserId,
        blockedId: UserId,
    ): Boolean =
        db
            .deleteFrom(HOUSEHOLD_BLOCK)
            .where(HOUSEHOLD_BLOCK.USER_ID.eq(userId), HOUSEHOLD_BLOCK.BLOCKED_USER_ID.eq(blockedId))
            .awaitFirstOrNull() == 1

    suspend fun canBeFound(userId: UserId): Boolean =
        db.fetchCountAsync(USER_PRIVACY, USER_PRIVACY.USER_ID.eq(userId).and(USER_PRIVACY.CAN_BE_FOUND.isFalse)) == 0

    suspend fun updateCanBeFound(
        userId: UserId,
        canBeFound: Boolean,
    ) {
        db
            .insertInto(USER_PRIVACY)
            .set(USER_PRIVACY.USER_ID, userId)
            .set(USER_PRIVACY.CAN_BE_FOUND, canBeFound)
            .onConflict(USER_PRIVACY.USER_ID)
            .doUpdate()
            .set(USER_PRIVACY.CAN_BE_FOUND, canBeFound)
            .awaitFirstOrNull()
    }
}
