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
package anystream.presentation.policies

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.ChooseGroupBody
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.EpisodeGroup
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAnswer
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyQuestion
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicySetupResult
import anystream.models.api.PolicyUse
import anystream.models.api.SaveAssignmentsBody
import anystream.models.api.SeasonGroup
import anystream.models.api.SeasonGroupVersion
import anystream.models.api.SeasonGroupsResponse
import anystream.models.api.TitlePolicy
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.present
import anystream.presentation.settings.things.NEW_THING
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val POLICIES = "/api/policies"
private const val ASSIGNMENTS = "$POLICIES/assignments"
private const val SETUP = "$POLICIES/setup"
private const val TITLE = "/api/wanted/show/policy"
private const val GROUPS = "/api/wanted/show/groups"
private const val GROUP = "/api/wanted/versions/v/seasons/2/group"

/** For a presenter whose model can be null. */
private class Shown<T>(
    val model: T?,
)

@OptIn(ExperimentalCoroutinesApi::class)
class PolicyPresentersTest :
    FunSpec({
        // The list

        fun FakeServer.list(
            permission: Permission = Permission.Global,
            block: suspend (StateFlow<Any>, opened: List<String>) -> Unit,
        ) {
            val presenter = PolicyListPresenter(client())
            session.writePermissions(setOf(permission))
            val opened = mutableListOf<String>()
            val props = PolicyListProps({ opened += it }, LastLoaded())
            present({ presenter.model(props) }) { block(it, opened) }
        }

        test("the list has all policies and what they are for") {
            val server = FakeServer().apply { answer(POLICIES, FakePolicies.response) }
            server.list { models, opened ->
                val model = models.awaitModel<PolicyListModel.Ready>()
                model.policies.map { it.usage } shouldContainExactly listOf("214 titles", "38 titles", "Not used")
                model.policies[1].summary shouldBe "1080p, original and English, same group, AV1"
                model.assignments.map { it.selected } shouldContainExactly listOf("Movies", "Shows", "Shows", "None", "None")
                model.assignments
                    .first()
                    .options.size shouldBe 3
                model.isSetupSuggested shouldBe false
                model.policies[1].onOpen?.invoke()
                model.onAdd?.invoke()
                model.onSetUp?.invoke()
                opened shouldContainExactly listOf("shows", NEW_THING, POLICY_SETUP)
            }
        }

        test("a second version can be chosen for shows, and turned off again") {
            val server = FakeServer().apply {
                answer(POLICIES, FakePolicies.response)
                bodies[ASSIGNMENTS] = { "" }
            }

            fun PolicyListModel.Ready.second() = assignments.first { it.use == PolicyUse.SECOND_SHOWS }
            server.list { models, _ ->
                val assignment = PolicyAssignment(PolicyUse.SECOND_SHOWS, FakePolicies.unused.id)
                val changed = FakePolicies.response.run { PoliciesResponse(policies, assignments + assignment, items, isSetUp) }
                val model = models.awaitModel<PolicyListModel.Ready>()
                server.answer(POLICIES, changed)
                model
                    .second()
                    .options
                    .last()
                    .onSelect()
                models.awaitModel<PolicyListModel.Ready> { it.second().selected == "4K" && !it.second().isSaving }
                server.statuses[ASSIGNMENTS] = HttpStatusCode.InternalServerError
                models
                    .awaitModel<PolicyListModel.Ready>()
                    .second()
                    .options
                    .first()
                    .onSelect()
                val failed = models.awaitModel<PolicyListModel.Ready> { it.second().error != null }
                failed.second().selected shouldBe "4K"
                failed.second().error shouldBe "Couldn't change the policy. Try again."
            }
            server.sent<SaveAssignmentsBody>(HttpMethod.Put, ASSIGNMENTS).map { it.assignments.single() } shouldContainExactly
                listOf(PolicyAssignment(PolicyUse.SECOND_SHOWS, FakePolicies.unused.id), PolicyAssignment(PolicyUse.SECOND_SHOWS, null))
        }

        test("quick changes are saved one after the other") {
            val isOpen = CompletableDeferred<Unit>()
            val server = FakeServer().apply {
                answer(POLICIES, FakePolicies.response)
                bodies[ASSIGNMENTS] = {
                    isOpen.await()
                    ""
                }
            }
            server.list { models, _ ->
                val (movies, shows) = models.awaitModel<PolicyListModel.Ready>().assignments
                movies.options.first { it.id == "4k" }.onSelect()
                shows.options.first { it.id == "movies" }.onSelect()
                shows.options.first { it.id == "4k" }.onSelect()
                val busy = models.awaitModel<PolicyListModel.Ready> { model -> model.assignments.take(2).all { it.isSaving } }
                busy.assignments.take(2).map { it.selected } shouldContainExactly listOf("4K", "4K")
                isOpen.complete(Unit)
                models.awaitModel<PolicyListModel.Ready> { model -> model.assignments.none { it.isSaving } }
            }
            server.sent<SaveAssignmentsBody>(HttpMethod.Put, ASSIGNMENTS).map { it.assignments.single() } shouldContainExactly listOf(
                PolicyAssignment(PolicyUse.MOVIES, FakePolicies.unused.id),
                PolicyAssignment(PolicyUse.SHOWS, FakePolicies.movies.id),
                PolicyAssignment(PolicyUse.SHOWS, FakePolicies.unused.id),
            )
        }

        test("the policies that are used come first") {
            val policies = listOf(FakePolicies.unused, FakePolicies.shows, FakePolicies.movies)
            val server = FakeServer().apply { answer(POLICIES, PoliciesResponse(policies, items = FakePolicies.items)) }
            server.list { models, _ ->
                val model = models.awaitModel<PolicyListModel.Ready>()
                model.policies.map { it.name to it.isUsed } shouldContainExactly listOf("Shows" to true, "Movies" to true, "4K" to false)
                model.assignments
                    .first { it.use == PolicyUse.MOVIES }
                    .options
                    .map { it.name } shouldContainExactly listOf("Shows", "Movies", "4K")
            }
        }

        test("a policy that is used by no title yet isn't called unused") {
            val used = FakePolicies.shows.run { PolicyInfo(id, name, policy, uses = uses) }
            val server = FakeServer().apply { answer(POLICIES, PoliciesResponse(listOf(used), items = FakePolicies.items)) }
            server.list { models, _ ->
                models
                    .awaitModel<PolicyListModel.Ready>()
                    .policies
                    .single()
                    .usage shouldBe "No titles yet"
            }
        }

        test("whoever only manages downloads can look at the policies") {
            val server = FakeServer().apply {
                answer(
                    POLICIES,
                    FakePolicies.response.run { PoliciesResponse(policies, assignments, items) },
                )
            }
            server.list(Permission.ManageTorrents) { models, _ ->
                val model = models.awaitModel<PolicyListModel.Ready>()
                model.onAdd.shouldBeNull()
                model.onSetUp.shouldBeNull()
                model.policies.mapNotNull { it.onOpen }.shouldBeEmpty()
                model.assignments.none { it.canChange } shouldBe true
                model.isSetupSuggested shouldBe false
            }
            server.list { models, _ -> models.awaitModel<PolicyListModel.Ready>().isSetupSuggested shouldBe true }
        }

        test("older servers have no policies") {
            val missing = FakeServer().apply { this.missing += POLICIES }
            missing.list { models, _ -> models.awaitModel<PolicyListModel.Unsupported>() }
            val page = FakeServer().apply {
                bodies[POLICIES] = { "<html></html>" }
                contentTypes[POLICIES] = "text/html"
            }
            page.list { models, _ -> models.awaitModel<PolicyListModel.Unsupported>() }
        }

        test("a failure can be tried again, a refusal can't") {
            val server = FakeServer()
            server.list { models, _ ->
                val failed = models.awaitModel<PolicyListModel.Failed>()
                failed.isForbidden shouldBe false
                server.answer(POLICIES, FakePolicies.response)
                failed.onRetry()
                models.awaitModel<PolicyListModel.Ready>()
            }
            server.statuses[POLICIES] = HttpStatusCode.Forbidden
            server.list { models, _ -> models.awaitModel<PolicyListModel.Failed>().isForbidden shouldBe true }
        }

        // The questions

        fun question(
            id: String,
            vararg answers: String,
        ) = PolicyQuestion(
            id,
            "$id?",
            "About $id",
            answers.mapIndexed {
                index,
                it,
                ->
                PolicyAnswer(it, it, "Text", "$it it is.", index == 1)
            },
        )

        fun setupServer() =
            FakeServer().apply {
                answer(POLICIES, FakePolicies.response)
                answer(SETUP, PolicySetup(listOf(question("picture", "720p", "1080p", "both"), question("sound", "tv", "cinema"))))
                val nothing = PolicyPreview(FakePolicies.title, releases = listOf(FakePolicies.heron))
                answer("$SETUP/preview", PolicySetupResult(listOf(FakePolicies.preview, nothing)))
            }

        fun FakeServer.setUp(block: suspend (StateFlow<Any>, done: List<String?>) -> Unit) {
            val presenter = PolicySetupPresenter(client())
            val done = mutableListOf<String?>()
            val props = PolicySetupProps { done += it }
            present({ presenter.model(props) }) { block(it, done) }
        }

        test("the questions lead to a result that is only saved at the end") {
            val server = setupServer()
            server.setUp { models, done ->
                val first = models.awaitModel<PolicySetupModel.Question>()
                first.progressText shouldBe "Question 1 of 2"
                first.progress shouldBe 0.5f
                first.answers.map { it.isSelected } shouldContainExactly listOf(false, true, false)
                first.backText shouldBe "Skip for now"
                first.hasChanges shouldBe false
                first.answers.last().onSelect()
                val chosen = models.awaitModel<PolicySetupModel.Question> { it.answers.last().isSelected }
                chosen.hasChanges shouldBe true
                chosen.onNext()
                val second = models.awaitModel<PolicySetupModel.Question> { it.index == 1 }
                second.nextText shouldBe "Show the result"
                second.onNext()
                val result = models.awaitModel<PolicySetupModel.Result> { it.examples != null }
                result.summary shouldContainExactly listOf("both it is.", "cinema it is.")
                result.examples.shouldNotBeNull().map { it.labels to it.emptyText } shouldContainExactly
                    listOf(listOf("1080p WEB") to null, emptyList<String>() to "No release fits")
                result.examplesTitle shouldBe "With titles from your library"
                result.warning shouldBe "Changes that you have made to Movies and Shows before can be lost."
                server.count(HttpMethod.Post, SETUP) shouldBe 0
                result.onBack()
                models.awaitModel<PolicySetupModel.Question> { it.index == 1 }.onNext()
                val again = models.awaitModel<PolicySetupModel.Result>()
                again.examples.shouldNotBeNull()
                again.onSave()
                models.awaitModel<PolicySetupModel.Result> { done.isNotEmpty() }
                done shouldContainExactly listOf("Your policies are set up")
            }
            server.count(HttpMethod.Post, "$SETUP/preview") shouldBe 1
            server.sent<PolicySetupBody>(HttpMethod.Post, SETUP).single().answers shouldBe
                mapOf("picture" to "both", "sound" to "cinema")
        }

        test("made-up examples aren't called titles of the library") {
            val server = setupServer()
            val madeUp = PolicyPreview(releases = FakePolicies.preview.releases)
            server.answer("$SETUP/preview", PolicySetupResult(listOf(madeUp, madeUp, madeUp)))
            server.setUp { models, _ ->
                repeat(2) { index -> models.awaitModel<PolicySetupModel.Question> { it.index == index }.onNext() }
                val result = models.awaitModel<PolicySetupModel.Result> { it.examples != null }
                result.examplesTitle shouldBe "For example"
                result.examplesText shouldBe "Nothing is downloaded now. This is what it would pick."
                result.examples?.map { it.title } shouldBe listOf("A movie", "A show", "An anime")
            }
        }

        test("the first setup warns about profiles of an older version") {
            val server = setupServer()
            val old = FakePolicies.movies.run { PolicyInfo(id, name, policy, isOfOlderVersion = true) }
            server.answer(POLICIES, PoliciesResponse(listOf(old, FakePolicies.shows), items = FakePolicies.items))
            server.setUp { models, _ ->
                repeat(2) { index -> models.awaitModel<PolicySetupModel.Question> { it.index == index }.onNext() }
                models.awaitModel<PolicySetupModel.Result>().warning shouldBe "Changes that you have made to Movies before can be lost."
            }
        }

        test("the questions can be skipped, and saved without examples") {
            val server = setupServer()
            server.bodies.remove("$SETUP/preview")
            server.setUp { models, done ->
                models.awaitModel<PolicySetupModel.Question>().onBack()
                done shouldContainExactly listOf(null)
                models.awaitModel<PolicySetupModel.Question>().onNext()
                models.awaitModel<PolicySetupModel.Question> { it.index == 1 }.onNext()
                models.awaitModel<PolicySetupModel.Result> { it.examples?.isEmpty() == true }.onSave()
                models.awaitModel<PolicySetupModel.Result> { done.size == 2 }
            }
            server.count(HttpMethod.Post, SETUP) shouldBe 1
        }

        test("the result says why it wasn't saved, and older servers have no questions") {
            val server = setupServer()
            server.setUp { models, done ->
                repeat(2) { index -> models.awaitModel<PolicySetupModel.Question> { it.index == index }.onNext() }
                val result = models.awaitModel<PolicySetupModel.Result>()
                server.statuses[SETUP] = HttpStatusCode.InternalServerError
                result.onSave()
                models.awaitModel<PolicySetupModel.Result> { it.error != null && !it.isSaving }.error shouldBe
                    "Couldn't save the policies. Try again."
                done.shouldBeEmpty()
            }
            server.missing += SETUP
            server.setUp { models, _ -> models.awaitModel<PolicySetupModel.Unsupported>() }
        }

        // One title

        fun FakeServer.title(
            permission: Permission = Permission.ManageTorrents,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val presenter = TitlePolicyPresenter(client())
            session.writePermissions(setOf(permission))
            val props = TitlePolicyProps(MetadataId("show"))
            present({ Shown(presenter.model(props)) }, block)
        }

        suspend fun StateFlow<Any>.awaitTitle(isExpected: (TitlePolicyModel) -> Boolean = { true }): TitlePolicyModel =
            awaitModel<Shown<TitlePolicyModel>> { it.model?.let(isExpected) == true }.model.shouldNotBeNull()

        test("a person knows better what is anime, and which files can be replaced") {
            val server = FakeServer().apply { answer(TITLE, TitlePolicy(isAnimeByMetadata = true)) }
            server.title { models ->
                val model = models.awaitTitle()
                model.animeOptions.map { it.name } shouldContainExactly listOf("As recognized (anime)", "Anime", "Not anime")
                model.animeOptions.last().onSelect()
                models.awaitTitle { it.animeOptions.last().isSelected && !it.isSaving }
                server.answer(TITLE, TitlePolicy(isAnimeByMetadata = true, isAnime = false))
                models.awaitTitle().onReplaceOwnFiles(true)
                models.awaitTitle { it.replacesOwnFiles && !it.isSaving }
                server.statuses[TITLE] = HttpStatusCode.InternalServerError
                models.awaitTitle().onReplaceOwnFiles(false)
                val failed = models.awaitTitle { it.error != null && !it.isSaving }
                failed.replacesOwnFiles shouldBe true
            }
            val (anime, files) = server.sent<TitlePolicy>(HttpMethod.Put, TITLE)
            anime shouldBe TitlePolicy(isAnimeByMetadata = true, isAnime = false)
            files shouldBe TitlePolicy(isAnimeByMetadata = true, isAnime = false, replacesOwnFiles = true)
        }

        test("a change keeps what somebody else has decided meanwhile") {
            val server = FakeServer().apply { answer(TITLE, TitlePolicy(replacesOwnFiles = true)) }
            server.title { models ->
                val model = models.awaitTitle { it.replacesOwnFiles }
                server.answer(TITLE, TitlePolicy(replacesOwnFiles = false))
                model.animeOptions.last().onSelect()
                models.awaitTitle { it.animeOptions.last().isSelected && !it.isSaving }.replacesOwnFiles shouldBe false
            }
            server.sent<TitlePolicy>(HttpMethod.Put, TITLE).single() shouldBe TitlePolicy(isAnime = false, replacesOwnFiles = false)
        }

        test("nothing is shown for titles that aren't wanted and other users") {
            val server = FakeServer().apply { missing += TITLE }
            server.title { models ->
                delay(1.seconds)
                models.awaitModel<Shown<TitlePolicyModel>>().model.shouldBeNull()
            }
            val other = FakeServer().apply { answer(TITLE, TitlePolicy()) }
            other.title(Permission.ViewCollection) { models ->
                delay(1.seconds)
                models.awaitModel<Shown<TitlePolicyModel>>().model.shouldBeNull()
            }
            other.requests.none { it.url.encodedPath == TITLE } shouldBe true
        }

        // A season

        val one = MetadataId("1")
        val two = MetadataId("2")
        val three = MetadataId("3")
        val four = MetadataId("4")
        val now = Instant.parse("2026-12-30T12:00:00Z")

        fun season(
            group: String? = "FOX",
            number: Int = 2,
        ) = SeasonGroup(
            season = number,
            group = group,
            labels = listOf("1080p WEB", "H.264"),
            usualDelayMinutes = 120,
            learnedFromEpisode = 1,
            episodes = listOf(
                EpisodeGroup(one, "FOX"),
                EpisodeGroup(two, "OWL", searchesUntil = Instant.parse("2027-01-29T12:00:00Z")),
                EpisodeGroup(three, "fox", replacedAt = now - 3.days, replacedGroup = "OWL"),
            ),
            otherGroups = listOf("OWL", "fox", "LYNX"),
        )

        fun version(
            id: String,
            group: SeasonGroup = season(),
        ) = SeasonGroupVersion(WantedVersionId(id), LibraryId("tv"), label = id, group = group)

        test("each episode says what happens with its group") {
            val suggestion = WantedSuggestion(ReleaseSearchId("s"), "Winter.Bakery.S02E05.1080p.WEB-DL-LYNX", foundAt = now)
            val waiting = WantedStatus(WantedState.WAITING, suggestion = suggestion, waitsUntil = now + 6.minutes)
            val unnamed = WantedSuggestion(ReleaseSearchId("s"), "Winter.Bakery.S02E06.1080p.WEB-DL", foundAt = now)
            val five = MetadataId("5")
            val six = MetadataId("6")
            val statuses = mapOf(
                four to waiting,
                five to WantedStatus(null, suggestion = unnamed, waitsUntil = now + 6.minutes),
                // For its language.
                six to waiting,
            )
            val waits = listOf(EpisodeGroup(four, null, waitsForGroup = true), EpisodeGroup(five, null, waitsForGroup = true))
            val season = season().run { SeasonGroup(season, group, episodes = episodes + waits + EpisodeGroup(six, null)) }
            val episodes = season.episodeModels(statuses, now, TimeZone.UTC)
            episodes.keys shouldBe setOf(one, two, three, four, five)
            episodes[five]?.text shouldBe "Waiting for FOX, 6 minutes left."
            episodes[one]?.text.shouldBeNull()
            episodes[two]?.text shouldBe "looking for FOX until January 29, 2027"
            episodes[two]?.isPending shouldBe true
            episodes[three]?.text shouldBe "replaced OWL on Sunday"
            episodes[three]?.isPending shouldBe false
            episodes[four]?.text shouldBe "Waiting for FOX, 6 minutes left. Then LYNX is taken."
        }

        test("a season describes its group") {
            season().describe() shouldBe
                "1080p WEB, H.264. Learned from episode 1. Its releases usually come on the day an episode airs."
            // Counted from midnight, as only the day is known.
            val delays = listOf(1_020 to "on the day", 1_500 to "the day after", 4_400 to "3 days after")
            for ((minutes, text) in delays) {
                SeasonGroup(2, "FOX", usualDelayMinutes = minutes).describe() shouldBe "Its releases usually come $text an episode airs."
            }
            SeasonGroup(2, "FOX", isChosen = true).describe() shouldBe "You chose this group."
            SeasonGroup(2).describe() shouldBe "The first download of this season decides which group is followed."
        }

        fun FakeServer.group(block: suspend (StateFlow<Any>) -> Unit) {
            val presenter = SeasonGroupPresenter(client())
            session.writePermissions(setOf(Permission.ManageTorrents))
            val props = SeasonGroupProps(MetadataId("show"), season = 2)
            present({ Shown(presenter.model(props)) }, block)
        }

        suspend fun StateFlow<Any>.awaitGroups(isExpected: (SeasonGroupsModel) -> Boolean = { true }): SeasonGroupsModel =
            awaitModel<Shown<SeasonGroupsModel>> { it.model?.let(isExpected) == true }.model.shouldNotBeNull()

        test("the time that is left goes on without news from the server") {
            runTest {
                val clock = object : Clock {
                    override fun now() = Instant.fromEpochMilliseconds(testScheduler.currentTime)
                }
                val end = clock.now() + 1.minutes + 2.seconds
                val times = backgroundScope.launchMolecule(RecompositionMode.Immediate) { currentTime(listOf(end), clock) }
                val seen = listOf(1.seconds, 3.seconds, 2.minutes).map { wait ->
                    delay(wait)
                    ceil((end - times.value) / 1.minutes).toInt()
                }
                seen shouldContainExactly listOf(2, 1, 0)
            }
        }

        test("a search for the group ends without news from the server") {
            val end = Clock.System.now() + 2.seconds
            val group = SeasonGroup(2, "FOX", episodes = listOf(EpisodeGroup(two, "OWL", searchesUntil = end)))
            val server = FakeServer().apply { answer(GROUPS, SeasonGroupsResponse(listOf(version("v", group)))) }
            server.group { models ->
                fun SeasonGroupsModel.episode() = versions.single().episodes[two]
                val searching = models.awaitGroups { it.episode()?.isPending == true }.episode()
                searching?.text.orEmpty().startsWith("looking for FOX until ") shouldBe true
                // Only the delays are virtual.
                Thread.sleep((end - Clock.System.now()).inWholeMilliseconds.coerceAtLeast(0) + 10)
                models
                    .awaitGroups { it.episode()?.isPending == false }
                    .episode()
                    ?.text
                    .shouldBeNull()
            }
        }

        test("versions without a label are told apart by their library") {
            fun unnamed(
                id: String,
                library: String,
            ) = SeasonGroupVersion(WantedVersionId(id), LibraryId(library), group = season())
            val server = FakeServer().apply { answer(GROUPS, SeasonGroupsResponse(listOf(unnamed("v", "tv"), unnamed("w", "4k")))) }
            server.group { models ->
                val first = models.awaitGroups().versions
                first.map { it.label } shouldContainExactly listOf("Version 1", "Version 2")
                first.map { it.episodes.size } shouldContainExactly listOf(3, 3)
            }
            val libraries = listOf("tv" to "Shows", "4k" to "Shows in 4K").map { (id, name) ->
                DownloadLibrary(LibraryId(id), name, MediaKind.TV, isSetUp = true)
            }
            server.answer("/api/acquisitions/libraries", DownloadLibrariesResponse(libraries))
            server.group { models ->
                val versions = models.awaitGroups { it.versions.first().label == "Shows" }.versions
                versions.last().label shouldBe "Shows in 4K"
                versions
                    .last()
                    .replace
                    ?.onRun
                    ?.invoke()
                val asked = models.awaitGroups { it.versions.last().question != null }.versions.last()
                asked.question?.text shouldBe
                    "Only for Shows in 4K. AnyStream looks for releases of FOX. Your files stay until a new one " +
                    "is there, and then go to the recycle bin."
            }
        }

        test("another group can be followed, or learned again") {
            val server = FakeServer().apply {
                answer(GROUPS, SeasonGroupsResponse(listOf(version("v"), version("v", season(number = 1)))))
                bodies[GROUP] = { "" }
            }
            server.group { models ->
                val season = models.awaitGroups().versions.single()
                season.label.shouldBeNull()
                season.title shouldBe "Following FOX"
                season.options.map { it.name to it.isSelected } shouldContainExactly listOf(
                    "FOX" to true,
                    "OWL" to false,
                    "LYNX" to false,
                    "Decide with the next download" to false,
                )
                server.answer(GROUPS, SeasonGroupsResponse(listOf(version("v", season("OWL")))))
                season.options[1].onSelect()
                val changed = models.awaitGroups { it.feedback.message != null }
                changed.feedback.message shouldBe "Following OWL"
                changed.versions.single().title shouldBe "Following OWL"
                changed.versions
                    .single()
                    .options
                    .last()
                    .onSelect()
                models
                    .awaitGroups {
                        it.feedback.message?.startsWith(
                            "The next download",
                        ) == true
                    }.versions
                    .single()
                    .onEnterGroup(" HERON ")
                models.awaitGroups { it.feedback.message == "Following HERON" }
            }
            server.sent<ChooseGroupBody>(HttpMethod.Put, GROUP).map { it.group } shouldContainExactly listOf("OWL", null, "HERON")
        }

        test("episodes of other groups are replaced after a question") {
            val server = FakeServer().apply {
                answer(GROUPS, SeasonGroupsResponse(listOf(version("v"), version("w"))))
                bodies["$GROUP/replace"] = { "" }
            }
            server.group { models ->
                val both = models.awaitGroups()
                both.versions.map { it.label } shouldContainExactly listOf("v", "w")
                both.versions
                    .first()
                    .replace
                    ?.onRun
                    ?.invoke()
                val asked = models.awaitGroups { it.versions.first().question != null }
                asked.versions
                    .last()
                    .question
                    .shouldBeNull()
                val question = asked.versions
                    .first()
                    .question
                    .shouldNotBeNull()
                question.title shouldBe "Replace 1 episode of another group?"
                server.count(HttpMethod.Post, "$GROUP/replace") shouldBe 0
                question.onConfirm()
                models.awaitGroups { it.feedback.message == "Looking for releases of FOX" && it.versions.first().question == null }
            }
            server.count(HttpMethod.Post, "$GROUP/replace") shouldBe 1
        }

        test("episodes that a person has picked aren't offered") {
            val picked = EpisodeGroup(two, "OWL", canBeReplaced = false)

            fun server(vararg others: EpisodeGroup) =
                FakeServer().apply {
                    val group = SeasonGroup(2, "FOX", episodes = listOf(EpisodeGroup(one, "FOX"), picked) + others)
                    answer(GROUPS, SeasonGroupsResponse(listOf(version("v", group))))
                }
            server().group { models ->
                models
                    .awaitGroups()
                    .versions
                    .single()
                    .replace
                    .shouldBeNull()
            }
            server(EpisodeGroup(three, "LYNX")).group { models ->
                models
                    .awaitGroups()
                    .versions
                    .single()
                    .replace
                    ?.onRun
                    ?.invoke()
                val asked = models.awaitGroups { it.versions.single().question != null }
                asked.versions
                    .single()
                    .question
                    ?.title shouldBe "Replace 1 episode of another group?"
            }
        }

        test("a group is only shown as long as it matters") {
            fun isShown(
                group: String?,
                isMonitored: Boolean,
                isComplete: Boolean,
            ): Boolean {
                val season = SeasonGroup(2, group, isComplete = isComplete)
                val version = SeasonGroupVersion(WantedVersionId("v"), LibraryId("tv"), group = season, isMonitored = isMonitored)
                val server = FakeServer().apply { answer(GROUPS, SeasonGroupsResponse(listOf(version))) }
                var result = false
                server.group { models ->
                    result = models
                        .awaitGroups()
                        .versions
                        .single()
                        .isShown
                }
                return result
            }
            isShown(group = null, isMonitored = true, isComplete = false) shouldBe true
            isShown(group = null, isMonitored = true, isComplete = true) shouldBe false
            isShown(group = "FOX", isMonitored = true, isComplete = true) shouldBe true
            isShown(group = "FOX", isMonitored = false, isComplete = false) shouldBe false
        }

        test("a season without a group, and one of an older server") {
            val server = FakeServer().apply { answer(GROUPS, SeasonGroupsResponse(listOf(version("v", season(group = null))))) }
            server.group { models ->
                val season = models.awaitGroups().versions.single()
                season.title shouldBe "No group yet"
                season.changeLabel shouldBe "Choose group"
                season.isShown shouldBe true
                season.buttonText shouldBe "No group yet"
                season.replace.shouldBeNull()
                season.options.last().isSelected shouldBe true
            }
            server.missing += GROUPS
            server.group { models ->
                delay(1.seconds)
                models.awaitModel<Shown<SeasonGroupsModel>>().model.shouldBeNull()
            }
        }
    })
