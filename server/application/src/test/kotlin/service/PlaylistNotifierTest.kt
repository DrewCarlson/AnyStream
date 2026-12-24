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
package anystream.service

import anystream.db.PlaylistDao
import anystream.db.PlaylistShareDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.NotificationBus
import anystream.models.UserId
import anystream.models.api.Notification
import anystream.models.api.PlaylistRight
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class PlaylistNotifierTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        test("everybody who sees a playlist before or after a change is told") {
            val owner = library.addUser("owner")
            val friend = library.addUser("friend")
            library.addUser("stranger")
            val shares = PlaylistShareDao(db)
            val bus = NotificationBus()
            val notifier = PlaylistNotifier(shares, bus)
            val id = PlaylistDao(db).create(owner, "Weekend").id

            coroutineScope {
                val told = mutableListOf<UserId>()
                val listener = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                    bus.events.collect { told += (it as Notification.PlaylistChanged).userId }
                }

                suspend fun toldAfter(change: suspend () -> Boolean): List<UserId> {
                    told.clear()
                    notifier.announce(id, change)
                    return told.toList()
                }
                toldAfter { shares.invite(owner, id, "friend", PlaylistRight.VIEW) } shouldContainExactlyInAnyOrder listOf(owner, friend)
                toldAfter { false } shouldContainExactlyInAnyOrder emptyList()
                toldAfter { shares.remove(owner, id, friend) } shouldContainExactlyInAnyOrder listOf(owner, friend)
                toldAfter { PlaylistDao(db).rename(owner, id, "Later") } shouldContainExactlyInAnyOrder listOf(owner)
                listener.cancel()
            }
        }
    })
