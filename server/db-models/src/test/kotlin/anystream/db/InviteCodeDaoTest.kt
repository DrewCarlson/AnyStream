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

import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

class InviteCodeDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val userDao: UserDao by bindForTest({ UserDao(db) })
        val dao: InviteCodeDao by bindForTest({ InviteCodeDao(db) })

        test("create invite code") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()
            val inviteCode = dao
                .createInviteCode("secret", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()

            inviteCode.secret shouldBe "secret"
            inviteCode.permissions shouldBe Permission.all
            inviteCode.createdByUserId shouldBe user.id
        }

        test("fetch invite codes") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()
            val inviteCode1 = dao
                .createInviteCode("secret1", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()
            val inviteCode2 = dao
                .createInviteCode("secret2", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()

            val inviteCodes = dao.fetchInviteCodes()

            inviteCodes.shouldBe(listOf(inviteCode1, inviteCode2))
        }

        test("fetch invite codes when empty") {
            dao.fetchInviteCodes().shouldBeEmpty()
        }

        test("delete invite code") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()

            dao
                .createInviteCode("secret", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()

            dao
                .deleteInviteCode("secret", null)
                .shouldBeTrue()

            dao
                .fetchInviteCodes(user.id)
                .shouldBeEmpty()
        }

        test("delete invite code with user id") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()

            dao
                .createInviteCode("secret", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()

            dao
                .deleteInviteCode("secret", user.id)
                .shouldBeTrue()

            dao
                .fetchInviteCodes(user.id)
                .shouldBeEmpty()
        }

        test("delete invite code with incorrect user id") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()

            val inviteCode = dao
                .createInviteCode("secret", Permission.all, ContentAccess.All, user.id)
                .shouldNotBeNull()

            dao
                .deleteInviteCode("secret", UserId("00000000000000"))
                .shouldBeFalse()

            dao
                .fetchInviteCode("secret")
                .shouldNotBeNull()
                .shouldBeEqual(inviteCode)
        }

        test("an invite is used up by one user") {
            val creator = userDao.insertUser(createUserObject(0), emptySet())
            val invite = dao.createInviteCode("secret", setOf(Permission.ViewCollection), ContentAccess.All, creator.id).shouldNotBeNull()
            val invited = createUserObject(1)
            val late = createUserObject(2)

            userDao.insertInvitedUser(invited, invite) shouldBe invited
            userDao.insertInvitedUser(late, invite).shouldBeNull()

            userDao.fetchPermissions(invited.id) shouldBe setOf(Permission.ViewCollection)
            userDao.fetchUser(late.id).shouldBeNull()
        }

        test("a deleted user leaves the list of an invite, but its place stays taken") {
            val creator = userDao.insertUser(createUserObject(0), emptySet())
            val invite = dao
                .createInviteCode("secret", setOf(Permission.ViewCollection), ContentAccess.All, creator.id, name = "Family", maxUses = 2)
                .shouldNotBeNull()
            val users = List(3) { createUserObject(it + 1) }

            userDao.insertInvitedUser(users[0], invite) shouldBe users[0]
            // The username is taken.
            userDao.insertInvitedUser(users[0].copy(id = UserId("other")), invite).shouldBeNull()
            dao.fetchInviteCode("secret").shouldNotBeNull().useCount shouldBe 1
            userDao.deleteUser(users[0].id) shouldBe DeleteUserResult.DELETED
            userDao.insertInvitedUser(users[1], invite) shouldBe users[1]
            userDao.insertInvitedUser(users[2], invite).shouldBeNull()

            dao.fetchUses().getValue("secret").map { it.first.id } shouldBe listOf(users[1].id)
            dao.fetchInviteCodes().shouldBeEmpty()
            dao.fetchInviteCodes(includesPast = true).single().useCount shouldBe 2
        }

        test("only an invite that somebody used is kept when it ends") {
            val creator = userDao.insertUser(createUserObject(0), emptySet())
            val used = dao
                .createInviteCode("used", emptySet(), ContentAccess.All, creator.id, maxUses = null)
                .shouldNotBeNull()
            dao.createInviteCode("unused", emptySet(), ContentAccess.All, creator.id, maxUses = null).shouldNotBeNull()
            userDao.insertInvitedUser(createUserObject(1), used).shouldNotBeNull()

            dao.endInviteCode("used", UserId("other")).shouldBeFalse()
            dao.endInviteCode("used", creator.id).shouldBeTrue()
            dao.endInviteCode("unused", null).shouldBeTrue()
            dao.endInviteCode("unknown", null).shouldBeFalse()

            val ended = dao.fetchInviteCodes(includesPast = true).single()
            ended.endedAt.shouldNotBeNull()
            dao.endInviteCode("used", null).shouldBeTrue()
            dao.fetchInviteCode("used") shouldBe ended
            userDao.insertInvitedUser(createUserObject(2), used).shouldBeNull()
        }

        test("an invite that expired meanwhile creates no user") {
            val creator = userDao.insertUser(createUserObject(0), emptySet())
            val invite = dao
                .createInviteCode("secret", emptySet(), ContentAccess.All, creator.id, Clock.System.now() - 1.seconds, maxUses = null)
                .shouldNotBeNull()

            userDao.insertInvitedUser(createUserObject(1), invite).shouldBeNull()
        }

        test("user delete triggers invite code delete") {
            val user = userDao
                .insertUser(createUserObject(), emptySet())
                .shouldNotBeNull()

            repeat(3) { i ->
                dao
                    .createInviteCode("secret-$i", Permission.all, ContentAccess.All, user.id)
                    .shouldNotBeNull()
            }

            userDao.deleteUser(user.id) shouldBe DeleteUserResult.DELETED

            dao
                .fetchInviteCodes(user.id)
                .shouldBeEmpty()
        }
    })
