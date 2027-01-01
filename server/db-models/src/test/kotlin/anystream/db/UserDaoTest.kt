/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.RequestState
import anystream.models.Session
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import anystream.models.WantedVersionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

class UserDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val dao: UserDao by bindForTest({ UserDao(db) })

        test("insert user without permissions") {
            val user = createUserObject()
            val newUser = dao.insertUser(user, emptySet())

            newUser.shouldNotBeNull()

            newUser.id shouldBeEqual user.id
            newUser.username shouldBeEqual user.username
            newUser.displayName shouldBeEqual user.displayName
            newUser.passwordHash.shouldNotBeNull() shouldBeEqual user.passwordHash.shouldNotBeNull()
        }

        test("insert user with permissions") {
            val user = createUserObject()
            val newUser = dao.insertUser(user, Permission.all)

            newUser.shouldNotBeNull()

            newUser.id shouldBeEqual user.id
            newUser.username shouldBeEqual user.username
            newUser.displayName shouldBeEqual user.displayName
            newUser.passwordHash.shouldNotBeNull() shouldBeEqual user.passwordHash.shouldNotBeNull()
        }

        test("nothing is downloaded anymore for a deleted user and their profiles") {
            val library = TestLibrary(db)
            val requests = MediaRequestDao(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val (parent, child, other) = listOf("parent", "child", "other").map { library.addUser(it) }
            db.execute("UPDATE user SET household_id = 'parent' WHERE id = 'child'")

            suspend fun grant(
                user: UserId,
                name: String,
            ): WantedVersionId {
                val movie = library.addMovie(name, hasFile = false)
                val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).copy(isMonitored = false)
                wanted.addVersion(createWantedTitle(movie), version)
                items.add(listOf(createWantedItem(version).copy(isMonitored = false)))
                val request = createMediaRequest(user, "tmdb:movie:$name").copy(state = RequestState.STARTING, grantedAt = ACQUISITION_TIME)
                val id = (requests.create(request, dailyLimit = null) as CreateRequestResult.Created).request.id!!
                requests.prepare(listOf(id), version.id, ACQUISITION_TIME)
                requests.grant(id, ACQUISITION_TIME, emptySet(), ACQUISITION_TIME)
                return version.id
            }

            suspend fun isGranted(id: WantedVersionId) = items.findByVersions(listOf(id)).single().requestGrantedAt != null
            val versions = listOf(grant(parent, "a"), grant(child, "b"), grant(other, "c"))
            versions.map { isGranted(it) } shouldBe listOf(true, true, true)
            dao.deleteUser(parent) shouldBe DeleteUserResult.DELETED
            versions.map { isGranted(it) } shouldBe listOf(false, false, true)
        }

        test("fetch user permissions") {
            val user = createUserObject()
            val viewer = createUserObject(index = 1)

            dao.insertUser(user, Permission.all).shouldNotBeNull()
            dao.insertUser(viewer, setOf(Permission.ViewCollection)).shouldNotBeNull()

            dao.fetchPermissions(user.id) shouldBe Permission.all
            dao.fetchPermissions(viewer.id) shouldBe setOf(Permission.ViewCollection)
        }

        test("fetch user permissions - invalid user id") {
            dao.fetchPermissions(UserId("not-a-real-user-id")).shouldBeEmpty()
        }

        test("fetch user by id") {
            val userObject = createUserObject()
            val id = dao
                .insertUser(userObject, emptySet())
                .shouldNotBeNull()
                .id

            val loadedUser = dao.fetchUser(id)

            loadedUser.shouldNotBeNull()

            loadedUser.id shouldBeEqual id
            loadedUser.username shouldBeEqual userObject.username
            loadedUser.displayName shouldBeEqual userObject.displayName
            loadedUser.passwordHash.shouldNotBeNull() shouldBeEqual userObject.passwordHash.shouldNotBeNull()
        }

        test("fetch users") {
            val userObjects = List(2, ::createUserObject)
            userObjects.forEach { user ->
                dao.insertUser(user, emptySet()).shouldNotBeNull()
            }

            val dbUsers = dao
                .fetchUsers()
                .shouldHaveSize(2)
                .toList()

            userObjects.forEachIndexed { index, user ->
                dbUsers[index].shouldBe(user)
            }
        }

        test("fetch users when empty") {
            dao.fetchUsers().shouldBeEmpty()
        }

        test("delete user") {
            val user = dao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()

            dao.deleteUser(user.id) shouldBe DeleteUserResult.DELETED

            dao.fetchUser(user.id).shouldBeNull()
        }

        test("delete user removes sessions") {
            val user = dao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            val other = dao.insertUser(createUserObject(1), emptySet()).shouldNotBeNull()
            val sessions = SessionsDao(db)
            sessions.insert(session("deleted", user), 0) shouldBe true
            sessions.insert(session("kept", other), 0) shouldBe true

            dao.deleteUser(user.id) shouldBe DeleteUserResult.DELETED

            sessions.find(SessionId("deleted")).shouldBeNull()
            sessions.find(SessionId("kept")).shouldNotBeNull()
        }

        test("the last administrator is kept") {
            val admin = dao.insertUser(createUserObject(0), Permission.all)
            val other = dao.insertUser(createUserObject(1), setOf(Permission.ManageCollection))

            dao.deleteUser(admin.id) shouldBe DeleteUserResult.LAST_ADMIN
            dao.fetchUser(admin.id) shouldBe admin
            dao.deleteUser(other.id) shouldBe DeleteUserResult.DELETED
            dao.deleteUser(other.id) shouldBe DeleteUserResult.NOT_FOUND
        }

        test("users only end their own sessions") {
            val user = dao.insertUser(createUserObject(0), emptySet())
            val other = dao.insertUser(createUserObject(1), emptySet())
            val sessions = SessionsDao(db)
            listOf(session("first", user), session("second", user), session("third", user), session("other", other)).forEach {
                sessions.insert(it, 0) shouldBe true
            }

            sessions.deleteOfUser(other.id, "public-first") shouldBe false
            sessions.deleteOfUser(user.id, "public-first") shouldBe true
            sessions.deleteOfUser(user.id, "public-first") shouldBe false
            sessions.deleteOthers(user.id, SessionId("second"))

            sessions.fetchSessions(user.id).map { it.id.value } shouldBe listOf("second")
            sessions.fetchSessions(other.id).map { it.id.value } shouldBe listOf("other")
        }

        test("one administrator who isn't disabled remains") {
            val first = dao.insertUser(createUserObject(0), setOf(Permission.Global))
            val second = dao.insertUser(createUserObject(1), setOf(Permission.Global))

            dao.updateDisabled(first.id, isDisabled = true, isOidcEnabled = false) shouldBe ChangeUserResult.CHANGED
            dao.updateDisabled(second.id, isDisabled = true, isOidcEnabled = false) shouldBe ChangeUserResult.LAST_ADMIN
            dao.managePermissions(second.id, setOf(Permission.ViewCollection), isOidcEnabled = false) shouldBe ChangeUserResult.LAST_ADMIN
            dao.managePermissions(second.id, Permission.all, isOidcEnabled = false) shouldBe ChangeUserResult.CHANGED
            dao.updateDisabled(UserId("unknown"), isDisabled = true, isOidcEnabled = false) shouldBe ChangeUserResult.NOT_FOUND
        }

        test("update user - display name") {
            val user = dao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            delay(1.seconds)

            dao.updateDisplayName(user.id, "updated-username").shouldBeTrue()

            dao
                .fetchUser(user.id)
                .shouldNotBeNull()
                .apply {
                    id shouldBeEqual user.id
                    username shouldBeEqual user.username
                    displayName shouldBeEqual "updated-username"
                    passwordHash.shouldNotBeNull() shouldBeEqual user.passwordHash.shouldNotBeNull()
                    createdAt shouldBeEqual user.createdAt
                    updatedAt shouldBeGreaterThan user.updatedAt
                }
        }

        test("update user - password name") {
            val user = dao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            delay(1.seconds)

            dao.updatePassword(user.id, user.displayName, "test-pw-hash", "updated-password-hash", null).shouldBeTrue()

            val updatedUser = dao.fetchUser(user.id).shouldNotBeNull()

            updatedUser.id shouldBeEqual user.id
            updatedUser.username shouldBeEqual user.username
            updatedUser.displayName shouldBeEqual user.displayName
            updatedUser.passwordHash.shouldNotBeNull() shouldBeEqual "updated-password-hash"
            updatedUser.createdAt shouldBeEqual user.createdAt
            updatedUser.updatedAt shouldBeGreaterThan user.updatedAt
        }

        test("a password that changed meanwhile is kept") {
            val user = dao.insertUser(createUserObject(), emptySet())
            val sessions = SessionsDao(db)
            sessions.insert(session("session", user), 0) shouldBe true
            val current = dao.fetchUser(user.id)

            dao.updatePassword(user.id, "updated", "older-hash", "updated-hash", null) shouldBe false

            dao.fetchUser(user.id) shouldBe current
            sessions.find(SessionId("session")).shouldNotBeNull()
        }

        test("count users") {
            repeat(5) { i ->
                dao.insertUser(createUserObject(i), emptySet()).shouldNotBeNull()
            }
            dao.countUsers() shouldBe 5
        }

        test("update user only changes that user") {
            val user = dao.insertUser(createUserObject(0), emptySet())
            val other = dao.insertUser(createUserObject(1), emptySet())

            dao.updatePassword(user.id, "updated", "test-pw-hash", "updated-hash", null).shouldBeTrue()

            dao.fetchUser(user.id).shouldNotBeNull().displayName shouldBe "updated"
            dao.fetchUser(other.id) shouldBe other
        }

        test("identities belong to one issuer and are removed with their user") {
            val user = dao.insertUser(createUserObject(0), emptySet())
            dao.insertUser(createUserObject(1), emptySet())
            dao.insertIdentity(user.id, "https://idp", "subject")

            dao.fetchUserByIdentity("https://idp", "subject") shouldBe user
            dao.fetchUserByIdentity("https://other-idp", "subject").shouldBeNull()
            dao.hasIdentity(user.id).shouldBeTrue()

            dao.deleteUser(user.id) shouldBe DeleteUserResult.DELETED
            dao.fetchUserByIdentity("https://idp", "subject").shouldBeNull()
            dao.hasIdentity(user.id) shouldBe false
        }
    })

private fun session(
    id: String,
    user: User,
) = Session(
    id = SessionId(id),
    data = "{}",
    userId = user.id,
    publicId = "public-$id",
    createdAt = Clock.System.now(),
)
