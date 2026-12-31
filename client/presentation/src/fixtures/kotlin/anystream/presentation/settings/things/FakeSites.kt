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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.api.CatalogSite
import anystream.models.api.ReleaseFileChoice
import anystream.models.api.ReleaseFileOption
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProviderStatus
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingOption
import anystream.models.api.SiteAccess
import anystream.models.api.SiteCatalog
import anystream.models.api.SiteCredential
import anystream.models.api.SiteRoute
import anystream.models.api.SiteSignIn
import anystream.presentation.releases.ReleaseFileChoiceModel
import anystream.presentation.releases.ReleaseFileModel
import anystream.presentation.releases.ReleaseLink
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFeedback
import kotlin.time.Instant

/** Sites that don't exist, with one of everything: what a server answers, and what the clients draw. */
object FakeSites {
    private val WATCH = listOf(SearchCategory.MOVIES, SearchCategory.SHOWS)

    fun signIn(vararg fields: SiteCredential) = SiteSignIn(fields.map { it.name })

    fun route(
        id: String,
        name: String = id,
        protocol: DownloadProtocol = DownloadProtocol.TORRENT,
        addresses: List<String> = listOf("https://$id.test"),
        access: SiteAccess = SiteAccess.PUBLIC,
        languages: List<String> = listOf("en"),
        categories: List<SearchCategory> = WATCH,
        signIns: List<SiteSignIn> = listOf(signIn()),
        optionalFields: List<SiteCredential> = emptyList(),
        needsThanks: Boolean = false,
        needsThanksComment: Boolean = false,
        problem: String? = null,
    ) = SiteRoute(
        id = id,
        name = name,
        protocol = protocol,
        addresses = addresses,
        access = access.name,
        languages = languages,
        categories = categories.map { it.name },
        signIns = signIns,
        optionalFields = optionalFields.map { it.name },
        needsThanks = needsThanks,
        needsThanksComment = needsThanksComment,
        problem = problem,
    )

    /** Anybody can use it. */
    val bay = CatalogSite("bay", "Amber Bay", listOf(route("bay", addresses = listOf("https://bay.test", "https://bay-two.test"))))

    /** Only an API key. */
    val nordzb = CatalogSite(
        id = "nordzb",
        name = "Nordzb",
        routes = listOf(
            route(
                "nordzb",
                protocol = DownloadProtocol.USENET,
                access = SiteAccess.PRIVATE,
                languages = listOf("en", "de"),
                categories = WATCH + SearchCategory.BOOKS,
                signIns = listOf(signIn(SiteCredential.API_KEY)),
            ),
        ),
        aliases = listOf("North Index"),
    )

    /** Two ways to connect, and the second one has two ways to sign in. */
    val twin = CatalogSite(
        id = "twin",
        name = "Twin Harbor",
        routes = listOf(
            route(
                "twin-api",
                name = "API",
                addresses = listOf("https://twin.test"),
                access = SiteAccess.PRIVATE,
                languages = listOf("fr"),
                signIns = listOf(signIn(SiteCredential.API_KEY, SiteCredential.PASSKEY)),
            ),
            route(
                "twin-html",
                name = "Pages of the site",
                addresses = listOf("https://twin.test", "https://twin-mirror.test"),
                access = SiteAccess.PRIVATE,
                languages = listOf("fr"),
                signIns = listOf(signIn(SiteCredential.USERNAME, SiteCredential.PASSWORD), signIn(SiteCredential.COOKIES)),
                optionalFields = listOf(SiteCredential.PIN),
            ),
        ),
    )

    /** Wants thanks before a download. */
    val kindred = CatalogSite(
        id = "kindred",
        name = "Kindred",
        routes = listOf(
            route(
                "kindred",
                access = SiteAccess.SEMI_PRIVATE,
                languages = listOf("es"),
                signIns = listOf(signIn(SiteCredential.COOKIES, SiteCredential.CSRF_TOKEN)),
                needsThanks = true,
                needsThanksComment = true,
            ),
        ),
    )

