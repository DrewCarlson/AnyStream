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
import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.ApiKeyDao
import anystream.db.DeleteUserResult
import anystream.db.HouseholdDao
import anystream.db.InviteCodeDao
import anystream.db.SessionsDao
import anystream.db.TwoStepDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UpdateUserBody
import anystream.models.UpdateUserError
import anystream.models.User
import anystream.models.api.ChangeUserError
import anystream.models.api.CreateUserBody
import anystream.models.api.CreateUserResponse
import anystream.models.api.OidcLoginError
import anystream.util.SqlSessionStorage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jooq.DSLContext

private const val ADMINS = "anystream-admin"
private const val VIEWERS = "anystream-viewer"

class UserServiceOidcTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val dao by bindForTest({ UserDao(db) })
        val sessions by bindForTest({ SqlSessionStorage(SessionsDao(db), CoroutineScope(Dispatchers.Default)) })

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
                loginThrottle = LoginThrottle(),
                userAccessDao = UserAccessDao(db),
                userLimitsDao = UserLimitsDao(db),
                twoStepLogin = TwoStepLogin(TwoStepDao(db), dao, LoginThrottle()),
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

        test("the first login of a person in two browsers at once creates one user") {
            val results = coroutineScope {
                List(2) { async { service().loginWithOidc(identity("subject", "owner", ADMINS)) } }.awaitAll()
            }
            val logins = results.map { it.shouldBeInstanceOf<OidcLoginResult.Success>() }
            logins.map { it.login.user.id }.distinct().size shouldBe 1
            dao.countUsers() shouldBe 1
            dao.insertUserWithIdentity(createUserObject().copy(username = "owner"), emptySet(), "https://idp", "other") shouldBe null
            dao.fetchUserByIdentity("https://idp", "other") shouldBe null
        }

        test("a denied login tells why") {
            suspend fun errorOf(identity: OidcIdentity) =
                service().loginWithOidc(identity).shouldBeInstanceOf<OidcLoginResult.Denied>().error

            errorOf(identity("subject", "viewer", VIEWERS)) shouldBe OidcLoginError.ADMINISTRATOR_REQUIRED
            val owner = insertUser("owner", AuthSource.INTERNAL)
            errorOf(identity("subject", "viewer")) shouldBe OidcLoginError.NOT_ALLOWED
            errorOf(identity("subject", "owner", ADMINS)) shouldBe OidcLoginError.USERNAME_TAKEN
            errorOf(identity("subject", "abc", ADMINS)) shouldBe OidcLoginError.USERNAME_INVALID
            errorOf(identity("subject", null, ADMINS)) shouldBe OidcLoginError.USERNAME_INVALID

            val former = service()
                .loginWithOidc(identity("former", "former", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login.user
            service().changeDisabled(former.id, true, owner.id) shouldBe ManageUserResult.Changed
            errorOf(identity("former", "former", ADMINS)) shouldBe OidcLoginError.ACCOUNT_DISABLED
        }

        test("a password account is linked by username when enabled") {
            val owner = insertUser("owner", AuthSource.INTERNAL)
            insertUser("other", AuthSource.INTERNAL)

            val result = service(linkByUsername = true)
                .loginWithOidc(identity("owner-id", "Owner", VIEWERS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()

            result.login.user.id shouldBe owner.id
            result.login.permissions shouldBe setOf(Permission.ViewCollection)
            dao.fetchUser(owner.id).shouldNotBeNull().authSource shouldBe AuthSource.BOTH
            dao.fetchPermissions(owner.id) shouldBe setOf(Permission.Global)
        }

        test("a linked username cannot be claimed by another subject") {
            insertUser("other", AuthSource.INTERNAL)
            val service = service(linkByUsername = true)
            service.loginWithOidc(identity("first", "someone", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Success>()

            service.loginWithOidc(identity("second", "someone", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
        }

        test("a new user can have the username of most providers") {
            insertUser("other", AuthSource.INTERNAL)
            val name = "maximilian.mustermann@example.org"
            service()
                .loginWithOidc(identity("long", name, VIEWERS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login.user.username shouldBe name

            service().loginWithOidc(identity("longer", "a".repeat(65), VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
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
            second.login.user.id shouldBe first.login.user.id
            dao.countUsers() shouldBe 1
        }

        test("an OIDC account from before identities were stored is linked once") {
            val user = insertUser("legacy", AuthSource.OIDC)

            service()
                .loginWithOidc(identity("subject", "legacy", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login.user.id shouldBe user.id
            service().loginWithOidc(identity("other", "legacy", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
        }

        test("changed groups replace permissions and end existing sessions") {
            val service = service()
            val admin = service
                .loginWithOidc(identity("subject", "admin", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login
            val old = sessions.create(admin, null).shouldNotBeNull()

            service.loginWithOidc(identity("subject", "admin", ADMINS))
            sessions.find(old).shouldNotBeNull().permissions shouldBe admin.permissions

            val viewer = service
                .loginWithOidc(identity("subject", "admin", VIEWERS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login
            viewer.permissions shouldBe setOf(Permission.ViewCollection)
            dao.fetchPermissions(admin.user.id) shouldBe setOf(Permission.ViewCollection)
            sessions.find(old) shouldBe null
        }

        test("a user removed from all groups is denied and their sessions end") {
            val service = service()
            val admin = service
                .loginWithOidc(identity("subject", "admin", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login
            val old = sessions.create(admin, null).shouldNotBeNull()

            service.loginWithOidc(identity("subject", "admin")).shouldBeInstanceOf<OidcLoginResult.Denied>()

            dao.fetchPermissions(admin.user.id) shouldBe emptySet()
            sessions.find(old) shouldBe null
        }

        test("the key of a profile ends when the user who manages it is removed from all groups") {
            val service = service()
            insertUser("admin", AuthSource.INTERNAL)
            val viewer = setOf<Permission>(Permission.ViewCollection)

            suspend fun login(vararg groups: String) = service.loginWithOidc(identity("subject", "owner", *groups))
            val owner = login(VIEWERS).shouldBeInstanceOf<OidcLoginResult.Success>().login.user
            val profile = HouseholdDao(db)
                .insertProfile(
                    createUserObject(1).copy(passwordHash = null, authSource = AuthSource.MANAGED, householdId = owner.id),
                    ContentAccess.All,
                ).shouldNotBeNull()
            val keys = ApiKeys(ApiKeyDao(db), dao, CoroutineScope(Dispatchers.Default))
            val (key, _) = keys.create(UserSession(profile.id, viewer), "Script", isReadOnly = false, expiresAt = null)
            keys
                .authenticate(key)
                .shouldNotBeNull()
                .session.permissions shouldBe viewer

            login().shouldBeInstanceOf<OidcLoginResult.Denied>()

            keys.authenticate(key) shouldBe null
        }

        test("an administrator from before identities were stored loses everything when removed from all groups") {
            val service = service(linkByUsername = true)
            val user = insertUser("legacy", AuthSource.OIDC)
            val linked = insertUser("linked", AuthSource.BOTH, Permission.ViewCollection)
            val local = insertUser("local", AuthSource.INTERNAL)
            val linkedSession = sessions.create(UserLogin(linked, setOf(Permission.Global)), null).shouldNotBeNull()
            val session = sessions.create(UserLogin(user, setOf(Permission.Global)), null).shouldNotBeNull()
            service.createInviteCode(user.id, setOf(Permission.Global), ContentAccess.All).shouldNotBeNull()

            service.loginWithOidc(identity("legacy-id", "Legacy")).shouldBeInstanceOf<OidcLoginResult.Denied>()
            service.loginWithOidc(identity("linked-id", "linked")).shouldBeInstanceOf<OidcLoginResult.Denied>()
            service.loginWithOidc(identity("local-id", "local")).shouldBeInstanceOf<OidcLoginResult.Denied>()
            service.loginWithOidc(identity("nameless", null)).shouldBeInstanceOf<OidcLoginResult.Denied>()

            dao.fetchPermissions(user.id) shouldBe emptySet()
            sessions.find(session) shouldBe null
            sessions.find(linkedSession) shouldBe null
            service.getInvites(null) shouldBe emptyList()
            // Never used the provider.
            dao.fetchPermissions(local.id) shouldBe setOf(Permission.Global)
        }

        test("a linked viewer can sign in on two devices at the same time") {
            insertUser("linked", AuthSource.INTERNAL, Permission.ViewCollection)
            val service = service(linkByUsername = true)

            suspend fun login() =
                service.loginWithOidc(identity("subject", "linked", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Success>().login
            repeat(2) {
                val (first, second) = List(2) { login() }

                sessions.create(first, null).shouldNotBeNull()
                sessions.create(second, null).shouldNotBeNull()
            }
        }

        test("a former administrator can't come back with their invite") {
            val service = service()

            suspend fun login(group: String) = service.loginWithOidc(identity("subject", "admin", group))
            listOf(VIEWERS, "none").forEach { group ->
                val admin = login(ADMINS).shouldBeInstanceOf<OidcLoginResult.Success>().login
                val invite = service.createInviteCode(admin.user.id, setOf(Permission.Global), ContentAccess.All).shouldNotBeNull()
                login(ADMINS)
                service.getInvites(null).map { it.secret } shouldBe listOf(invite.secret)

                login(group)

                service.getInvites(null) shouldBe emptyList()
                service
                    .createUser(CreateUserBody("backdoor", "password", invite.secret))
                    .shouldBeInstanceOf<CreateUserResponse.Error>()
            }
        }

        test("a linked account is no administrator any more when the provider says so") {
            val user = insertUser("linked", AuthSource.INTERNAL, Permission.ViewCollection)
            val service = service(linkByUsername = true)

            suspend fun login(group: String) = service.loginWithOidc(identity("subject", "linked", group))
            listOf(VIEWERS, "none").forEach { group ->
                val viewer = sessions.create(login(VIEWERS).shouldBeInstanceOf<OidcLoginResult.Success>().login, null).shouldNotBeNull()
                val login = login(ADMINS).shouldBeInstanceOf<OidcLoginResult.Success>().login
                val admin = sessions.create(login, null).shouldNotBeNull()
                service.createInviteCode(user.id, setOf(Permission.Global), ContentAccess.All).shouldNotBeNull()
                dao.fetchCurrentPermissions(user.id) shouldBe setOf(Permission.ViewCollection, Permission.Global)

                login(group)

                dao.fetchCurrentPermissions(user.id) shouldBe setOf(Permission.ViewCollection)

                sessions.find(admin) shouldBe null
                sessions.create(login, null) shouldBe null
                service.getInvites(null) shouldBe emptyList()
                // What they can do with their password stays.
                sessions.find(viewer).shouldNotBeNull().permissions shouldBe setOf(Permission.ViewCollection)
                dao.fetchPermissions(user.id) shouldBe setOf(Permission.ViewCollection)
            }
        }

        test("a former administrator doesn't become one again by switching back from a profile") {
            val user = insertUser("linked", AuthSource.INTERNAL, Permission.ViewCollection)
            val service = service(linkByUsername = true)
            val login = service.loginWithOidc(identity("subject", "linked", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Success>().login
            val profile = HouseholdDao(db)
                .insertProfile(
                    createUserObject(1).copy(passwordHash = null, authSource = AuthSource.MANAGED, householdId = user.id),
                    ContentAccess.All,
                ).shouldNotBeNull()
            val viewer = setOf(Permission.ViewCollection)
            val switched = sessions.create(UserLogin(profile, viewer, ownerPermissions = login.permissions), null).shouldNotBeNull()
            val watching = sessions.create(UserLogin(profile, viewer, ownerPermissions = viewer), null).shouldNotBeNull()

            // The provider can't take over a profile, whatever name it sends.
            service.loginWithOidc(identity("other", profile.username)).shouldBeInstanceOf<OidcLoginResult.Denied>()
            sessions.find(switched).shouldNotBeNull()
            service.loginWithOidc(identity("subject", "linked", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Success>()

            sessions.find(switched) shouldBe null
            sessions.find(watching).shouldNotBeNull()
        }

        test("a linked account keeps the administrator permission it has in AnyStream") {
            val user = insertUser("linked", AuthSource.INTERNAL)
            val service = service(linkByUsername = true)
            val login = service
                .loginWithOidc(identity("subject", "linked", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login
            val session = sessions.create(login, null).shouldNotBeNull()
            service.createInviteCode(user.id, setOf(Permission.Global), ContentAccess.All).shouldNotBeNull()

            service.loginWithOidc(identity("subject", "linked")).shouldBeInstanceOf<OidcLoginResult.Denied>()

            sessions.find(session).shouldNotBeNull()
            service.getInvites(null).size shouldBe 1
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

        test("permissions chosen by an administrator replace the groups for both kinds of login") {
            val admin = insertUser("admin", AuthSource.INTERNAL)
            val owner = insertUser("owner", AuthSource.INTERNAL, Permission.ViewCollection)
            val service = service(linkByUsername = true)

            suspend fun permissions() =
                service
                    .loginWithOidc(identity("owner-id", "owner", ADMINS))
                    .shouldBeInstanceOf<OidcLoginResult.Success>()
                    .login.permissions
            permissions() shouldBe setOf(Permission.Global)

            suspend fun isManaged() = service.getManagedUsers().single { it.user.id == owner.id }.arePermissionsManaged
            isManaged() shouldBe false
            service.changePermissions(owner.id, setOf(Permission.ViewCollection), admin.id) shouldBe ManageUserResult.Changed
            isManaged() shouldBe true
            dao.fetchCurrentPermissions(owner.id) shouldBe setOf(Permission.ViewCollection)
            permissions() shouldBe setOf(Permission.ViewCollection)

            val chosen = setOf(Permission.ViewCollection, Permission.ManageCollection)
            service.changePermissions(owner.id, chosen, admin.id) shouldBe ManageUserResult.Changed

            permissions() shouldBe chosen
            dao.fetchPermissions(owner.id) shouldBe chosen
        }

        test("the provider decides about accounts without a password") {
            val admin = insertUser("admin", AuthSource.INTERNAL)
            val viewer = insertUser("viewer", AuthSource.OIDC, Permission.ViewCollection)
            val refused = ManageUserResult.Refused(ChangeUserError.Reason.MANAGED_BY_PROVIDER)

            service().changePermissions(viewer.id, setOf(Permission.Global), admin.id) shouldBe refused
            service().resetPassword(viewer.id, "new-password", admin.id) shouldBe refused
            dao.fetchUser(viewer.id) shouldBe viewer
        }

        test("a disabled user can't use the provider to get in") {
            val admin = insertUser("admin", AuthSource.INTERNAL)
            val linked = insertUser("linked", AuthSource.OIDC)
            insertUser("local", AuthSource.INTERNAL)
            val service = service(linkByUsername = true)
            val pending = service
                .loginWithOidc(identity("linked-id", "linked", ADMINS))
                .shouldBeInstanceOf<OidcLoginResult.Success>()
                .login

            dao.fetchUsers().filter { it.id != admin.id }.forEach {
                service.changeDisabled(it.id, true, admin.id) shouldBe ManageUserResult.Changed
            }

            sessions.create(pending, null) shouldBe null
            service.loginWithOidc(identity("linked-id", "linked", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
            service.loginWithOidc(identity("local-id", "local", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
            service.changeDisabled(linked.id, false, admin.id) shouldBe ManageUserResult.Changed
            sessions.create(pending, null) shouldBe null
            service.loginWithOidc(identity("linked-id", "linked", ADMINS)).shouldBeInstanceOf<OidcLoginResult.Success>()
        }

        test("the first user must be an admin") {
            service().loginWithOidc(identity("subject", "viewer", VIEWERS)).shouldBeInstanceOf<OidcLoginResult.Denied>()
            dao.countUsers() shouldBe 0
        }
    })
