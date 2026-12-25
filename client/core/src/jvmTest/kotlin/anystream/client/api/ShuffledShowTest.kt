/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client.api

import anystream.models.MetadataId
import anystream.models.UserListId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class ShuffledShowTest :
    FunSpec({
        test("the id of the list leads back to the show and its order") {
            listOf(ShuffledShow(MetadataId("a-1"), 0), ShuffledShow(MetadataId("64f1"), Int.MAX_VALUE), ShuffledShow(MetadataId("b")))
                .forEach { ShuffledShow.parse(it.listId) shouldBe it }
        }

        test("playlists of users are something else") {
            listOf("64f1", "", "shuffle-", "shuffle-1-", "shuffle-x-a", "shuffle-9999999999-a").forEach {
                ShuffledShow.parse(UserListId(it)).shouldBeNull()
            }
        }
    })
