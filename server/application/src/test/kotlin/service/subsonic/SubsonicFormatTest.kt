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
package anystream.service.subsonic

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SubsonicFormatTest :
    FunSpec({
        val line = subsonicObject("start" to 1000L, "value" to "Rock & Roll")
        val content = subsonicObject(
            "lyrics" to subsonicObject("synced" to true, "title" to "\"A\" <B>", "missing" to null, "line" to listOf(line, line)),
            "versions" to listOf(1, 2),
        )

        test("XML has attributes for texts and elements for the rest") {
            val xml = subsonicResponse(content).toSubsonicXml()
            xml shouldStartWith "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            xml shouldContain "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"ok\" version=\"1.16.1\""
            val element = "<line start=\"1000\">Rock &amp; Roll</line>"
            xml shouldContain "<lyrics synced=\"true\" title=\"&quot;A&quot; &lt;B&gt;\">$element$element</lyrics>"
            xml shouldEndWith "<versions>1</versions><versions>2</versions></subsonic-response>"
        }

        test("JSON has the same content") {
            val response = Json
                .parseToJsonElement(subsonicResponse(content).toSubsonicJson())
                .jsonObject
                .getValue("subsonic-response")
                .jsonObject
            response.getValue("status").jsonPrimitive.content shouldBe "ok"
            response["lyrics"] shouldBe content["lyrics"]
        }

        test("a password can be encoded") {
            decodePassword("ask_1") shouldBe "ask_1"
            decodePassword("enc:61736b5f31") shouldBe "ask_1"
            decodePassword("enc:nonsense").shouldBeNull()
        }
    })
