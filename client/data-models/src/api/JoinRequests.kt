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
package anystream.models.api

import anystream.models.TolerantEnumSerializer
import anystream.models.UserId
import anystream.models.UserPublic
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** How many letters are needed where a part of a name is enough. */
const val PART_OF_NAME_LENGTH_MIN = 2

/** How users find others to ask them. */
enum class FindingUsers {
    OFF,
    FULL_USERNAME,
    PART_OF_NAME,
}

internal object FindingUsersSerializer : TolerantEnumSerializer<FindingUsers>(FindingUsers.entries)

/** Not in an address, as those can be stored in logs. */
@Serializable
class FindUsersBody(
    val name: String,
)

/** Somebody is asked to join the household of somebody else. */
@Poko
@Serializable
class JoinRequest(
    val id: Int,
    /** The other person. */
    val user: UserPublic,
    val createdAt: Instant,
    /** When the asked person has joined or declined. */
    val decidedAt: Instant? = null,
    /** Why the user can't join now, only for one that they got. Null also stands for reasons that only newer servers know. */
    @Serializable(JoinProblemSerializer::class)
    val problem: JoinProblem? = null,
    /** The name of the user whose household it is with [JoinProblem.IN_HOUSEHOLD]. */
    val household: String? = null,
    /** After a no. */
    val canAskAgainAt: Instant? = null,
)

@Poko
@Serializable
class JoinRequestsResponse(
    /** What the user has to answer. */
    val received: List<JoinRequest>,
    /** Those of the user that aren't answered or were declined lately. */
    val sent: List<JoinRequest>,
    /** Who has joined the household of the user lately. */
    val joined: List<JoinRequest>,
    /** Null when the user can't ask others, or in a way that only newer clients know. */
    @Serializable(FindingUsersSerializer::class)
    val finding: FindingUsers?,
)

@Serializable
class AskToJoinBody(
    val userId: UserId,
    /** Like [ProfileBody.ownerPin]. */
    val ownerPin: String? = null,
)

@Serializable
class JoinHouseholdBody(
    /** Others in the household need one to switch to the account. Only used when it has none. */
    val pin: String? = null,
)

@Serializable
class DeclineToJoinBody(
    /** Whether the same user can't ask again. */
    val block: Boolean = false,
)

enum class JoinProblem {
    /** There is no such user, or they can't be asked, which the one who asks isn't told. */
    NOT_FOUND,

    /** The user who asks can manage the server and has no PIN. */
    OWNER_PIN_REQUIRED,
    TOO_MANY_PROFILES,
    TOO_MANY_REQUESTS,
    TOO_MANY_TODAY,
    ALREADY_ASKED,

    /** With [JoinRequestError.until]. */
    DECLINED,

    // For the one who was asked.

    PIN_REQUIRED,

    /** An account can only be in one. */
    IN_HOUSEHOLD,

    /** The account has a household of its own. */
    HAS_PROFILES,

    /** The one who asks can manage the server and has no PIN anymore. */
    OWNER_HAS_NO_PIN,
}

internal object JoinProblemSerializer : TolerantEnumSerializer<JoinProblem>(JoinProblem.entries)

/** Why somebody wasn't asked or couldn't join. */
@Poko
@Serializable
class JoinRequestError(
    @Serializable(JoinProblemSerializer::class)
    val problem: JoinProblem?,
    val until: Instant? = null,
)

/** What others learn about the user. */
@Poko
@Serializable
class UserPrivacy(
    val canBeFound: Boolean,
)
