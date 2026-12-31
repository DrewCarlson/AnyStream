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

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.ImportProgram
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import anystream.service.imports.ImportException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class SiteImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun server(block: suspend ImportServer.() -> Unit) = ImportServer(db, fs).use { it.prepare().block() }

        suspend fun ImportServer.find(id: String): ReleaseProviderRow? = sites.find(ReleaseProviderId(id))

        suspend fun ImportServer.importSites() {
            preview(ImportProgram.PROWLARR).problem.shouldBeNull()
            store().problem.shouldBeNull()
        }

        test("sites of Prowlarr are found by their address or name") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "Anime", "https://nyaa.si/", priority = 5, searchLimit = 50, minimumSeeders = 7),
                    FakeProwlarr.Site(2, "YTS", "https://unknown.test/", definition = "yts"),
                    FakeProwlarr.Site(3, "1337x", "https://1337x.to/", searchLimit = 10, limitUnit = 1),
                    FakeProwlarr.Site(4, "NZBgeek", "https://api.nzbgeek.info/"),
                    FakeProwlarr.Site(5, "Private site", "https://private.test/"),
                )
                val preview = preview(ImportProgram.PROWLARR)
                val items = preview.others.associateBy { it.key }
                items.getValue("site:1").run {
                    title shouldBe "Nyaa"
                    group shouldBe ProgramPreviewGroup.NEW
                }
                items.getValue("site:3").problem.shouldNotBeNull() shouldContain "applies to an hour"
                items.getValue("site:4").problem.shouldNotBeNull() shouldContain "Enter the key"
                items.getValue("site:5").run {
                    title shouldBe "Private site"
                    group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                }
                store()

                find("nyaa").shouldNotBeNull().run {
                    isEnabled shouldBe true
                    priority shouldBe 5
                    minimumSeeders shouldBe 7
                    seedMinutesGoal shouldBe 120
                    searchLimit shouldBe 50
                    address.shouldBeNull()
                }
                find("yts").shouldNotBeNull().run {
                    isEnabled shouldBe true
                    // Of its app profile.
                    minimumSeeders shouldBe 4
                }
                find("1337x").shouldNotBeNull().run {
                    isEnabled shouldBe false
                    searchLimit.shouldBeNull()
                }
                find("nzbgeek")?.isEnabled shouldBe false
                sites.findAll().size shouldBe 4
                imports
                    .findSources()
                    .sources
                    .single()
                    .siteCount shouldBe 4
            }
        }

        test("a site that a person has set up stays") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"))
                importSites()
                val own = find("nyaa").shouldNotBeNull().copy(priority = 1)
                sites.save(own)
                importSites()
                find("nyaa") shouldBe own
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", priority = 40))
                preview(ImportProgram.PROWLARR).others.single().group shouldBe ProgramPreviewGroup.BOTH_CHANGED
                store()
                find("nyaa") shouldBe own

                // Also when it was there before the first import.
                imports.delete(sources.findAll().single().id)
                preview(ImportProgram.PROWLARR).others.single().group shouldBe ProgramPreviewGroup.BOTH_CHANGED
            }
        }

        test("only changes of Prowlarr are taken over") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"))
                importSites()
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", priority = 40))
                preview(ImportProgram.PROWLARR).others.single().group shouldBe ProgramPreviewGroup.CHANGED
                store()
                find("nyaa")?.priority shouldBe 40
            }
        }

        test("what Prowlarr doesn't know about a site stays") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"))
                importSites()
                sites.save(find("nyaa").shouldNotBeNull().copy(needsBothGoals = true))
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", priority = 40))
                importSites()
                find("nyaa").shouldNotBeNull().run {
                    priority shouldBe 40
                    needsBothGoals shouldBe true
                }
            }
        }

        test("of several entries for a site, the one that is turned on counts") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "Old", "https://nyaa.si", isEnabled = false, priority = 5),
                    FakeProwlarr.Site(2, "New", "https://nyaa.si"),
                    FakeProwlarr.Site(3, "Third", "https://nyaa.si", priority = 30),
                )
                val items = preview(ImportProgram.PROWLARR).others.associateBy { it.key }
                items.getValue("site:2").group shouldBe ProgramPreviewGroup.NEW
                for (key in listOf("site:1", "site:3")) {
                    items.getValue(key).group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    items.getValue(key).problem shouldBe "Another entry for this site is used."
                }
                store()
                find("nyaa").shouldNotBeNull().run {
                    isEnabled shouldBe true
                    priority shouldBe 25
                }
            }
        }

        test("an entry with another id is still the same site") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"))
                importSites()
                // Deleted there and added again.
                prowlarr.sites = listOf(FakeProwlarr.Site(7, "Nyaa", "https://nyaa.si", priority = 44))
                val item = preview(ImportProgram.PROWLARR).others.single()
                item.group shouldBe ProgramPreviewGroup.CHANGED
                store(ProgramSelection(deselected = setOf(item.key)))
                preview(ImportProgram.PROWLARR).others.single().group shouldBe ProgramPreviewGroup.CHANGED
                store()
                find("nyaa")?.priority shouldBe 44
                preview(ImportProgram.PROWLARR).others.single().group shouldBe ProgramPreviewGroup.UNCHANGED
                sources.findRecords(sources.findAll().single().id).single().remoteKey shouldBe "7"
            }
        }

        test("another entry can take the place of the one that was used, and give it back") {
            server {
                fun entries(used: Int) =
                    listOf(
                        FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", isEnabled = used == 1),
                        FakeProwlarr.Site(2, "Backup", "https://nyaa.si", isEnabled = used == 2, priority = 40),
                    )
                prowlarr.sites = entries(used = 1)
                importSites()
                for ((used, expected) in listOf(2 to 40, 1 to 25)) {
                    prowlarr.sites = entries(used)
                    val key = "site:$used"
                    // Without selecting it, nothing is forgotten.
                    repeat(2) {
                        preview(ImportProgram.PROWLARR).others.single { it.key == key }.group shouldBe ProgramPreviewGroup.CHANGED
                        store(ProgramSelection(deselected = setOf(key)))
                    }
                    importSites()
                    find("nyaa")?.priority shouldBe expected
                    preview(ImportProgram.PROWLARR).others.single { it.key == key }.group shouldBe ProgramPreviewGroup.UNCHANGED
                    imports.findSources().sources.single().run {
                        siteCount shouldBe 1
                        problemCount shouldBe 1
                    }
                }
            }
        }

        test("a site that is gone there is only turned off when a person selects it") {
            server {
                val nyaa = FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si")
                val other = FakeProwlarr.Site(3, "Private site", "https://private.test/")
                prowlarr.sites = listOf(nyaa, FakeProwlarr.Site(2, "YTS", "https://yts.mx", definition = "yts"), other)
                importSites()
                prowlarr.sites = listOf(nyaa)
                repeat(2) {
                    preview(ImportProgram.PROWLARR).others.single { it.key == "site:2" }.run {
                        title shouldBe "YTS"
                        group shouldBe ProgramPreviewGroup.REMOVED_THERE
                        problem.shouldNotBeNull() shouldContain "no longer in Prowlarr"
                    }
                    store()
                    find("yts")?.isEnabled shouldBe true
                }
                // One that wasn't supported isn't a problem anymore.
                imports
                    .findSources()
                    .sources
                    .single()
                    .problemCount shouldBe 0
                preview(ImportProgram.PROWLARR)
                store(ProgramSelection(selected = setOf("site:2")))
                find("yts")?.isEnabled shouldBe false
                find("nyaa")?.isEnabled shouldBe true
                preview(ImportProgram.PROWLARR).others.single().key shouldBe "site:1"
                imports
                    .findSources()
                    .sources
                    .single()
                    .siteCount shouldBe 1
            }
        }

        test("a limit for an hour is no problem anymore once there is one for a day") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", searchLimit = 10, limitUnit = 1))
                importSites()
                sites.save(find("nyaa").shouldNotBeNull().copy(isEnabled = true))
                preview(ImportProgram.PROWLARR)
                    .others
                    .single()
                    .problem
                    .shouldNotBeNull()
                sites.save(find("nyaa").shouldNotBeNull().copy(searchLimit = 100))
                preview(ImportProgram.PROWLARR).others.single().run {
                    group shouldBe ProgramPreviewGroup.UNCHANGED
                    problem.shouldBeNull()
                }
                store()
                imports
                    .findSources()
                    .sources
                    .single()
                    .problemCount shouldBe 0
            }
        }

        test("an entry for Usenet isn't a site for torrents with the same name") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "EZTV", "http://127.0.0.1/", definition = "Newznab", protocol = "usenet"),
                    FakeProwlarr.Site(2, "EZTV", "https://eztv.unknown.test/", isEnabled = false, protocol = "torrent"),
                )
                val items = preview(ImportProgram.PROWLARR).others.associateBy { it.key }
                items.getValue("site:1").problem shouldBe "AnyStream doesn't support this site."
                items.getValue("site:2").group shouldBe ProgramPreviewGroup.NEW
                store()
                find("eztv")?.isEnabled shouldBe false

                radarr.answers["indexer"] =
                    """[{"id":1,"name":"YTS","enableRss":true,"protocol":"usenet","fields":[{"name":"baseUrl","value":"http://127.0.0.1/"}]}]"""
                importAll()
                find("yts").shouldBeNull()
            }
        }

        test("NZBgeek is also found by the address of its website") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "Geek account", "https://www.nzbgeek.info/", definition = "Newznab", protocol = "usenet"),
                )
                preview(ImportProgram.PROWLARR).others.single().title shouldBe "NZBgeek"
            }
        }

        test("an address is the same site with and without www") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "First", "https://www.nyaa.si/"),
                    FakeProwlarr.Site(2, "Second", "https://torrentmac.net/"),
                    FakeProwlarr.Site(3, "Third", "https://other.nyaa.si/"),
                )
                val items = preview(ImportProgram.PROWLARR).others.associateBy { it.key }
                items.mapValues { it.value.title } shouldBe
                    mapOf("site:1" to "Nyaa", "site:2" to "Mac Torrents Download", "site:3" to "Third")
                items.getValue("site:3").group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
            }
        }

        test("the time to seed whole seasons is taken over from Prowlarr, and stays with Radarr") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", packSeedTime = 600))
                preview(ImportProgram.PROWLARR)
                    .others
                    .single()
                    .values
                    .single { it.name == "Minutes to seed whole seasons" }
                    .value shouldBe "600"
                store()
                find("nyaa").shouldNotBeNull().run {
                    seedMinutesGoal shouldBe 120
                    packSeedMinutesGoal shouldBe 600
                }
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", packSeedTime = 700))
                importSites()
                find("nyaa")?.packSeedMinutesGoal shouldBe 700

                // Radarr has no such setting.
                db.execute("DELETE FROM release_provider")
                importAll()
                sites.save(find("nyaa").shouldNotBeNull().copy(packSeedMinutesGoal = 90))
                radarr.answers["indexer"] =
                    """[{"id":1,"name":"Nyaa","enableRss":true,"priority":30,"fields":[{"name":"minimumSeeders","value":3},
                        {"name":"seedCriteria.seedRatio","value":1.5},{"name":"multiLanguages","value":[4]}]}]"""
                importAll()
                find("nyaa").shouldNotBeNull().run {
                    priority shouldBe 30
                    packSeedMinutesGoal shouldBe 90
                }
            }
        }

        test("sites of Radarr also have the languages of MULTI") {
            server {
                importAll()
                find("nyaa").shouldNotBeNull().run {
                    priority shouldBe 10
                    minimumSeeders shouldBe 3
                    ratioGoal shouldBe 1.5
                    multiLanguages shouldBe """["deu"]"""
                }
            }
        }

        test("a person chooses when it's unclear which site is meant") {
            server {
                prowlarr.sites = listOf(
                    // There are an API and a website, and the name fits both.
                    FakeProwlarr.Site(1, "My account", "https://hellashut.net/", definition = "Something", priority = 7),
                    FakeProwlarr.Site(2, "Own indexer", "https://unknown.test/", definition = "Torznab"),
                    FakeProwlarr.Site(3, "Nyaa", "https://nyaa.si"),
                )
                val items = preview(ImportProgram.PROWLARR).others.associateBy { it.key }
                items.getValue("site:1").run {
                    group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    problem.shouldNotBeNull() shouldContain "one of several"
                    siteId shouldBe 1
                    siteChoices.shouldNotBeNull().associate { it.routeId to it.name } shouldBe
                        mapOf("hellashut" to "HellasHut (Website)", "hellashut-api" to "HellasHut (API)")
                    chosenSite.shouldBeNull()
                }
                items.getValue("site:2").run {
                    problem shouldBe "AnyStream doesn't support this site."
                    siteChoices shouldBe emptyList()
                }
                items.getValue("site:3").siteChoices.shouldBeNull()
                // Nothing is guessed.
                store()
                sites.findAll().map { it.id.value } shouldBe listOf("nyaa")

                preview(ImportProgram.PROWLARR, sites = mapOf(1 to "hellashut-api", 2 to "thepiratebay"))
                    .others
                    .associateBy { it.key }
                    .run {
                        getValue("site:1").run {
                            group shouldBe ProgramPreviewGroup.NEW
                            chosenSite shouldBe "hellashut-api"
                            siteChoices?.size shouldBe 2
                            problem shouldBe "Enter your account to turn the site on."
                        }
                        getValue("site:2").run {
                            group shouldBe ProgramPreviewGroup.NEW
                            title shouldBe "The Pirate Bay"
                            chosenSite shouldBe "piratebay"
                        }
                    }
                store()
                find("hellashut-api").shouldNotBeNull().run {
                    isEnabled shouldBe false
                    priority shouldBe 7
                }
                // Its address isn't one of the site.
                find("piratebay").shouldNotBeNull().run {
                    isEnabled shouldBe true
                    address.shouldBeNull()
                }

                // Nobody has to choose again.
                preview(ImportProgram.PROWLARR).others.map { it.group }.toSet() shouldBe setOf(ProgramPreviewGroup.UNCHANGED)
                sites.delete(ReleaseProviderId("piratebay"), clock.now())
                preview(ImportProgram.PROWLARR).others.single { it.key == "site:2" }.run {
                    group shouldBe ProgramPreviewGroup.REMOVED_HERE
                    chosenSite shouldBe "piratebay"
                }
            }
        }

        test("a site that can't be added can't be chosen, and isn't one of the choices") {
            server {
                val address = "http://tracker2.postman.i2p/"
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Postman", address))
                val id = connect(ImportProgram.PROWLARR).connectionId
                shouldThrow<ImportException> { preview(ImportProgram.PROWLARR, connectionId = id, sites = mapOf(1 to "postman")) }
                shouldThrow<ImportException> { preview(ImportProgram.PROWLARR, connectionId = id, sites = mapOf(1 to "unknown")) }
                preview(ImportProgram.PROWLARR, connectionId = id).others.single().run {
                    group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    problem.shouldNotBeNull() shouldContain "network"
                }
            }
        }

        test("the kind of download and the name decide between sites with the same address") {
            server {
                prowlarr.sites = listOf(
                    FakeProwlarr.Site(1, "Tosho", "https://feed.animetosho.net/", definition = "Other", protocol = "usenet"),
                    FakeProwlarr.Site(2, "Tosho torrents", "https://feed.animetosho.net/", definition = "Other", protocol = "torrent"),
                    FakeProwlarr.Site(3, "13City", "https://www.13city.org/", definition = "13city-html"),
                )
                preview(ImportProgram.PROWLARR)
                store()
                sites.findAll().map { it.routeId } shouldContainExactlyInAnyOrder listOf("animetosho-usenet", "animetosho", "13city-html")
            }
        }

        test("changes go to the account that was imported, also when the site has another one") {
            server {
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"))
                importSites()
                // The person has removed the first one and added two others.
                val first = find("nyaa").shouldNotBeNull()
                db.execute("DELETE FROM release_provider")
                sites.save(first.copy(id = ReleaseProviderId("account-b"), name = "Second"))
                sites.save(first.copy(id = ReleaseProviderId("account-a"), name = "First"))
                db.execute("UPDATE import_record SET local_id = 'account-b' WHERE kind = 'SITE'")
                prowlarr.sites = listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", priority = 40))
                preview(ImportProgram.PROWLARR).others.single().run {
                    title shouldBe "Second"
                    group shouldBe ProgramPreviewGroup.CHANGED
                }
                store()
                find("account-b")?.priority shouldBe 40
                find("account-a")?.priority shouldBe 25
                find("nyaa").shouldBeNull()

                prowlarr.sites = emptyList()
                preview(ImportProgram.PROWLARR).others.single().title shouldBe "Second"
                store(ProgramSelection(selected = setOf("site:1")))
                find("account-b")?.isEnabled shouldBe false
                find("account-a")?.isEnabled shouldBe true
            }
        }
    })