    /** Without https. */
    val plain = CatalogSite(
        id = "plain",
        name = "Plainfield",
        routes = listOf(
            route(
                "plain",
                addresses = listOf("http://plain.test"),
                access = SiteAccess.PRIVATE,
                languages = listOf("sv"),
                signIns = listOf(signIn(SiteCredential.USERNAME, SiteCredential.PASSWORD)),
            ),
        ),
    )
    val tongari = CatalogSite(
        id = "tongari",
        name = "Tongari",
        routes = listOf(route("tongari", languages = listOf("ja"), categories = listOf(SearchCategory.ANIME))),
    )
    val velvet = CatalogSite("velvet", "Velvet", listOf(route("velvet", categories = listOf(SearchCategory.ADULT))))

    /** Can't be added. */
    val wall = CatalogSite(
        id = "wall",
        name = "High Wall",
        routes = listOf(route("wall", problem = "The site only lets browsers in.")),
    )

    val catalog = SiteCatalog(listOf(bay, wall, kindred, nordzb, plain, tongari, twin, velvet))

    /** As many as there really are. */
    fun many(count: Int = 640) =
        SiteCatalog(
            List(count) { index ->
                val id = "site-${index.toString().padStart(3, '0')}"
                val needsKey = index % 3 == 0
                CatalogSite(
                    id = id,
                    name = "Site ${index.toString().padStart(3, '0')}",
                    routes = listOf(
                        route(
                            id,
                            protocol = if (index % 5 == 0) DownloadProtocol.USENET else DownloadProtocol.TORRENT,
                            languages = listOf(listOf("en", "fr", "de", "pl")[index % 4]),
                            categories = if (index % 10 == 9) listOf(SearchCategory.ANIME) else WATCH,
                            signIns = listOf(if (needsKey) signIn(SiteCredential.API_KEY) else signIn()),
                        ),
                    ),
                )
            },
        )

    fun account(
        site: CatalogSite,
        route: SiteRoute = site.routes.first(),
        id: String = route.id,
        settings: ReleaseProviderSettings = ReleaseProviderSettings(isEnabled = true),
        saved: List<SiteCredential> = route.signIns
            .first()
            .fields
            .map(SiteCredential::valueOf),
        name: String = settings.name ?: site.name,
        status: ReleaseProviderStatus = ReleaseProviderStatus(),
        isKeyUnreadable: Boolean = false,
        /** Null for an older server. */
        siteName: String? = site.name,
    ) = ReleaseProviderInfo(
        id = ReleaseProviderId(id),
        name = name,
        protocol = route.protocol,
        addresses = route.addresses,
        needsKey = route.signIns.all { SiteCredential.API_KEY.name in it.fields },
        categories = route.categories,
        settings = settings,
        hasKey = SiteCredential.API_KEY in saved,
        isKeyUnreadable = isKeyUnreadable,
        status = status,
        route = route,
        siteId = site.id,
        siteName = siteName,
        savedFields = saved.map { it.name },
    )

    /** The server doesn't know it anymore. */
    val gone = ReleaseProviderInfo(
        id = ReleaseProviderId("gone"),
        name = "Old Lantern",
        protocol = null,
        settings = ReleaseProviderSettings(isEnabled = true),
        isGone = true,
    )

    private val refused = ReleaseProviderStatus(
        problem = ProviderProblem.LOGIN_REFUSED,
        failedAt = Instant.fromEpochSeconds(1_700_000_000),
        needsAttention = true,
    )

    /** What was added: one that works, two accounts, one that is off, one with a problem, one without thanks and one that is gone. */
    val accounts = listOf(
        account(bay),
        account(nordzb),
        account(nordzb, id = "67a1c0ffee", settings = ReleaseProviderSettings(name = "Nordzb of Kim")),
        account(twin, twin.routes.last(), status = refused),
        account(kindred),
        gone,
    )

    /** For `/api/release-providers`. The one for `/api/release-providers/catalog` is [catalog]. */
    val response = ReleaseProvidersResponse(accounts)

    /** For the start of a download, with the status 409. */
    val files = ReleaseFileChoice(
        listOf(
            ReleaseFileOption("a", "Varnholm.2020.1080p.WEB-DL-FOX", 4_000_000_000),
            ReleaseFileOption("b", "Varnholm.2020.2160p.WEB-DL-FOX", 16_000_000_000),
            ReleaseFileOption("c", "Varnholm.2020.Extras-FOX"),
        ),
    )

