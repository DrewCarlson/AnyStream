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
package anystream.library.workers

import anystream.media.file.ReleaseName
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderMatch
import anystream.models.MediaKind
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TitleFitTest :
    FunSpec({
        fun fit(
            name: String,
            nameYear: Int?,
            title: String,
            year: Int?,
            vararg otherTitles: String,
        ) = listOf(ReleaseName(name, nameYear)).fitOf(title, year, otherTitles.toList())

        test("a file can have the name of a title in another country") {
            fit("47 Samurai", 1962, "Chûshingura", 1962) shouldBe TitleFit.UNCERTAIN
            fit("47 Samurai", 1962, "Chûshingura", 1962, "47 Ronin", "47 Samurai") shouldBe TitleFit.SAME
            fit("47 Samurai", 1962, "Chûshingura", 1980, "47 Samurai") shouldBe TitleFit.UNCERTAIN
            // Part of another name says little.
            fit("47", 1962, "Chûshingura", 1962, "47 Samurai") shouldBe TitleFit.UNCERTAIN
        }

        test("spelling differences don't matter") {
            fit("Chushingura", 1962, "Chûshingura", 1962) shouldBe TitleFit.SAME
            fit("Amelie", 2001, "Amélie", 2001) shouldBe TitleFit.SAME
            fit("Fast and Furious", 2009, "Fast & Furious", 2009) shouldBe TitleFit.SAME
            fit("Angels Demons", 2009, "Angels & Demons", 2009) shouldBe TitleFit.SAME
            fit("Andor", 2022, "Or", 2022) shouldBe TitleFit.PARTIAL
            fit("Alien 3", 1992, "Alien³", 1992) shouldBe TitleFit.SAME
            fit("Rocky II", 1979, "Rocky 2", 1979) shouldBe TitleFit.SAME
            fit("Legends of Tomorrow", null, "DC's Legends of Tomorrow", 2016) shouldBe TitleFit.SAME
            fit("Shameless (US)", null, "Shameless", 2011) shouldBe TitleFit.PARTIAL
            fit("Shameless (US)", null, "Shameless (UK)", 2004) shouldBe TitleFit.UNCERTAIN
            fit("THE LAST OF US", 2023, "The Last of Us", 2023) shouldBe TitleFit.SAME
        }

        test("a movie isn't its sequel") {
            fit("Mission Impossible 2", null, "Mission: Impossible II", 2000) shouldBe TitleFit.SAME
            fit("Mission Impossible", null, "Mission: Impossible II", 2000) shouldBe TitleFit.UNCERTAIN
            fit("Mission Impossible 2", null, "Mission: Impossible", 1996) shouldBe TitleFit.UNCERTAIN
            fit("Blade Runner", null, "Blade Runner 2049", 2017) shouldBe TitleFit.UNCERTAIN
        }

        test("a title that only contains the name says little without a year") {
            fit("Alien 3", 1992, "Alien 3 Making Of", null) shouldBe TitleFit.UNCERTAIN
            fit("Bleach Hell Verse", 2010, "Bleach the Movie: Hell Verse", 2010) shouldBe TitleFit.PARTIAL
            fit("Bleach Hell Verse", 2010, "Bleach the Movie: Fade to Black", 2010) shouldBe TitleFit.UNCERTAIN
        }

        test("the only title of a name can have another year, and the one of a country has to be the only one") {
            fun fit(
                name: String,
                nameYear: Int?,
                title: String,
                year: Int?,
                isOnlyOfName: Boolean,
                isConfirmed: Boolean = false,
            ) = listOf(ReleaseName(name, nameYear)).fitOf(
                ProviderMatch(
                    providerId = ProviderId("wire"),
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    mediaKind = MediaKind.TV,
                    title = title,
                    year = year,
                    isOnlyOfName = isOnlyOfName,
                    isConfirmed = isConfirmed,
                ),
            )
            fit("Dark", 2020, "Dark", 2017, isOnlyOfName = true) shouldBe TitleFit.SAME
            fit("Dark", 2020, "Dark", 2017, isOnlyOfName = false) shouldBe TitleFit.UNCERTAIN
            fit("Dark", 2020, "Dark", 1987, isOnlyOfName = true) shouldBe TitleFit.UNCERTAIN
            fit("Ghosts (US)", null, "Ghosts", 2021, isOnlyOfName = true) shouldBe TitleFit.SAME
            fit("Ghosts (US)", null, "Ghosts", 2021, isOnlyOfName = false) shouldBe TitleFit.UNCERTAIN
            fit("Ghosts (US)", null, "Ghosts", 2021, isOnlyOfName = false, isConfirmed = true) shouldBe TitleFit.SAME
        }

        test("a movie of another time with only a similar name is worse than none") {
            fun isUnrelated(
                name: String,
                nameYear: Int?,
                title: String,
                year: Int?,
            ) = listOf(ReleaseName(name, nameYear)).areUnrelated(
                ProviderMatch(ProviderId("wire"), RemoteId.parseOrThrow("wire:movie:1"), MediaKind.MOVIE, title, year),
            )
            isUnrelated("Alien 3", 1992, "The Alien Hand 3", 2024) shouldBe true
            isUnrelated("Alien 3", null, "The Alien Hand 3", 2024) shouldBe false
            isUnrelated("Alien 3", 1992, "Alien\u00B3", 1992) shouldBe false
            isUnrelated("Shortcut to Happiness", 2003, "Shortcut to Happiness", 2007) shouldBe false
        }
    })
