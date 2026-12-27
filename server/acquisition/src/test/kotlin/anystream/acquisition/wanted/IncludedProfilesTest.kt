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
package anystream.acquisition.wanted

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.db.QualityProfileDao
import anystream.db.bindTestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class IncludedProfilesTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun profile(name: String): QualityProfile = QualityProfileDao(db).findAll().first { it.name == name }.toProfile()

        val web1080 = Quality(Resolution.P1080, ReleaseSource.WEB_DL)
        val web720 = Quality(Resolution.P720, ReleaseSource.WEB_RIP)
        val web2160 = Quality(Resolution.P2160, ReleaseSource.WEB_DL)
        val remux = Quality(Resolution.P1080, ReleaseSource.BLURAY, QualityModifier.REMUX)
        val dvd = Quality(source = ReleaseSource.DVD)

        test("the default accepts 1080p and 720p") {
            val profile = profile("1080p")
            profile.targetTier shouldBe profile.tierOf(web1080)
            profile.tierOf(web1080) shouldBe 0
            profile.tierOf(web1080.copy(source = ReleaseSource.BLURAY)) shouldBe 0
            profile.tierOf(web720) shouldBe 2
            listOf(web2160, remux, dvd, Quality(Resolution.P1080)).map(profile::tierOf) shouldBe listOf(null, null, null, null)
            profile.audioLanguage shouldBe AudioLanguage.Original
        }

        test("4K takes 1080p until there is something better") {
            val profile = profile("4K")
            profile.tierOf(web2160) shouldBe profile.targetTier
            profile.tierOf(web1080) shouldBe 2
            profile.tierOf(web720) shouldBe null
        }

        test("any accepts everything but recordings from a cinema") {
            val profile = profile("Any")
            listOf(web2160, web1080, remux, web720, dvd).all { profile.tierOf(it) != null } shouldBe true
            profile.tierOf(Quality(Resolution.P1080, ReleaseSource.CAM)) shouldBe null
            profile.targetTier shouldBe null
        }

        test("profiles are stored as they are read") {
            QualityProfileDao(db).findAll().map { it.toProfile() }.forEach { it.toRow().toProfile() shouldBe it }
        }
    })
