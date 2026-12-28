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
package anystream.service.imports.programs

import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.MonitoringChoices
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.tables.references.BLOCKED_RELEASE
import anystream.db.util.awaitInto
import anystream.json
import anystream.models.BlockedReleaseRow
import anystream.models.ColonStyle
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MonitoringRule
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseProviderId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreviewGroup
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain

internal fun ProgramImportRun.countOf(kind: ImportRecordKind): Int = counts.find { it.kind == kind }?.count ?: 0

/** The seasons and numbers of what is monitored in the end. */
internal suspend fun ImportServer.monitoredOf(tmdbId: Int): Set<Pair<Int, Int>> {
    val showId = addedShow(tmdbId)
    val title = wanted.find(showId).shouldNotBeNull().title
    val stored = choices.find(showId)
    val all = MonitoringChoices(
        rule = title.rule,
        ruleSetAt = title.ruleSetAt,
        order = null,
        seasons = stored.seasons,
        episodes = stored.episodes.associate { it.episodeId to it.isMonitored },
    )
    return db
        .findEpisodes(listOf(showId))
        .filter { EpisodeMonitoring.decide(EpisodeOfShow(it.id, it.season, it.airsAt), all).isMonitored }
        .mapTo(mutableSetOf()) { it.season.shouldNotBeNull() to it.number.shouldNotBeNull() }
}

/** By their keys, without the id of the show. */
internal suspend fun ImportServer.fileRecordsOf(tvdbId: Int): Map<String, FileRecord> =
    sources
        .findRecords(sources.findAll().single { it.program == ImportProgram.SONARR }.id)
        .filter { it.kind == ImportRecordKind.FILE && it.remoteKey.startsWith("$tvdbId:") }
        .associate { it.remoteKey.substringAfter(':') to it.read<FileRecord>().shouldNotBeNull() }

private fun MediaLinkReleaseRow.name(): ReleaseName = json.decodeFromString(release.shouldNotBeNull())

class ShowImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun server(block: suspend ImportServer.() -> Unit) = ImportServer(db, fs).use { it.prepare().block() }

        test("a show is taken over with its profile, folder, episodes and files") {
            server {
                val episodes = season(1, 3) + season(2, 2)
                val id = addShow(1, episodes)
                val first = addEpisodeFile("/media/shows/Harbor/Season 1/a.mkv", id, addedEpisode(1, 1, 1))
                val second = addEpisodeFile("/media/shows/Harbor/Season 1/b.mkv", id, addedEpisode(1, 1, 2))
                val show = FakeShow(
                    tvdbId = 1,
                    title = "Harbor",
                    type = "anime",
                    episodes = episodes,
                    files = listOf(
                        FakeFile(5, "/tv/Harbor/Season 1/a.mkv", sceneName = "Harbor.S01E01.1080p.WEB-DL.x264-GROUP"),
                        FakeFile(6, "/tv/Harbor/Season 1/b.mkv"),
                    ),
                ).change(1, 1) { it.copy(fileId = 5) }.change(1, 2) { it.copy(fileId = 6) }.change(1, 3) { it.copy(isMonitored = false) }
                sonarr.shows = listOf(show)
                sonarr.events = listOf(
                    FakeShowEvent(IMPORTED, show.idOf(1, 2), "Harbor S01E02", "hash", fileId = 6),
                    FakeShowEvent(GRABBED, show.idOf(1, 2), "Harbor.S01E02.1080p.WEB-DL.x264-GROUP", "hash"),
                    FakeShowEvent(GRABBED, show.idOf(1, 2), "Harbor.S01E02.720p.HDTV.x264-GROUP", "other"),
                )
                connect(ImportProgram.SONARR).run {
                    name shouldBe "Shows"
                    runningDownloads shouldBe 3
                    warnings.shouldBeEmpty()
                    folders.single().run {
                        path shouldBe "/tv"
                        titleCount shouldBe 1
                        episodeCount shouldBe 4
                        suggestions.first().run {
                            serverPath shouldBe "/media/shows"
                            foundCount shouldBe 2
                        }
                    }
                    profiles.single().titleCount shouldBe 1
                }
                previewShows().unknownSourceCount shouldBe 0
                previewShow(1).run {
                    group shouldBe ProgramPreviewGroup.NEW
                    metadataId shouldBe id
                    problem.shouldBeNull()
                    notes.shouldBeEmpty()
                    values.associate { it.name to it.value } shouldBe mapOf(
                        "Monitored" to "Yes",
                        "Quality profile" to "Profile 1",
                        "Numbering" to "Absolute (anime)",
                        "Folder" to "Harbor",
                        "New episodes" to "Monitored",
                        "Monitored episodes" to "4 of 5",
                    )
                }
                val run = store()
                run.countOf(ImportRecordKind.SHOW) shouldBe 1
                run.countOf(ImportRecordKind.FILE) shouldBe 2
                run.countOf(ImportRecordKind.PROFILE) shouldBe 1

                val source = sources.findAll().single()
                val version = versionOfShow(1)
                version.isMonitored shouldBe true
                version.managedBy shouldBe source.id
                version.libraryId shouldBe shows.libraryId
                version.directoryId shouldBe shows.id
                version.folder shouldBe "Harbor"
                wanted.find(id)?.title.shouldNotBeNull().run {
                    rule shouldBe MonitoringRule.NEW
                    ruleSetAt.shouldNotBeNull()
                    numbering shouldBe ReleaseNumbering.ABSOLUTE
                    addedBy shouldBe userId
                }
                // Nobody has chosen them by hand.
                choices.find(id).episodes.all { it.userId == null } shouldBe true
                monitoredOf(1) shouldBe setOf(1 to 1, 1 to 2, 2 to 1, 2 to 2)

                releases.find(first).shouldNotBeNull().run {
                    origin shouldBe ReleaseOrigin.SONARR
                    versionId shouldBe version.id
                    releaseTitle shouldBe "Harbor.S01E01.1080p.WEB-DL.x264-GROUP"
                    name().quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
                }
                releases.find(second)?.releaseTitle shouldBe "Harbor.S01E02.1080p.WEB-DL.x264-GROUP"
                names.find(version.libraryId).shouldNotBeNull().run {
                    titleFolderPattern shouldBe "{Series Title}"
                    filePattern shouldBe sonarr.filePattern
                    seasonFolderPattern shouldBe "Season {season}"
                    specialsFolderPattern shouldBe "Specials"
                    dailyFilePattern.shouldNotBeNull() shouldContain "{Air-Date}"
                    colonStyle shouldBe ColonStyle.DASH
                }
                names.find(libraryId).shouldBeNull()
                changes.refreshed shouldBe listOf(id)
                imports.findSources().sources.single().run {
                    titleCount shouldBe 1
                    episodeCount shouldBe 4
                    managedCount shouldBe 1
                    problemCount shouldBe 0
                    wasInterrupted shouldBe false
                }
            }
        }

        test("new seasons and the seasons are taken over by themselves") {
            server {
                val episodes = season(1, 2) + season(2, 2)
                (1..3).forEach { addShow(it, episodes) }
                sonarr.shows = listOf(
                    FakeShow(1, "All", episodes),
                    FakeShow(2, "None new", episodes, monitorsNew = "none", seasons = mapOf(1 to false, 2 to true)),
                    // Older versions only have the values of the seasons.
                    FakeShow(3, "Last season off", episodes, monitorsNew = null, seasons = mapOf(1 to true, 2 to false)),
                )
                importShows()
                (1..3).map { wanted.find(addedShow(it))?.title?.rule } shouldBe
                    listOf(MonitoringRule.ALL, MonitoringRule.NONE, MonitoringRule.NONE)
                choices.find(addedShow(1)).run {
                    seasons.shouldBeEmpty()
                    this.episodes.shouldBeEmpty()
                }
                choices.find(addedShow(2)).seasons.associate { it.season to it.isMonitored } shouldBe mapOf(2 to true)
                (1..3).forEach { monitoredOf(it) shouldBe setOf(1 to 1, 1 to 2, 2 to 1, 2 to 2) }
            }
        }

        test("the preview says what isn't possible, and why") {
            server {
                val episodes = season(1, 2)
                addShow(1, episodes)
                addShow(2, episodes)
                addShow(3, episodes)
                addShow(4, episodes)
                addShow(5, episodes, tvdbId = null)
                addShow(7, episodes)
                sonarr.profiles[2] = listOf(0)
                sonarr.shows = listOf(
                    FakeShow(1, "Other folder", episodes, path = "/elsewhere/Show"),
                    FakeShow(2, "Two shows", episodes, tmdbId = 3),
                    FakeShow(4, "No quality", episodes, profileId = 2),
                    FakeShow(5, "First", episodes),
                    FakeShow(6, "Second", episodes, tmdbId = 5),
                    FakeShow(7, "Other episodes", (1..2).map { FakeEpisode(1, it, title = titleOf(9, it), airsOn = null) }),
                    FakeShow(8, "Not known", episodes, tmdbId = 0),
                    FakeShow(0, "No id", id = 9000),
                    FakeShow(10, "Not wanted", episodes, isMonitored = false),
                )
                val preview = previewShows()
                preview.problem.shouldBeNull()
                preview.ignoredCount shouldBe 1
                previewItems().map { it.group }.toSet() shouldBe setOf(ProgramPreviewGroup.NOT_POSSIBLE)
                val problems = previewItems().associate { it.title to it.problem.orEmpty() }
                problems.size shouldBe 8
                problems.getValue("Other folder") shouldContain "isn't in a library: /elsewhere/Show"
                problems.getValue("Two shows") shouldContain "different shows"
                problems.getValue("No quality") shouldContain "None of the qualities"
                problems.getValue("First") shouldContain "Sonarr has it as 2 shows"
                problems.getValue("Second") shouldContain "Sonarr has it as 2 shows"
                problems.getValue("Other episodes") shouldContain "numbered differently"
                problems.getValue("Not known") shouldContain "Add it by hand"
                problems.getValue("No id") shouldContain "no TheTVDB id"

                store().countOf(ImportRecordKind.SHOW) shouldBe 0
                wanted.findAllWanted().shouldBeEmpty()
                imports
                    .findProblems(sources.findAll().single().id)
                    ?.problems
                    .shouldNotBeNull()
                    .count { it.kind == ImportRecordKind.SHOW } shouldBe 8
            }
        }

        test("a show is only found by its ids") {
            server {
                val episodes = season(1, 2)
                addShow(1, episodes, tvdbId = 100)
                addShow(2, episodes, tvdbId = null)
                changes.knownIds[200] = 2
                sonarr.shows = listOf(FakeShow(100, "Show 9", episodes, tmdbId = 0), FakeShow(200, "Show 2", episodes, tmdbId = 0))
                previewShows()
                previewShow(100).metadataId shouldBe addedShow(1)
                previewShow(200).metadataId shouldBe addedShow(2)
            }
        }

        test("shows that the server doesn't have are added one by one") {
            server {
                changes.availableShows[1] = season(1, 3)
                sonarr.shows = listOf(
                    FakeShow(1, "New", season(1, 3)).change(1, 2) { it.copy(isMonitored = false) },
                    FakeShow(2, "Unknown", season(1, 1)),
                )
                previewShows()
                previewShow(1).run {
                    metadataId.shouldBeNull()
                    values.single { it.name == "Monitored episodes" }.value shouldBe "2 of 3"
                }
                val run = store()
                run.countOf(ImportRecordKind.SHOW) shouldBe 1
                run.skippedCount shouldBe 1
                monitoredOf(1) shouldBe setOf(1 to 1, 1 to 3)
                val source = sources.findAll().single()
                sources.findManaged(source.id) shouldBe listOf(versionOfShow(1))
                imports.findProblems(source.id)?.problems?.map { it.title to it.problem } shouldBe
                    listOf("Unknown" to "Nothing was found for its TMDB id 2.")
                previewShows()
                previewShow(1).group shouldBe ProgramPreviewGroup.UNCHANGED
                previewShow(2).group shouldBe ProgramPreviewGroup.NEW
            }
        }

        test("a show that turns out to be another one once it's added isn't taken over") {
            server {
                changes.availableShows[1] = season(1, 3)
                sonarr.shows = listOf(FakeShow(9, "Harbor", season(1, 3), tmdbId = 1))
                previewShows()
                store().run {
                    counts.none { it.kind == ImportRecordKind.SHOW } shouldBe true
                    skippedCount shouldBe 1
                }
                wanted.findAllWanted().shouldBeEmpty()
                imports
                    .findProblems(sources.findAll().single().id)
                    ?.problems
                    ?.single()
                    ?.problem shouldBe
                    "Its ids belong to different shows in AnyStream."
            }
        }

        test("episodes that aren't certain are off and listed") {
            server {
                val here = season(1, 6)
                addShow(1, here)
                sonarr.shows = listOf(
                    // 4 is another one there, and 6 doesn't exist there.
                    FakeShow(1, "Harbor", season(1, 5)).change(1, 4) { it.copy(title = titleOf(9, 9), airsOn = null) },
                )
                previewShows()
                previewShow(1).run {
                    group shouldBe ProgramPreviewGroup.NEW
                    notes shouldContain "1 episode isn't monitored because Sonarr doesn't have it."
                    notes.single { it.startsWith("S01E04: ") } shouldContain "isn't certain"
                    noteCount shouldBe notes.size
                }
                store()
                monitoredOf(1) shouldBe setOf(1 to 1, 1 to 2, 1 to 3, 1 to 5)
            }
        }

        test("only files with exactly the episodes of Sonarr are taken over") {
            server {
                val id = addShow(1, season(1, 9))
                val double = addEpisodeFile("/media/shows/Harbor/ab.mkv", id, addedEpisode(1, 1, 1), addedEpisode(1, 1, 2))
                val other = addEpisodeFile("/media/shows/Harbor/c.mkv", id, addedEpisode(1, 1, 4))
                val resized = addEpisodeFile("/media/shows/Harbor/e.mkv", id, addedEpisode(1, 1, 5), size = 5)
                sonarr.shows = listOf(
                    FakeShow(
                        tvdbId = 1,
                        title = "Harbor",
                        episodes = season(1, 9),
                        files = listOf(
                            FakeFile(5, "/tv/Harbor/ab.mkv"),
                            FakeFile(6, "/tv/Harbor/c.mkv"),
                            FakeFile(7, "/tv/Harbor/e.mkv"),
                            FakeFile(8, "/tv/Harbor/f.mkv"),
                        ),
                    ).change(1, 1) { it.copy(fileId = 5) }
                        .change(1, 2) { it.copy(fileId = 5) }
                        .change(1, 3) { it.copy(fileId = 6) }
                        .change(1, 5) { it.copy(fileId = 7) }
                        .change(1, 6) { it.copy(fileId = 8) },
                )
                importShows().countOf(ImportRecordKind.FILE) shouldBe 1
                releases.find(double)?.origin shouldBe ReleaseOrigin.SONARR
                releases.find(other).shouldBeNull()
                releases.find(resized).shouldBeNull()
                val problems = imports.findProblems(sources.findAll().single().id)?.problems.shouldNotBeNull()
                problems.associate { it.title to it.problem }.run {
                    keys shouldContainExactlyInAnyOrder listOf("Harbor S01E03", "Harbor S01E05", "Harbor S01E06")
                    getValue("Harbor S01E03") shouldContain "other episodes"
                    getValue("Harbor S01E05") shouldContain "another size"
                    getValue("Harbor S01E06") shouldContain "doesn't have its file"
                }
                // What the server couldn't find still had a file there.
                fileRecordsOf(1).getValue("1x1").episodes shouldBe listOf(addedEpisode(1, 1, 1), addedEpisode(1, 1, 2))
                fileRecordsOf(1).getValue("1x6").episodes shouldBe listOf(addedEpisode(1, 1, 6))
            }
        }

        test("an episode that somebody has deleted in Sonarr stays known as deleted") {
            server {
                addShow(1, season(1, 4))
                val show = FakeShow(1, "Harbor", season(1, 4))
                sonarr.shows = listOf(show)
                sonarr.events = listOf(
                    FakeShowEvent(SHOW_FILE_DELETED, show.idOf(1, 1), reason = "Manual"),
                    FakeShowEvent(SHOW_FILE_DELETED, show.idOf(1, 2), reason = "Upgrade"),
                    FakeShowEvent(SHOW_FILE_DELETED, show.idOf(1, 3), reason = "MissingFromDisk"),
                    FakeShowEvent(IMPORTED, show.idOf(1, 3), date = "2026-02-01T10:00:00Z"),
                )
                previewShows()
                previewShow(1).notes shouldBe listOf("1 episode was deleted in Sonarr. It isn't downloaded again.")
                store()
                fileRecordsOf(1).mapValues { it.value.isDeleted } shouldBe mapOf("1x1" to true)

                // Sonarr cleans its history.
                sonarr.events = emptyList()
                previewShows()
                previewShow(1).group shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                fileRecordsOf(1).keys shouldBe setOf("1x1")
            }
        }

        test("what a person has set up for a show stays") {
            server {
                val id = addShow(1, season(1, 3))
                val own = createWantedVersion(id, shows.libraryId).copy(isMonitored = false, folder = "Mine")
                val title = createWantedTitle(id).copy(rule = MonitoringRule.NONE)
                wanted.add(title, own)
                sonarr.shows = listOf(FakeShow(1, "Harbor", season(1, 3), type = "daily"))
                previewShows()
                previewShow(1).values.associate { it.name to it.value }.run {
                    getValue("Monitored") shouldBe "No (stays, Yes in Sonarr)"
                    getValue("Folder") shouldBe "Mine (stays, Harbor in Sonarr)"
                    getValue("New episodes") shouldBe "Not monitored (stays, Monitored in Sonarr)"
                    getValue("Monitored episodes") shouldBe "0 of 3 (stays, 3 of 3 in Sonarr)"
                }
                store()

                suspend fun check(expected: WantedVersionRow) {
                    versionOfShow(1) shouldBe expected
                    // Nobody had set the numbering.
                    wanted.find(id)?.title shouldBe title.copy(numbering = ReleaseNumbering.DAILY)
                    choices.find(id).run {
                        seasons.shouldBeEmpty()
                        episodes.shouldBeEmpty()
                    }
                }
                check(own.copy(managedBy = sources.findAll().single().id))
                previewShows()
                previewShow(1).group shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                check(own.copy(managedBy = sources.findAll().single().id))
            }
        }

        test("a profile that Radarr has as well only changes with Radarr") {
            server {
                addMovie(1)
                addShow(1, season(1, 1))
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                sonarr.shows = listOf(FakeShow(1, "Harbor", season(1, 1)))
                importAll()
                val shared = versionOf(1).qualityProfileId
                connect(ImportProgram.SONARR).profiles.single().suggestedId shouldBe shared
                val chosen = mapOf(1 to shared)
                preview(ImportProgram.SONARR, profiles = chosen).others.none { it.kind == ImportRecordKind.PROFILE } shouldBe true
                store()
                versionOfShow(1).qualityProfileId shouldBe shared
                val before = profiles.find(shared)

                sonarr.profiles[1] = listOf(3, 7)
                preview(ImportProgram.SONARR, profiles = chosen).others.single { it.kind == ImportRecordKind.PROFILE }.run {
                    group shouldBe ProgramPreviewGroup.NEW
                    problem.shouldNotBeNull() shouldContain "It was changed in Sonarr"
                }
                store()
                profiles.find(shared) shouldBe before
                versionOf(1).qualityProfileId shouldBe shared
                versionOfShow(1).qualityProfileId shouldNotBe shared
                preview()
                groupOf(1) shouldBe ProgramPreviewGroup.UNCHANGED
            }
        }

        test("the goals for whole seasons are added to a site that Radarr has set up") {
            server {
                importAll()

                suspend fun find() = sites.find(ReleaseProviderId("nyaa")).shouldNotBeNull()
                sonarr.hasPackGoal = true
                previewShows().others.single { it.kind == ImportRecordKind.SITE }.group shouldBe ProgramPreviewGroup.CHANGED
                store()
                find().run {
                    packRatioGoal shouldBe 2.5
                    packSeedMinutesGoal shouldBe 900
                    // Everything else is as Radarr has it.
                    ratioGoal shouldBe 1.5
                    priority shouldBe 10
                }

                // Those of a person stay.
                sites.save(find().copy(packRatioGoal = null, packSeedMinutesGoal = 60))
                importShows()
                find().packSeedMinutesGoal shouldBe 60
            }
        }

        test("the time to seed whole seasons counts also without a goal of its own") {
            server {
                importAll()
                sonarr.packSeedMinutes = 900
                val site = previewShows().others.single { it.kind == ImportRecordKind.SITE }
                site.group shouldBe ProgramPreviewGroup.CHANGED
                site.values.map { it.value } shouldBe listOf("900")
                store()
                sites.find(ReleaseProviderId("nyaa")).shouldNotBeNull().run {
                    packRatioGoal.shouldBeNull()
                    packSeedMinutesGoal shouldBe 900
                }
            }
        }

        test("a show that is off and has no episodes yet is ignored") {
            server {
                addShow(1, season(1, 1))
                val empty = FakeShow(2, "Lakes", isMonitored = false, hasStatistics = false)
                sonarr.shows = listOf(FakeShow(1, "Harbor", season(1, 1)), empty)
                val preview = previewShows()
                preview.ignoredCount shouldBe 1
                previewItems().map { it.title } shouldBe listOf("Harbor")
                // Nobody knows whether it has files when none of them says it.
                sonarr.shows = sonarr.shows.map { it.copy(hasStatistics = false) }
                previewShows().ignoredCount shouldBe 0
            }
        }

        test("blocked releases are only taken over for their shows, and once") {
            server {
                val id = addShow(1, season(1, 1))
                sonarr.shows = listOf(FakeShow(1, "Harbor", season(1, 1)))
                sonarr.blocked = listOf(7 to 2001, 8 to 99)
                importShows().countOf(ImportRecordKind.BLOCKED_RELEASE) shouldBe 1
                db.selectFrom(BLOCKED_RELEASE).awaitInto<BlockedReleaseRow>().single().run {
                    metadataId shouldBe id
                    libraryId shouldBe shows.libraryId
                }
                importShows().countOf(ImportRecordKind.BLOCKED_RELEASE) shouldBe 0
            }
        }

        test("a show that has changed since the preview is skipped, and a changed file is as well") {
            server {
                val episodes = season(1, 2)
                (1..3).forEach { addShow(it, episodes) }
                val file = addEpisodeFile("/media/shows/File/a.mkv", addedShow(3), addedEpisode(3, 1, 1))
                sonarr.shows = listOf(
                    FakeShow(1, "Version", episodes),
                    FakeShow(2, "Episodes", episodes),
                    FakeShow(3, "File", episodes, listOf(FakeFile(5, "/tv/File/a.mkv"))).change(1, 1) { it.copy(fileId = 5) },
                )
                previewShows()
                val own = createWantedVersion(addedShow(1), shows.libraryId)
                wanted.add(createWantedTitle(addedShow(1)), own)
                db.execute("UPDATE metadata SET \"index\" = 7 WHERE id = ?", addedEpisode(2, 1, 2).value)
                db.execute("UPDATE media_link SET size_bytes = 7 WHERE id = ?", file.value)
                val run = store()
                run.skippedCount shouldBe 3
                run.countOf(ImportRecordKind.SHOW) shouldBe 1
                versionOfShow(1) shouldBe own
                wanted.find(addedShow(2)).shouldBeNull()
                releases.find(file).shouldBeNull()
                imports.findProblems(sources.findAll().single().id)?.problems?.map { it.title } shouldContainExactlyInAnyOrder
                    listOf("Version", "Episodes", "File S01E01")
            }
        }

        test("names that can't be used are explained, and none of them are imported") {
            server {
                addShow(1, season(1, 1))
                sonarr.shows = listOf(FakeShow(1, "Harbor", season(1, 1)))
                sonarr.filePattern = "{Something Unknown}"
                previewShows().others.single { it.kind == null }.run {
                    group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    problem.shouldNotBeNull() shouldContain "episodes"
                }
                store()
                names.find(shows.libraryId).shouldBeNull()
            }
        }

        test("an old Sonarr isn't read") {
            server {
                sonarr.version = "3.0.10.1567"
                val error = runCatching { connect(ImportProgram.SONARR) }.exceptionOrNull().shouldNotBeNull()
                error.message shouldBe "This Sonarr is too old. Version 4 or newer is needed."
            }
        }

        test("nothing of a show is stored when a step fails, and the next import finishes it") {
            server {
                val id = addShow(1, season(1, 2))
                addEpisodeFile("/media/shows/Harbor/a.mkv", id, addedEpisode(1, 1, 1))
                sonarr.shows = listOf(
                    FakeShow(1, "Harbor", season(1, 2), listOf(FakeFile(5, "/tv/Harbor/a.mkv")))
                        .change(1, 1) { it.copy(fileId = 5) }
                        .change(1, 2) { it.copy(isMonitored = false) },
                )
                for (table in listOf("wanted_version", "monitored_episode", "media_link_release")) {
                    db.execute("CREATE TRIGGER broken BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'broken'); END")
                    previewShows()
                    store().problem.shouldNotBeNull()
                    db.execute("DROP TRIGGER broken")
                    wanted.find(id).shouldBeNull()
                }
                importShows()
                versionOfShow(1).managedBy shouldBe sources.findAll().single().id
                monitoredOf(1) shouldBe setOf(1 to 1)
            }
        }
    })
