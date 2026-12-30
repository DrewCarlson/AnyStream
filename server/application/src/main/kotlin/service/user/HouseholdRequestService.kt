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
package anystream.service.user

import anystream.data.UserSession
import anystream.db.ASK_AGAIN_AFTER
import anystream.db.AskToJoinResult
import anystream.db.HouseholdDao
import anystream.db.HouseholdRequestDao
import anystream.db.SettingsDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.HouseholdRequest
import anystream.models.HouseholdRequestState
import anystream.models.User
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.FindingUsers
import anystream.models.api.JoinProblem
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestError
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.Notification
import anystream.models.api.PART_OF_NAME_LENGTH_MIN
import anystream.models.toPublic
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration

private const val FOUND_USERS_MAX = 10

sealed interface FindUsersResult {
    class Found(
        val users: List<UserPublic>,
    ) : FindUsersResult

    class TooManyAttempts(
        val wait: Duration,
    ) : FindUsersResult
}

/**
 * Users find others and ask them to join their household. Nobody learns more about others than their names and color, or why
 * somebody isn't found or doesn't answer.
 */
@SingleIn(ServerScope::class)
@Inject
class HouseholdRequestService(
    private val requestDao: HouseholdRequestDao,
    private val householdDao: HouseholdDao,
    private val userDao: UserDao,
    private val settingsDao: SettingsDao,
    private val loginThrottle: LoginThrottle,
    private val bus: NotificationBus,
) {
    /** The user of [session] when they have signed in by themself. In their household, others can use it with a PIN. */
    suspend fun findSelf(session: UserSession): User? =
        userDao.fetchUser(session.userId)?.takeIf { it.householdId == null && session.ownerId == null }

    /** Who already is in the household of somebody else can't ask. */
    private suspend fun findAsker(session: UserSession): User? = findSelf(session)?.takeIf { it.joinedHouseholdId == null }

    private suspend fun findingUsers(): FindingUsers =
        when (settingsDao.get(ServerSettings.FindUsers)) {
            ServerSettings.FIND_USERS_OFF -> FindingUsers.OFF
            ServerSettings.FIND_USERS_BY_PART -> FindingUsers.PART_OF_NAME
            else -> FindingUsers.FULL_USERNAME
        }

    suspend fun fetchRequests(user: User): JoinRequestsResponse {
        val received = requestDao.fetchReceived(user.id)
        val waiting = requestDao.fetchWaiting(user.id)
        val declined = requestDao.fetchDeclined(user.id).filter { no -> waiting.none { it.userId == no.userId } }.distinctBy { it.userId }
        val joined = requestDao.fetchJoined(user.id)
        val ids = received.map { it.ownerId } + (waiting + declined + joined).map { it.userId } + listOfNotNull(user.joinedHouseholdId)
        val users = userDao.fetchUsers(ids.distinct()).associateBy { it.id }
        val household = users[user.joinedHouseholdId]?.displayName
        val ownersWithoutPin = received
            .mapNotNull { users[it.ownerId] }
            .filter { it.pinHash == null && householdDao.needsPin(it.id) }
            .map { it.id }
        val hasProfiles = received.isNotEmpty() && householdDao.fetchMembers(user.id).size > 1

        fun HouseholdRequest.toJoinRequest(
            other: UserId,
            isReceived: Boolean = false,
            isDeclined: Boolean = false,
        ): JoinRequest? {
            val person = users[other] ?: return null
            val problem = when {
                !isReceived -> null
                household != null -> JoinProblem.IN_HOUSEHOLD
                hasProfiles -> JoinProblem.HAS_PROFILES
                person.id in ownersWithoutPin -> JoinProblem.OWNER_HAS_NO_PIN
                else -> null
            }
            return JoinRequest(
                id = id ?: return null,
                user = person.toPublic(),
                createdAt = createdAt,
                // Nobody is told that somebody has blocked them.
                decidedAt = decidedAt.takeIf { isDeclined || state == HouseholdRequestState.ACCEPTED },
                problem = problem,
                household = household.takeIf { problem == JoinProblem.IN_HOUSEHOLD },
                canAskAgainAt = decidedAt?.takeIf { isDeclined }?.plus(ASK_AGAIN_AFTER),
            )
        }
        return JoinRequestsResponse(
            received = received.mapNotNull { it.toJoinRequest(it.ownerId, isReceived = true) },
            sent = waiting.mapNotNull { it.toJoinRequest(it.userId) } +
                declined.mapNotNull { it.toJoinRequest(it.userId, isDeclined = true) },
            joined = joined.mapNotNull { it.toJoinRequest(it.userId) },
            finding = findingUsers().takeIf { user.joinedHouseholdId == null },
        )
    }

    /** @return null when the user can't ask others. */
    suspend fun findUsers(
        session: UserSession,
        name: String,
    ): FindUsersResult? {
        val asker = findAsker(session) ?: return null
        loginThrottle.startUserSearch(asker.id)?.let { return FindUsersResult.TooManyAttempts(it) }
        val finding = findingUsers()
        val isPart = finding == FindingUsers.PART_OF_NAME
        val trimmed = name.trim()
        val isPossible = finding != FindingUsers.OFF && trimmed.length >= (if (isPart) PART_OF_NAME_LENGTH_MIN else 1)
        val users = if (isPossible) requestDao.findUsers(asker.id, trimmed, isPart, FOUND_USERS_MAX) else emptyList()
        return FindUsersResult.Found(users.map { it.toPublic() })
    }

    /** @return why nobody was asked, null when it is done. */
    suspend fun ask(
        session: UserSession,
        userId: UserId,
        ownerPin: String?,
    ): JoinRequestError? {
        val asker = findAsker(session) ?: return JoinRequestError(JoinProblem.NOT_FOUND)
        if (findingUsers() == FindingUsers.OFF) return JoinRequestError(JoinProblem.NOT_FOUND)
        val pinHash = if (asker.pinHash == null) ownerPin?.let { hashPin(it) } else null
        return when (val result = requestDao.ask(asker.id, userId, pinHash)) {
            is AskToJoinResult.Refused -> {
                JoinRequestError(result.problem, result.until)
            }

            AskToJoinResult.Asked -> {
                tellChanged(setOf(asker.id, userId))
                null
            }
        }
    }

    /** @return why the user can't join, null when they have. */
    suspend fun accept(
        user: User,
        id: Int,
        pin: String?,
    ): JoinRequestError? {
        val involved = requestDao.fetchInvolved(user.id)
        val pinHash = if (user.pinHash == null) pin?.let { hashPin(it) } else null
        val problem = requestDao.accept(id, user.id, pinHash)
        if (problem != null) return JoinRequestError(problem)
        tellChanged(involved + user.id)
        return null
    }

    suspend fun decline(
        user: User,
        id: Int,
        isBlocking: Boolean,
    ): Boolean {
        val ownerId = requestDao.decline(id, user.id, isBlocking) ?: return false
        tellChanged(if (isBlocking) setOf(user.id) else setOf(user.id, ownerId))
        return true
    }

    suspend fun withdraw(
        user: User,
        id: Int,
    ): Boolean {
        val askedId = requestDao.withdraw(id, user.id) ?: return false
        tellChanged(setOf(user.id, askedId))
        return true
    }

    suspend fun fetchBlocked(user: User): List<UserPublic> = requestDao.fetchBlocked(user.id).map { it.toPublic() }

    suspend fun unblock(
        user: User,
        blockedId: UserId,
    ): Boolean = requestDao.unblock(user.id, blockedId)

    suspend fun canBeFound(user: User): Boolean = requestDao.canBeFound(user.id)

    suspend fun updateCanBeFound(
        user: User,
        canBeFound: Boolean,
    ) = requestDao.updateCanBeFound(user.id, canBeFound)

    private suspend fun hashPin(pin: String): String = withContext(Dispatchers.Default) { hashSecret(pin) }

    private fun tellChanged(userIds: Set<UserId>) = userIds.forEach { bus.tryEmit(Notification.HouseholdRequestsChanged(it)) }
}
