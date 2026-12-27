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
package anystream.acquisition.importing

import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.shouldBe

private const val VIDEO = "Quiet.River.2024/Quiet.River.2024.mkv"

class SubtitleNamesTest :
    FunSpec({
        test("others in the same language get a number") {
            numberSubtitleSuffix(".en", 2) shouldBe ".en-2"
            numberSubtitleSuffix(".pt-BR.forced", 3) shouldBe ".pt-BR-3.forced"
            numberSubtitleSuffix("", 2) shouldBe ".2"
        }

        withData(
            nameFn = { (path, suffix) -> "$path is '$suffix'" },
            "Quiet.River.2024/Quiet.River.2024.srt" to "",
            "Quiet.River.2024/Quiet.River.2024.en.srt" to ".en",
            "Quiet.River.2024/quiet.river.2024.ENG.srt" to ".en",
            "Quiet.River.2024/Quiet.River.2024.eng.forced.srt" to ".en.forced",
            "Quiet.River.2024/Quiet.River.2024.forced.eng.srt" to ".en.forced",
            "Quiet.River.2024/Quiet.River.2024.en.hi.srt" to ".en.sdh",
            "Quiet.River.2024/Quiet.River.2024.en.SDH.srt" to ".en.sdh",
            "Quiet.River.2024/Quiet.River.2024.hi.srt" to ".hi",
            "Quiet.River.2024/Quiet.River.2024.pt-BR.srt" to ".pt-BR",
            "Quiet.River.2024/Subs/2_English.srt" to ".en",
            "Quiet.River.2024\\Subs\\3_German.srt" to ".de",
            "Quiet.River.2024/Subs/14.srt" to "",
        ) { (path, suffix) ->
            findSubtitleSuffix(path, VIDEO) shouldBe suffix
        }
    })
