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
package anystream.util

import anystream.data.UserLogin
import anystream.db.SessionsDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class SqlSessionStorageTest :
    FunSpec({
        val db by bindTestDatabase()
        val storage by bindForTest({ SqlSessionStorage(SessionsDao(db), CoroutineScope(Dispatchers.Default)) })

        test("a login is told once for every device of a user") {
            val users = List(2) { UserDao(db).insertUser(createUserObject(it), emptySet()) }
            val phone = ClientDevice("Phone", "Android")
            val browser = ClientDevice("Firefox on Linux", "Web")
            val signIns = Channel<SignIn>(Channel.UNLIMITED)
            val reader = launch(start = CoroutineStart.UNDISPATCHED) { storage.newDevices.collect(signIns::send) }

            listOf(0 to phone, 0 to phone, 0 to browser, 1 to phone, 1 to null).forEach { (user, device) ->
                storage.create(UserLogin(users[user], emptySet()), device).shouldNotBeNull()
            }

            withTimeout(5.seconds) { List(4) { signIns.receive() } } shouldBe listOf(
                SignIn(users[0].id, "Phone", "Android"),
                SignIn(users[0].id, "Firefox on Linux", "Web"),
                SignIn(users[1].id, "Phone", "Android"),
                SignIn(users[1].id, null, null),
            )
            signIns.tryReceive().isSuccess shouldBe false
            reader.cancel()
        }
    })