    fun fileChoice(
        onChoose: (fileId: String) -> Unit = {},
        onDismiss: () -> Unit = {},
    ) = ReleaseFileChoiceModel(
        title = "Which file?",
        text = "There are 3 files for Varnholm.2020-FOX. Choose the one to download.",
        files = files.files.map { file ->
            val size = file.sizeBytes?.let { "${it / 1_000_000_000}.0 GB" }
            ReleaseFileModel(file.id, file.title, size) { onChoose(file.id) }
        },
        onDismiss = onDismiss,
        links = listOf(ReleaseLink("Kindred", "https://kindred.test/varnholm")),
    )

    /** One that needs an account, one that doesn't, one that is added twice and one that can't be added. */
    fun items(onChoose: (siteId: String) -> Unit = {}) =
        listOf(
            item("bay", "Amber Bay", "Torrents · Movies, shows", "English", added = "Added", onChoose = onChoose),
            item("kindred", "Kindred", "Torrents · Movies, shows", "Spanish", needsAccount = true, onChoose = onChoose),
            item(
                "nordzb",
                "Nordzb",
                "Usenet · Movies, shows, books",
                "English, German",
                needsAccount = true,
                added = "2 accounts added",
                onChoose = onChoose,
            ),
            item("twin", "Twin Harbor", "Torrents · Movies, shows", "French", needsAccount = true, onChoose = onChoose),
            item("wall", "High Wall", "Torrents · Movies, shows", null, problem = "The site only lets browsers in.", onChoose = onChoose),
        )

    fun item(
        id: String,
        name: String,
        text: String,
        languages: String?,
        needsAccount: Boolean = false,
        added: String? = null,
        problem: String? = null,
        onChoose: (siteId: String) -> Unit = {},
    ) = SiteItemModel(
        id = id,
        name = name,
        text = text,
        languages = languages,
        account = if (needsAccount) "Account needed" else "No account",
        needsAccount = needsAccount,
        added = added,
        problem = problem,
        onChoose = if (problem == null) ({ onChoose(id) }) else null,
    )

    fun filters(onSelect: (id: String, value: String) -> Unit = { _, _ -> }) =
        listOf(
            filter("protocol", "Type", listOf("" to "Torrents and Usenet", "TORRENT" to "Torrents", "USENET" to "Usenet"), onSelect),
            filter(
                "content",
                "Content",
                listOf("WATCH" to "Movies and shows", "ANIME" to "Anime", "BOOKS" to "Books and audiobooks", "ALL" to "Everything"),
                onSelect,
            ),
            filter("language", "Language", listOf("" to "Any language", "en" to "English", "fr" to "French"), onSelect),
        )

    private fun filter(
        id: String,
        title: String,
        options: List<Pair<String, String>>,
        onSelect: (id: String, value: String) -> Unit,
    ) = SiteFilterModel(
        id = id,
        title = title,
        options = options.map { (value, label) -> SettingOption(value, label) },
        selected = options.first().first,
        isChanged = false,
        onSelect = { onSelect(id, it) },
    )

    fun search(
        sites: List<SiteItemModel>? = items(),
        text: String = "",
        moreText: String? = null,
        empty: EmptySites? = null,
        failure: String? = null,
        filters: List<SiteFilterModel> = filters(),
        isWithoutAccount: Boolean = false,
        onTextChange: (String) -> Unit = {},
        onWithoutAccount: (Boolean) -> Unit = {},
        onRetry: (() -> Unit)? = null,
    ) = SiteSearchModel(
        text = text,
        hint = "Search sites",
        onTextChange = onTextChange,
        filters = filters,
        withoutAccount = SiteSwitchModel("No account needed", isWithoutAccount, onWithoutAccount),
        sites = sites,
        moreText = moreText,
        countText = when {
            sites == null -> ""
            sites.isEmpty() -> "No sites found"
            else -> "${sites.size} sites"
        },
        empty = empty,
        failure = failure,
        onRetry = onRetry,
    )

