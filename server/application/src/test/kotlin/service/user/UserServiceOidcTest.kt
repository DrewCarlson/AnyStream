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

import anystream.config.AnyStreamConfig
import anystream.data.UserSession
import anystream.db.DeleteUserResult
import anystream.db.InviteCodeDao
import anystream.db.SessionsDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.models.AuthSource
import anystream.models.Permission
import anystream.models.UpdateUserBody
import anystream.models.UpdateUserError
import anystream.models.User
import anystream.util.SqlSessionStorage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext

private const val ADMINS = "anystream-admin"
private const val VIEWERS = "anystream-viewer"

class UserServiceOidcTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val dao by bindForTest({ UserDao(db) })
        val sessions by bindForTest({ SqlSessionStorage(db, SessionsDao(db)) })

        fun service(linkByUsername: Boolean = false) =
            UserService(
                queries = dao,
                inviteCodeDao = InviteCodeDao(db),
                config = AnyStreamConfig(
                    oidc = AnyStreamConfig.Oidc(
                        enable = true,
                        provider = AnyStreamConfig.Oidc.Provider(
                            name = "idp",
                            endpoint = "https://idp",
                            clientId = "id",
                            clientSecret = "secret",
                            linkByUsername = linkByUsername,
                        ),
                    ),
                ),
                sessionStorage = sessions,
            )

        fun identity(
            subject: String,
            username: String?,
            vararg groups: String,
        ) = OidcIdentity("https://idp", subject, username, groups.toList())

        suspend fun insertUser(
            name: String,
            source: AuthSource,
            permission: Permission = Permission.Global,
        ): User = dao.insertUser(createUserObject().copy(username = name, authSource = source), setOf(permission))

        test("a password account is not taken over by a matching username") {
            val owner = insertUser("owner", AuthSource.INTERNAL)
            insertUser("other", AuthSource.INTERNAL)

            service().loginWithOidc(identity("attacker", "owner", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Denied>()

            dao.fetchUser(owner.id) shouldBe owner
            dao.hasIdentity(owner.id) shouldBe false
        }

        test("a password account is linked by username when enabled") {
            val owner = insertUser("owner", AuthSource.INTERNAL)
            insertUser("other", AuthSource.INTERNAL)

            val result = service(linkByUsername = true)
                .loginWithOidc(identity("owner-id", "Owner", VIEWERS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()

            result.session.userId shouldBe owner.id
            result.session.permissions shouldBe setOf(Permission.ViewCollection)
            dao.fetchUser(owner.id).shouldNotBeNull().authSource shouldBe AuthSource.BOTH
            dao.fetchPermissions(owner.id) shouldBe setOf(Permission.Global)
        }

        test("a linked username cannot be claimed by another subject") {
            insertUser("other", AuthSource.INTERNAL)
            val service = service(linkByUsername = true)
            service.loginWithOidc(identity("first", "someone", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Success>()

            service.loginWithOidc(identity("second", "someone", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
        }

        test("a returning user is recognized after changing their username") {
            val service = service()
            val first = service
                .loginWithOidc(identity("subject", "before", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
            val second = service
                .loginWithOidc(identity("subject", "after", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()

            first.isNewUser shouldBe true
            second.isNewUser shouldBe false
            second.session.userId shouldBe first.session.userId
            dao.countUsers() shouldBe 1
        }

        test("an OIDC account from before identities were stored is linked once") {
            val user = insertUser("legacy", AuthSource.OIDC)

            service()
                .loginWithOidc(identity("subject", "legacy", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .session.userId shouldBe user.id
            service().loginWithOidc(identity("other", "legacy", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
        }

        test("changed groups replace permissions and end existing sessions") {
            val service = service()
            val admin = service
                .loginWithOidc(identity("subject", "admin", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .session
            val old = sessions.newId()
            sessions.write(old, SqlSessionStorage.Serializer.serialize(admin))

            service.loginWithOidc(identity("subject", "admin", ADMINS))
            sessions.readSession(old) shouldBe admin

            val viewer = service
                .loginWithOidc(identity("subject", "admin", VIEWERS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .session
            viewer.permissions shouldBe setOf(Permission.ViewCollection)
            dao.fetchPermissions(admin.userId) shouldBe setOf(Permission.ViewCollection)
            shouldThrow<NoSuchElementException> { sessions.readSession(old) }
        }

        test("a user removed from all groups is denied and their sessions end") {
            val service = service()
            val admin: UserSession = service
                .loginWithOidc(identity("subject", "admin", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .session
            val old = sessions.newId()
            sessions.write(old, SqlSessionStorage.Serializer.serialize(admin))

            service.loginWithOidc(identity("subject", "admin")).shouldBeInstanceOf<OidcLoginResult.Denied>()

            dao.fetchPermissions(admin.userId) shouldBe emptySet()
            shouldThrow<NoSuchElementException> { sessions.readSession(old) }
        }

        test("an account without a password refuses a new one") {
            val user = insertUser("viewer", AuthSource.OIDC)

            service()
                .updateUser(user.id, UpdateUserBody("Name", "new-password", "password"), null)
                .shouldBeInstanceOf<UpdateUserResult.Refused>()
                .error.passwordError shouldBe UpdateUserError.PasswordError.NO_PASSWORD

            dao.fetchUser(user.id) shouldBe user
        }

        test("an administrator who uses OIDC can manage the server") {
            val admin = insertUser("admin", AuthSource.INTERNAL)
            insertUser("other", AuthSource.OIDC)

            service().deleteUser(admin.id) shouldBe DeleteUserResult.DELETED
        }

        test("the first user must be an admin") {
            service().loginWithOidc(identity("subject", "viewer", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
            dao.countUsers() shouldBe 0
        }
    })
