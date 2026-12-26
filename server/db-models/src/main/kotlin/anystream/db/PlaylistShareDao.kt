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

import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_SHARE
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.PlaylistPeople
import anystream.models.api.PlaylistPerson
import anystream.models.api.PlaylistRight
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

/**
 * Who sees the playlists of others, with videos as well as with music. Only the owner shares a playlist, with their
 * household and with users whose name they know.
 */
@SingleIn(ServerScope::class)
@Inject
class PlaylistShareDao(
    private val db: DSLContext,
) {
    /** Everybody who sees the playlist, also its owner. */
    suspend fun findViewers(playlistId: UserListId): List<UserId> {
        val owner = db
            .select(USER_LIST.USER_ID)
            .from(USER_LIST)
            .where(USER_LIST.ID.eq(playlistId), USER_LIST.NAME.isNotNull)
            .awaitInto<UserId>()
        val others = db
            .select(USER_LIST_SHARE.USER_ID)
            .from(USER_LIST_SHARE)
            .where(USER_LIST_SHARE.LIST_ID.eq(playlistId))
            .awaitInto<UserId>()
        return owner + others
    }

    /** Null for a playlist that doesn't belong to the user. */
    suspend fun findPeople(
        ownerId: UserId,
        playlistId: UserListId,
    ): PlaylistPeople? {
        val household = db.findHousehold(ownerId, playlistId) ?: return null
        val people = db
            .select(USER.ID, USER.DISPLAY_NAME, USER_LIST_SHARE.CAN_EDIT)
            .from(USER)
            .leftJoin(USER_LIST_SHARE)
            .on(USER_LIST_SHARE.USER_ID.eq(USER.ID), USER_LIST_SHARE.LIST_ID.eq(playlistId))
            .where(USER.ID.ne(ownerId), isMember(household.ownerId).or(USER_LIST_SHARE.USER_ID.isNotNull))
            .orderBy(lower(USER.DISPLAY_NAME), USER.ID)
            .fetchAsync()
            .await()
            .map { (id, name, canEdit) ->
                val right = canEdit?.let { if (it) PlaylistRight.EDIT else PlaylistRight.VIEW }
                PlaylistPerson(id!!, name!!, right)
            }
        return PlaylistPeople(people, canInvite = !household.isManaged)
    }

    /**
     * Shares the playlist with a member of the household, or changes what somebody may do who sees it already.
     *
     * @return false when the user doesn't own it, or can't choose [personId].
     */
    suspend fun share(
        ownerId: UserId,
        playlistId: UserListId,
        personId: UserId,
        right: PlaylistRight,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val household = tx.findHousehold(ownerId, playlistId) ?: return@transactionCoroutine false
            val sharedWith = select(USER_LIST_SHARE.USER_ID).from(USER_LIST_SHARE).where(USER_LIST_SHARE.LIST_ID.eq(playlistId))
            val isKnown = isMember(household.ownerId).or(USER.ID.`in`(sharedWith))
            tx.save(ownerId, playlistId, right, USER.ID.eq(personId).and(isKnown))
        }

    /** Shares the playlist with somebody who signs in with [username]. Profiles without a login can't do this. */
    suspend fun invite(
        ownerId: UserId,
        playlistId: UserListId,
        username: String,
        right: PlaylistRight,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.findHousehold(ownerId, playlistId)?.isManaged != false) return@transactionCoroutine false
            val canSignIn = USER.HOUSEHOLD_ID.isNull.and(USER.DISABLED.isFalse)
            tx.save(ownerId, playlistId, right, USER.USERNAME.eq(username.lowercase()).and(canSignIn))
        }

    /** Owners take the playlist back from everybody, others only leave it themselves. */
    suspend fun remove(
        userId: UserId,
        playlistId: UserListId,
        personId: UserId,
    ): Boolean {
        val owned = select(USER_LIST.ID).from(USER_LIST).where(USER_LIST.USER_ID.eq(userId))
        return db
            .deleteFrom(USER_LIST_SHARE)
            .where(USER_LIST_SHARE.LIST_ID.eq(playlistId), USER_LIST_SHARE.USER_ID.eq(personId))
            .and(USER_LIST_SHARE.USER_ID.eq(userId).or(USER_LIST_SHARE.LIST_ID.`in`(owned)))
            .awaitFirstOrNull() == 1
    }

    /** The household of the owner, null for a playlist that belongs to somebody else. */
    private suspend fun DSLContext.findHousehold(
        ownerId: UserId,
        playlistId: UserListId,
    ): Household? =
        select(USER.ID, USER.HOUSEHOLD_ID, USER.JOINED_HOUSEHOLD_ID)
            .from(USER_LIST)
            .join(USER)
            .on(USER.ID.eq(USER_LIST.USER_ID))
            .where(USER_LIST.ID.eq(playlistId), USER_LIST.USER_ID.eq(ownerId), USER_LIST.NAME.isNotNull)
            .awaitFirstOrNull()
            ?.let { (id, managedBy, joined) -> Household(managedBy ?: joined ?: id!!, isManaged = managedBy != null) }

    private suspend fun DSLContext.save(
        ownerId: UserId,
        playlistId: UserListId,
        right: PlaylistRight,
        person: Condition,
    ): Boolean {
        val personId = select(USER.ID)
            .from(USER)
            .where(person, USER.ID.ne(ownerId))
            .awaitInto<UserId>()
            .singleOrNull()
            ?: return false
        val canEdit = right == PlaylistRight.EDIT
        insertInto(USER_LIST_SHARE)
            .set(USER_LIST_SHARE.LIST_ID, playlistId)
            .set(USER_LIST_SHARE.USER_ID, personId)
            .set(USER_LIST_SHARE.CAN_EDIT, canEdit)
            .set(USER_LIST_SHARE.CREATED_AT, Clock.System.now())
            .onConflict(USER_LIST_SHARE.LIST_ID, USER_LIST_SHARE.USER_ID)
            .doUpdate()
            .set(USER_LIST_SHARE.CAN_EDIT, canEdit)
            .awaitFirstOrNull()
        return true
    }

    /** @property isManaged whether the owner of the playlist is a profile without a login. */
    private class Household(
        val ownerId: UserId,
        val isManaged: Boolean,
    )
}