    val loading = search(sites = null, filters = emptyList())
    val failed = search(sites = null, filters = emptyList(), failure = "The sites couldn't be loaded. Try again.", onRetry = {})
    val nothing = search(
        sites = emptyList(),
        text = "tongari",
        empty = EmptySites("No sites found", "No site matches the filters.", "Show 1 other site") {},
    )
    val cut = search(moreText = "50 of 312 sites. Search to find more.")

    /** Everything that the form of a site can ask for, although no site needs all of it. */
    val rows = listOf(
        FakeThings.row(
            "connection",
            "Connection",
            SettingControl.Choice(
                listOf(SettingOption("twin-api", "API"), SettingOption("twin-html", "Pages of the site")),
                selected = "twin-html",
                examples = mapOf(
                    "twin-api" to "Torrents · Movies, shows · Needs an account: API key and passkey",
                    "twin-html" to "Torrents · Movies, shows · Needs an account: username and password, or cookies",
                ),
            ),
            "Pages of the site",
            help = "How your server connects to the site. Keep the first one if you aren't sure.",
        ),
        FakeThings.row(
            "sign-in.twin-html",
            "Sign in with",
            SettingControl.Choice(listOf(SettingOption("0", "Username and password"), SettingOption("1", "Cookies")), selected = "0"),
            "Username and password",
        ),
        FakeThings.row("username", "Username", SettingControl.Text("kim", null), "kim", kind = FieldKind.USERNAME, isRequired = true),
        secret("password", "Password"),
        secret("key", "API key", help = "You find it in your Twin Harbor account."),
        secret("passkey", "Passkey", help = "The personal key of your downloads."),
        secret("cookies", "Cookies", help = "Copy them from a browser where you're signed in, like \"uid=123; pass=abc\"."),
        secret("csrf-token", "CSRF token"),
        FakeThings.row("user-agent", "User agent", SettingControl.Text("", null), ""),
        FakeThings.row(
            "address.twin-html",
            "Address",
            SettingControl.Choice(
                listOf(SettingOption("http://twin.test", "twin.test (not encrypted)"), SettingOption("other", "Other address")),
                selected = "http://twin.test",
            ),
            "twin.test",
        ),
        FakeThings.row(
            "not-encrypted",
            "Not encrypted",
            SettingControl.Info("This address doesn't use https, so others on the way to the site could read what you sign in with."),
            null,
        ),
        FakeThings.row("pin", "Two-factor code", SettingControl.Text("", null), "", help = "The current code of your authenticator app."),
        FakeThings.row("name", "Name", SettingControl.Text("", "Twin Harbor 2"), "", maxLength = 64),
    )

    private fun secret(
        id: String,
        title: String,
        help: String? = null,
    ) = FakeThings.row(
        id,
        title,
        SettingControl.Secret(isSaved = false, entered = "", isRemoved = false),
        "Not set",
        help,
        isRequired = true,
    )

    fun form(
        title: String = "Add Twin Harbor",
        problem: StepProblem? = null,
        testResult: SettingActionResult? = null,
        onAdd: () -> Unit = {},
        onSkip: () -> Unit = {},
        onBack: () -> Unit = {},
        onClose: () -> Unit = {},
    ) = StepsModel(
        title = title,
        index = 0,
        count = 1,
        form = FakeThings.form(title, rows, onSave = onAdd, onDismiss = onClose, testResult = testResult),
        mainText = "Add site",
        problem = problem,
        onSolve = null,
        onSkip = onSkip.takeIf { problem?.skipText != null },
        isSingleChoice = false,
        onBack = onBack,
        onClose = onClose,
        end = null,
    )

    /** After "Add site" when the test before it has failed. */
    val refusedForm = form(problem = StepProblem("The site refused the username or password.", skipText = "Add anyway"))
    val testedForm = form(testResult = SettingActionResult(isSuccessful = true, "Twin Harbor works."))

    fun model(
        search: SiteSearchModel = search(),
        form: StepsModel? = null,
        onClose: () -> Unit = {},
    ) = AddSiteModel(title = "Add a site", search = search, form = form, onClose = onClose)

