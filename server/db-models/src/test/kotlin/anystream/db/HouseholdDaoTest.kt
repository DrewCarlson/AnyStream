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

import anystream.db.tables.references.SESSION
import anystream.db.util.fetchCountAsync
import anystream.models.AuthSource
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.Session
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.MANAGED_PROFILES_MAX
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock

private val VIEWER = setOf(Permission.ViewCollection)

class HouseholdDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ HouseholdDao(db) })
        val userDao by bindForTest({ UserDao(db) })
        val accessDao by bindForTest({ UserAccessDao(db) })
        val sessions by bindForTest({ SessionsDao(db) })

        suspend fun insertOwner(
            index: Int,
            permissions: Set<Permission> = VIEWER,
        ): User = userDao.insertUser(createUserObject(index), permissions)

        fun profile(
            owner: User,
            index: Int,
        ): User = createUserObject(index).copy(passwordHash = null, authSource = AuthSource.MANAGED, householdId = owner.id)

        suspend fun insertProfile(
            owner: User,
            index: Int,
            access: ContentAccess = ContentAccess.All,
        ): User = dao.insertProfile(profile(owner, index), access).shouldNotBeNull()

        suspend fun insertSession(
            id: String,
            user: User,
        ) = sessions.insert(session(id, user), userDao.fetchUser(user.id)?.loginVersion ?: 0) shouldBe true

        suspend fun sessionIds(user: User) = sessions.fetchSessions(user.id).map { it.id.value }.toSet()

        test("a user manages a limited number of profiles, which are deleted with them") {
            val owner = insertOwner(0)
            val other = insertOwner(1)
            val profiles = List(MANAGED_PROFILES_MAX) { insertProfile(owner, it + 10) }

            dao.insertProfile(profile(owner, 100), ContentAccess.All).shouldBeNull()
            dao.fetchMembers(owner.id).map { it.id } shouldBe listOf(owner.id) + profiles.map { it.id }
            dao.fetchMembers(other.id).map { it.id } shouldBe listOf(other.id)
            userDao.fetchPermissions(profiles.first().id) shouldBe VIEWER
            insertSession("profile", profiles.first())

            userDao.deleteUser(owner.id) shouldBe DeleteUserResult.DELETED

            userDao.fetchUsers().map { it.id } shouldBe listOf(other.id)
            db.fetchCountAsync(SESSION) shouldBe 0
            dao.insertProfile(profile(owner, 100), ContentAccess.All).shouldBeNull()
        }

        test("an account that was added is in one household and manages itself") {
            val owner = insertOwner(0)
            val other = insertOwner(1)
            val friend = insertOwner(2, VIEWER + Permission.ManageCollection)
            val limitsDao = UserLimitsDao(db)
            dao.addAccount(owner.id, friend.copy(loginVersion = 5), "pin", "own") shouldBe AddAccountResult.NOT_FOUND
            dao.addAccount(owner.id, friend, "pin", "own") shouldBe AddAccountResult.ADDED
            dao.addAccount(other.id, friend, "pin", "own") shouldBe AddAccountResult.IN_HOUSEHOLD
            dao.addAccount(friend.id, other, "pin", "own") shouldBe AddAccountResult.NOT_FOUND
            dao.addAccount(other.id, owner, "pin", "own") shouldBe AddAccountResult.HAS_PROFILES
            userDao.fetchUser(owner.id)?.pinHash shouldBe "pin"
            userDao.fetchUser(other.id)?.pinHash.shouldBeNull()
            userDao.fetchUser(friend.id)?.pinHash shouldBe "own"
            dao.fetchMembers(owner.id).map { it.id } shouldBe listOf(owner.id, friend.id)

            accessDao.save(owner.id, ContentAccess(maxAge = 6))
            accessDao.findAccess(friend.id, VIEWER) shouldBe ContentAccess.All
            limitsDao.fetchAccountId(friend.id) shouldBe friend.id
            ViewingTimeDao(db).findLimits(friend.id).shouldBeNull()

            dao.removePin(friend.id) shouldBe false
            dao.removePin(owner.id) shouldBe true
            userDao.fetchUser(owner.id)?.pinHash.shouldBeNull()

            userDao.deleteUser(owner.id) shouldBe DeleteUserResult.DELETED
            userDao
                .fetchUser(friend.id)
                .shouldNotBeNull()
                .joinedHouseholdId
                .shouldBeNull()
            dao.removePin(friend.id) shouldBe true
        }

        test("a switch to an account that leaves the household in the meantime is refused") {
            val owner = insertOwner(0)
            val friend = insertOwner(1)
            dao.addAccount(owner.id, friend, "pin", "own") shouldBe AddAccountResult.ADDED
            insertSession("friend", friend)
            val switching = userDao.fetchUser(friend.id).shouldNotBeNull()

            dao.removeAccount(owner.id, friend.id) shouldBe true

            sessions.insert(session("switched", friend), switching.loginVersion ?: 0) shouldBe false
            sessionIds(friend) shouldBe setOf("friend")
        }

        test("the limits for streaming are those of the user who manages the profile") {
            val limitsDao = UserLimitsDao(db)
            val owner = insertOwner(0)
            val profile = insertProfile(owner, 1)
            limitsDao.fetchAccountId(profile.id) shouldBe owner.id
            limitsDao.fetchAccountId(owner.id) shouldBe owner.id
            limitsDao.save(profile.id, UserStreamLimits(maxStreams = 1)) shouldBe false
            limitsDao.fetchAll() shouldBe emptyMap()
        }

        test("a change keeps the limits when it has none") {
            val limits = ContentAccess(maxAge = 6)
            val profile = insertProfile(insertOwner(0), 1, limits)

            dao.updateProfile(profile.id, "Lea", AvatarColor.TEAL, access = null)
            userDao.fetchUser(profile.id).shouldNotBeNull().run { displayName to avatarColor } shouldBe ("Lea" to AvatarColor.TEAL)
            accessDao.fetchLimits(profile.id) shouldBe limits

            dao.updateProfile(profile.id, "Lea", avatarColor = null, ContentAccess.All)
            userDao
                .fetchUser(profile.id)
                .shouldNotBeNull()
                .avatarColor
                .shouldBeNull()
            accessDao.fetchLimits(profile.id) shouldBe ContentAccess.All

            dao.updateProfile(UserId("unknown"), "Lea", null, limits)
            accessDao.fetchLimits().keys.shouldBeEmpty()
        }

        test("profiles don't see more than the user who manages them") {
            val movies = library.libraryId(MediaKind.MOVIE)
            val shows = library.libraryId(MediaKind.TV)
            val owner = insertOwner(0)
            val profile = insertProfile(owner, 1, ContentAccess(setOf(movies, shows), maxAge = 12, allowsUnrated = true))

            accessDao.save(owner.id, ContentAccess(setOf(movies), maxAge = 16))
            accessDao.findAccess(profile.id, VIEWER) shouldBe ContentAccess(setOf(movies), maxAge = 12)
            accessDao.save(profile.id, ContentAccess.All)
            accessDao.findAccess(profile.id, VIEWER) shouldBe ContentAccess(setOf(movies), maxAge = 16)
            // It doesn't work the other way round.
            accessDao.save(profile.id, ContentAccess(maxAge = 0))
            accessDao.findAccess(owner.id, VIEWER) shouldBe ContentAccess(setOf(movies), maxAge = 16)

            // Limits don't apply to administrators, so they don't for their profiles.
            userDao.replacePermissions(owner.id, setOf(Permission.Global))
            accessDao.findAccess(profile.id, VIEWER) shouldBe ContentAccess(maxAge = 0)
        }

        test("limits of profiles don't change what everyone can see") {
            val owner = insertOwner(0)
            insertProfile(owner, 1, ContentAccess(emptySet(), maxAge = 0))
            accessDao.findCommonAccess() shouldBe ContentAccess.All
            accessDao.save(owner.id, ContentAccess(maxAge = 16))
            accessDao.findCommonAccess() shouldBe ContentAccess(maxAge = 16)
        }

        test("a session is replaced once") {
            val owner = insertOwner(0)
            val profile = insertProfile(owner, 1)
            insertSession("first", owner)

            sessions.replace(SessionId("first"), session("second", profile), 0) shouldBe true
            sessions.replace(SessionId("first"), session("third", owner), 0) shouldBe false
            sessionIds(owner) shouldBe setOf("second")

            // The user changed since the switch began, so the session before stays.
            sessions.replace(SessionId("second"), session("third", owner), 1) shouldBe false
            userDao.updateDisabled(profile.id, isDisabled = true, isOidcEnabled = false)
            insertSession("first", owner)
            sessions.replace(SessionId("first"), session("third", profile), 1) shouldBe false
            sessionIds(owner) shouldBe setOf("first")
        }

        test("the sessions of profiles end with those of the user who manages them") {
            val owner = insertOwner(0)
            val (first, second) = List(2) { insertProfile(owner, it + 1) }
            val other = insertOwner(3)
            insertSession("other", other)

            suspend fun insertSessions() {
                insertSession("owner", owner)
                insertSession("first", first)
                insertSession("second", second)
            }

            insertSessions()
            sessionIds(owner) shouldBe setOf("owner", "first", "second")
            sessionIds(first) shouldBe setOf("first")
            sessions.deleteOfUser(first.id, "public-owner") shouldBe false
            sessions.deleteOfUser(first.id, "public-second") shouldBe false
            sessions.deleteOfUser(owner.id, "public-second") shouldBe true
            sessions.deleteOthers(first.id, SessionId("first"))
            sessionIds(owner) shouldBe setOf("owner", "first")
            sessions.deleteOthers(owner.id, SessionId("owner"))
            sessionIds(owner) shouldBe setOf("owner")

            listOf<suspend () -> Unit>(
                { userDao.replacePassword(owner.id, "hash") },
                { userDao.replacePermissions(owner.id, setOf(Permission.Global)) },
                { userDao.updateDisabled(owner.id, isDisabled = true, isOidcEnabled = false) },
            ).forEach { change ->
                sessions.deleteOthers(owner.id, SessionId("none"))
                insertSessions()
                val version = userDao.fetchUser(first.id)?.loginVersion ?: 0

                // Another one is needed so the owner isn't the last administrator.
                userDao.replacePermissions(other.id, setOf(Permission.Global))
                change()

                sessionIds(owner).shouldBeEmpty()
                sessions.insert(session("late", first), version) shouldBe false
            }
        }
    })

private fun session(
    id: String,
    user: User,
) = Session(id = SessionId(id), userId = user.id, data = "{}", createdAt = Clock.System.now(), publicId = "public-$id")
