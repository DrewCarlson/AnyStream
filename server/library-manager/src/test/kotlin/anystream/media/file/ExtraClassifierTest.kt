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
package anystream.media.file

import anystream.models.ExtraType
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path

class ExtraClassifierTest :
    FunSpec({
        val root = Path("/media")

        fun classify(
            path: String,
            kind: MediaKind,
        ) = ExtraClassifier.classify(root.resolve(path), root, kind)

        context("movie extras") {
            withData(
                nameFn = { (path, type) -> "$path is ${type ?: "a movie"}" },
                "Dune (2021)/Trailers/Main.mkv" to ExtraType.TRAILER,
                "Dune (2021)/Behind The Scenes/Making of.mkv" to ExtraType.BEHIND_THE_SCENES,
                "Dune (2021)/behindthescenes/Making of.mkv" to ExtraType.BEHIND_THE_SCENES,
                "Dune (2021)/Deleted Scenes/One.mkv" to ExtraType.DELETED_SCENE,
                "Dune (2021)/Featurettes/Sand.mkv" to ExtraType.FEATURETTE,
                "Dune (2021)/Interviews/Cast.mkv" to ExtraType.INTERVIEW,
                "Dune (2021)/Scenes/Opening.mkv" to ExtraType.SCENE,
                "Dune (2021)/Shorts/Prologue (2020).mkv" to ExtraType.SHORT,
                "Dune (2021)/Other/Menu.mkv" to ExtraType.OTHER,
                "Dune (2021)/Extras/Menu.mkv" to ExtraType.OTHER,
                "Dune (2021)/Extras/Trailers/Main.mkv" to ExtraType.TRAILER,
                "Dune (2021)/Extras/Disc 2/Menu.mkv" to ExtraType.OTHER,
                "Dune (2021)/Sample/dune-grp.mkv" to ExtraType.SAMPLE,
                "Dune/Extras/Dune.2021.Making.Of.1080p.mkv" to ExtraType.OTHER,
                "Dune (2021)/Dune (2021)-trailer.mkv" to ExtraType.TRAILER,
                "Dune (2021)/Dune (2021)-Trailer2.mkv" to ExtraType.TRAILER,
                "Dune (2021)/Dune (2021).trailer.mkv" to ExtraType.TRAILER,
                "Dune (2021)/Sand-featurette.mkv" to ExtraType.FEATURETTE,
                "Dune (2021)/Sand-behindthescenes.mkv" to ExtraType.BEHIND_THE_SCENES,
                "Dune (2021)/Sand-deleted.mkv" to ExtraType.DELETED_SCENE,
                "Dune (2021)/Sand-interview.mkv" to ExtraType.INTERVIEW,
                "Dune (2021)/Sand-scene.mkv" to ExtraType.SCENE,
                "Dune (2021)/Sand-short.mkv" to ExtraType.SHORT,
                "Dune (2021)/Sand-other.mkv" to ExtraType.OTHER,
                "Dune (2021)/trailer.mkv" to ExtraType.TRAILER,
                "Dune (2021)/dune.2021.sample.mkv" to ExtraType.SAMPLE,
                "Dune (2021)-trailer.mkv" to ExtraType.TRAILER,
                "Dune (2021).mkv" to null,
                "Dune (2021)/Dune (2021).mkv" to null,
                "Trailer.mkv" to null,
                "Trailer Park Boys (2006).mkv" to null,
                "Free Sample (2012).mkv" to null,
                "The Interview (2014)/The Interview (2014).mkv" to null,
                "The Interview (2014)/The-Interview.mkv" to null,
                "The Big Short (2015)/The Big Short.mkv" to null,
                "The.Big.Short.2015.1080p.mkv" to null,
                "Shorts/Bao.mkv" to null,
                "Extras/Dune (2021)/Dune (2021).mkv" to null,
                "Animation/Shorts/Bao (2018).mkv" to null,
                "Animation/Shorts/Bao (2018)/Bao.mkv" to null,
            ) { (path, type) -> classify(path, MediaKind.MOVIE) shouldBe FileLabels(extraType = type?.name) }
        }

        context("show extras") {
            withData(
                nameFn = { (path, type) -> "$path is ${type ?: "an episode"}" },
                "Dark/Extras/Making of.mkv" to ExtraType.OTHER,
                "Dark/Season 1/Extras/Making of.mkv" to ExtraType.OTHER,
                "Dark/Extras/Season 1/Making of.mkv" to ExtraType.OTHER,
                "Dark/Extras/02.mkv" to ExtraType.OTHER,
                "Dark/Trailers/Season 1.mkv" to ExtraType.TRAILER,
                "Dark/Season 1/Dark S01E01-trailer.mkv" to ExtraType.TRAILER,
                "Dark/Season 1/Dark S01E01 - Secrets-trailer.mkv" to ExtraType.TRAILER,
                "Dark/Season 1/Dark - S01E01 - Past and Present-interview.mkv" to ExtraType.INTERVIEW,
                "Dark/Season 1/Dark.S01E01.Secrets.1080p.WEB.x264-GRP-sample.mkv" to ExtraType.SAMPLE,
                "Dark/Season 1/dark.s01e01.sample.mkv" to ExtraType.SAMPLE,
                "Dark/Season 1/Sand-featurette.mkv" to ExtraType.FEATURETTE,
                "Dark/Season 1/dark-s01e03-the-interview.mkv" to null,
                "Dark/Season 1/dark-s01e03-the-trailer.mkv" to null,
                "Dark/Season 1/Dark.S02E05.The.Sample.mkv" to null,
                "Dark/Season 1/Dark S01E01.mkv" to null,
                "Dark/Season 1/Extras/S00E01.mkv" to null,
                "Dark/Extras/Dark S01E02.mkv" to null,
                "Extras/S01E01.mkv" to null,
                "Extras/Season 1/02.mkv" to null,
                "Extras/Pilot.mkv" to null,
                "Comedy/Extras/Season 1/S01E02.mkv" to null,
                "Comedy/Extras/Season 1/02.mkv" to null,
                "Comedy/Extras/Extras - S01E01.mkv" to null,
            ) { (path, type) -> classify(path, MediaKind.TV) shouldBe FileLabels(extraType = type?.name) }
        }

        context("editions") {
            withData(
                nameFn = { (path, edition) -> "$path is ${edition ?: "no edition"}" },
                "Blade Runner (1982) {edition-Final Cut}.mkv" to "Final Cut",
                "Blade Runner (1982) {edition-final cut}/Blade Runner (1982).mkv" to "Final Cut",
                "Blade Runner (1982) {edition-US Version}.mkv" to "US Version",
                "Blade Runner (1982) Final Cut.mkv" to "Final Cut",
                "Blade Runner (1982) - Director's Cut 2160p.mkv" to "Director's Cut",
                "Blade Runner (1982) [Directors Cut] [1080p].mkv" to "Director's Cut",
                "Blade.Runner.1982.Theatrical.1080p.BluRay.x264-GRP.mkv" to "Theatrical Cut",
                "Aliens.1986.SPECIAL.EDITION.1080p.mkv" to "Special Edition",
                "Gladiator.2000.EXTENDED.1080p.mkv" to "Extended Cut",
                "Alien (1979) - 40th Anniversary Edition.mkv" to "Anniversary Edition",
                "Alien (1979) Extended Director’s Cut.mkv" to "Director's Cut · Extended Cut",
                "The Final Cut (2004).mkv" to null,
                "The.Final.Cut.2004.1080p.mkv" to null,
                "The Final Cut.mkv" to null,
                "Uncut Gems (2019)/Uncut Gems (2019).mkv" to null,
                "Uncut.Gems.2019.1080p.mkv" to null,
                "Extended Family (2023) 1080p.mkv" to null,
                "Blade Runner (1982) Final Cut/Blade Runner (1982).mkv" to null,
            ) { (path, edition) -> classify(path, MediaKind.MOVIE).edition shouldBe edition }
        }

        context("version labels") {
            withData(
                nameFn = { (path, label) -> "$path is ${label ?: "nothing special"}" },
                "Dune (2021) - Open Matte.mkv" to "Open Matte",
                "Dune (2021) [1080p] - Open Matte 1080p.mkv" to "Open Matte",
                "Dune (2021) - 1080p.mkv" to null,
                "Dune (2021) - 4K HDR.mkv" to null,
                "Dune (2021) - Extended.mkv" to null,
                "Dune - Part One (2021).mkv" to null,
                "Dune.2021.1080p.BluRay.x264-GRP.mkv" to null,
            ) { (path, label) -> classify(path, MediaKind.MOVIE).versionLabel shouldBe label }
        }

        test("episodes only have a tagged edition") {
            classify("Dark/Season 1/Dark S01E01 - Final Cut.mkv", MediaKind.TV) shouldBe FileLabels()
            classify("Dark/Season 1/Dark S01E01 {edition-Extended}.mkv", MediaKind.TV) shouldBe FileLabels(edition = "Extended Cut")
        }

        listOf(
            "Show/Show - Opening Theme.mkv",
            "Show/Show - End Theme {C_P}.avi",
            "Show/Season 1/Show - NCOP1.mkv",
            "Show/Season 1/[Group] Show - NCED [1080p].mkv",
            "Show/Show - Creditless Opening.mkv",
        ).forEach { path ->
            test("$path is an extra") { classify(path, MediaKind.TV) shouldBe FileLabels(extraType = "OTHER") }
        }

        listOf(
            "Show/Season 1/Show - S01E02 - The Opening Theme.mkv",
            "Show/Season 1/Show - 1x04 - Theme Song.mkv",
            "Show/Season 0/Show - S00E03 - NCOP.mkv",
            "Show/Show - Finale.mkv",
        ).forEach { path ->
            test("$path is no extra") { classify(path, MediaKind.TV) shouldBe FileLabels() }
        }

        test("other libraries have none") {
            classify("Artist/Extras/Song.mp3", MediaKind.MUSIC) shouldBe FileLabels()
        }
    })