    /** Of a server where nobody has added a site. */
    val emptyList = ThingsModel(
        items = emptyList(),
        hasFailed = false,
        emptyTitle = "No sites yet",
        emptyText = "Add the sites that your server searches for movies and shows.",
        add = FakeThings.action("add", "Add a site"),
        onRetry = {},
    )

    val list = emptyList.copy(
        items = listOf(
            thing("bay", "Amber Bay", "Torrents · Movies, shows"),
            thing("nordzb", "Nordzb", "Usenet · Movies, shows, books"),
            thing("67a1c0ffee", "Nordzb of Kim", "nordzb.test · Usenet · Movies, shows, books · Off", ThingState.OFF),
            thing(
                "twin-html",
                "Twin Harbor",
                "The site refused the username or password · If your account asks for a two-factor code, enter a new one",
                ThingState.WARNING,
            ),
            thing("kindred", "Kindred", "Torrents · Movies, shows · Only searched, as thanks are off"),
            thing("gone", "Old Lantern", "Your server doesn't support this site anymore. It can only be removed.", ThingState.WARNING),
        ),
    )

    private fun thing(
        id: String,
        title: String,
        text: String,
        state: ThingState = ThingState.NORMAL,
    ) = ThingItem(id, title, text, state, icon = "site", actions = listOf(FakeThings.action("remove", "Remove site", isDangerous = true)))
}

/**
 * Remembers what is added and removed, without a server. The search finds sites by their name, "Add site" adds the chosen one, and
 * its page can only remove it.
 */
class FakeSitesPresenter(
    private val start: ThingsModel = FakeSites.emptyList,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        var items by remember { mutableStateOf(start.items.orEmpty()) }
        var feedback by remember { mutableStateOf<SettingFeedback?>(null) }

        fun tell(text: String) {
            feedback = SettingFeedback(text) { feedback = null }
        }
        return start.copy(
            items = items,
            add = FakeThings.action("add", "Add a site") { props.onOpen(NEW_THING) },
            open = items.find { it.id == props.openId }?.let { item ->
                page(item) {
                    items -= item
                    tell("${item.title} was removed")
                    props.onClose()
                }
            },
            addSite = if (props.openId != NEW_THING) {
                null
            } else {
                addSite(props.onClose) { site ->
                    items = items.filter { it.id != site.id } + ThingItem(site.id, site.name, site.text, icon = "site")
                    tell("${site.name} was added")
                    props.onClose()
                }
            },
            feedback = feedback,
        )
    }

    @Composable
    private fun page(
        item: ThingItem,
        onRemove: () -> Unit,
    ): ThingPage {
        var isAsked by remember(item.id) { mutableStateOf(false) }
        val remove = FakeThings.action("remove", "Remove site", isDangerous = true) { isAsked = true }
        return ThingPage(
            id = item.id,
            title = item.title,
            text = item.text,
            icon = item.icon,
            groups = listOf(ThingGroup(title = null, help = null, rows = listOf(ThingRow.Run(remove)))),
            question = if (isAsked) {
                ThingQuestion(
                    title = "Remove ${item.title}?",
                    text = "Its settings and what you sign in with are deleted. Downloads and the files in your libraries stay.",
                    confirm = "Remove",
                    onConfirm = onRemove,
                    onDismiss = { isAsked = false },
                )
            } else {
                null
            },
            actions = listOf(remove),
        )
    }

    @Composable
    private fun addSite(
        onClose: () -> Unit,
        onAdd: (SiteItemModel) -> Unit,
    ): AddSiteModel {
        var text by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf<String?>(null) }
        val sites = FakeSites.items { chosen = it }
        val found = sites.filter { it.name.contains(text, ignoreCase = true) }
        val empty = EmptySites("No sites found", "Try another name.", null, null).takeIf { found.isEmpty() }
        return FakeSites.model(
            search = FakeSites.search(found, text, empty = empty, onTextChange = { text = it }),
            form = sites.find { it.id == chosen }?.let { site ->
                FakeSites.form("Add ${site.name}", onAdd = { onAdd(site) }, onBack = { chosen = null }, onClose = onClose)
            },
            onClose = onClose,
        )
    }
}
