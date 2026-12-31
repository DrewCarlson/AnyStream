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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsAnswer
import anystream.client.findNumberStyle
import anystream.models.DownloadProtocol
import anystream.models.api.CatalogSite
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.NumberStyle
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingOption
import anystream.models.api.SettingValue
import anystream.models.api.SiteCredential
import anystream.models.api.SiteRoute
import anystream.presentation.account.count
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.toProblem
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

private const val ROUTE = "connection"
private const val LANGUAGE_FILTER = "language"
private const val ADD_ANYWAY = "Add anyway"
private const val OLDER_SERVER = "Update your server to add sites."
private const val LOADING_FAILED = "The sites couldn't be loaded. Try again."

/** The catalog, kept while the list of sites is shown, so that it's loaded once and only when somebody wants to add one. */
@Stable
class SiteCatalogState {
    internal var index by mutableStateOf<SiteIndex?>(null)
    internal var isOlderServer by mutableStateOf(false)
}

data class AddSiteProps(
    val catalog: SiteCatalogState,
    /** Those that are there already. */
    val added: List<ReleaseProviderInfo>,
    /** It was added. [onClose] follows, unless the person has closed everything already. */
    val onAdded: (ReleaseProviderInfo) -> Unit,
    val onClose: () -> Unit,
    /** Gets why it failed when the user has closed everything meanwhile. */
    val onLateProblem: (String) -> Unit = {},
    val numbers: NumberStyle = findNumberStyle(),
)

/**
 * Finds a site and adds it. A dialog on large screens, else a page.
 *
 * There are two steps: the [search] with its list, and the [form] of the chosen site in its place.
 */
class AddSiteModel(
    /** Of the first step: "Add a site". The second one has the name of the site in [StepsModel.title]. */
    val title: String,
    /** Stays the same while the form is open, so that going back leads to the same list. */
    val search: SiteSearchModel,
    /**
     * Null until a site is chosen. It is a single step with all fields, so it can be drawn like every other thing that is added:
     * [StepsModel.form] has the rows, the result of the test and "Test" as its onTest, [StepsModel.mainText] is "Add site", and
     * [StepsModel.problem] with [StepsModel.onSkip] is what speaks against adding it, with "Add anyway". [StepsModel.onBack] leads
     * to the [search].
     */
    val form: StepsModel?,
    /** Closes everything. Ask first when [StepsModel.isUnsaved]. */
    val onClose: () -> Unit,
) : ScreenModel

class SiteSearchModel(
    /** What is searched. The field has the focus when the search opens. */
    val text: String,
    /** In the empty field. */
    val hint: String,
    val onTextChange: (String) -> Unit,
    /** Kind of download, content and language. Those without a choice are left out. */
    val filters: List<SiteFilterModel>,
    /** "No account needed", a switch or chip. */
    val withoutAccount: SiteSwitchModel,
    /** Null while loading, and when there is a [failure]. At most 50. */
    val sites: List<SiteItemModel>?,
    /** Below the last one, like "50 of 312 sites. Search to find more." Null when all are shown. */
    val moreText: String?,
    /** How many were found, like "12 sites". For screen readers, after each change. Empty while there is nothing to count. */
    val countText: String,
    /** In place of the sites when none is found. */
    val empty: EmptySites?,
    /** Why there is nothing to choose from. */
    val failure: String?,
    /** Null when trying again doesn't help. */
    val onRetry: (() -> Unit)?,
)

/** A select, or a row of chips. */
class SiteFilterModel(
    val id: String,
    /** Like "Content". */
    val title: String,
    /** With the one that leaves everything. */
    val options: List<SettingOption>,
    /** The value of one of the [options]. */
    val selected: String,
    /** Whether it is another one than at first. */
    val isChanged: Boolean,
    val onSelect: (value: String) -> Unit,
)

class SiteSwitchModel(
    val title: String,
    val isOn: Boolean,
    val onChange: (Boolean) -> Unit,
)

class SiteItemModel(
    /** Of the site, for keys of lists. */
    val id: String,
    val name: String,
    /** Like "Torrents · Movies, shows". */
    val text: String,
    /** Like "French, English", null when nobody knows. */
    val languages: String?,
    /** "Account needed" or "No account". */
    val account: String,
    val needsAccount: Boolean,
    /** "Added" or "2 accounts added", null for others. It can still be chosen to add another account. */
    val added: String?,
    /** Why it can't be added. */
    val problem: String?,
    /** Opens the form. Null when it can't be added. */
    val onChoose: (() -> Unit)?,
)

class EmptySites(
    val title: String,
    val text: String?,
    /** Of the button for [onShowAll], like "Show 3 other sites". */
    val showAll: String?,
    /** Removes the filters and keeps the text. Null when that doesn't find anything either. */
    val onShowAll: (() -> Unit)?,
)

/** What was chosen from the list. */
private class ChosenSite(
    val site: CatalogSite,
    /** The first choice. */
    val route: SiteRoute,
    val accountCount: Int,
)

@SingleIn(AppScope::class)
@Inject
class AddSitePresenter(
    private val client: AnyStreamClient,
    private val steps: StepsPresenter,
) : Presenter<AddSiteProps, AddSiteModel> {
    @Composable
    override fun model(props: AddSiteProps): AddSiteModel {
        val catalog = props.catalog
        var failure by remember { mutableStateOf<String?>(null) }
        var loads by remember { mutableIntStateOf(0) }
        LaunchedEffect(loads) {
            if (catalog.index != null) return@LaunchedEffect
            failure = null
            try {
                val loaded = client.releaseProviders.getCatalog()
                catalog.isOlderServer = loaded == null
                catalog.index = loaded?.let { SiteIndex(it.sites, it.language) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e.toProblem(LOADING_FAILED)
            }
        }
        var chosen by remember { mutableStateOf<ChosenSite?>(null) }
        val problem = if (catalog.isOlderServer) OLDER_SERVER else failure
        val search = search(props, catalog.index, problem, onRetry = { loads += 1 }.takeUnless { catalog.isOlderServer }) { chosen = it }
        val form = chosen?.let { site -> form(props, site) { chosen = null } }
        return AddSiteModel(
            title = "Add a site",
            search = search,
            form = form,
            onClose = form?.onClose ?: props.onClose,
        )
    }

    @Composable
    private fun search(
        props: AddSiteProps,
        index: SiteIndex?,
        failure: String?,
        onRetry: (() -> Unit)?,
        onChoose: (ChosenSite) -> Unit,
    ): SiteSearchModel {
        var text by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf(SiteFilter()) }
        // It isn't known before the sites are there.
        var hasChosenLanguage by remember { mutableStateOf(false) }
        val filter = if (hasChosenLanguage) chosen else chosen.copy(language = index?.serverLanguage)

        fun choose(new: SiteFilter) {
            if (new.language != filter.language) hasChosenLanguage = true
            chosen = new
        }
        val found = remember(index, text, filter) { index?.find(text, filter) }
        val accounts = remember(props.added) { props.added.groupingBy { it.siteId }.eachCount() }
        val sites = remember(found, accounts) {
            found?.sites?.map { site ->
                site.toItem(accounts[site.id] ?: 0) { count ->
                    // Its form starts with what was searched.
                    index?.findRoute(site, filter)?.let { onChoose(ChosenSite(site, it, count)) }
                }
            }
        }
        return SiteSearchModel(
            text = text,
            hint = "Search sites",
            onTextChange = { text = it },
            filters = remember(index, filter) { index?.filters(filter, ::choose).orEmpty() },
            withoutAccount = SiteSwitchModel("No account needed", filter.isWithoutAccount) { choose(filter.copy(isWithoutAccount = it)) },
            sites = sites,
            moreText = found?.takeIf { it.count > it.sites.size }?.let {
                "${it.sites.size} of ${it.count} sites. Search to find more."
            },
            countText = when (val count = found?.count) {
                null -> ""
                0 -> "No sites found"
                else -> count(count.toLong(), "site")
            },
            empty = if (index == null || found?.count != 0) {
                null
            } else {
                val all = SiteFilter(content = SiteContent.ALL)
                val otherCount = remember(index, text) { index.find(text, all).count }
                EmptySites(
                    title = "No sites found",
                    text = if (otherCount > 0) "No site matches the filters." else "Try another name.",
                    showAll = if (otherCount > 0) "Show ${count(otherCount.toLong(), "other site")}" else null,
                    onShowAll = if (otherCount > 0) ({ choose(all) }) else null,
                )
            },
            failure = failure,
            onRetry = onRetry.takeIf { failure != null },
        )
    }

    /** @param onBack leads to the search. */
    @Composable
    private fun form(
        props: AddSiteProps,
        chosen: ChosenSite,
        onBack: () -> Unit,
    ): StepsModel {
        val form = remember(chosen) { NewSiteForm(client, chosen) }
        val model = steps.model(
            StepsProps(
                id = "site/${chosen.site.id}",
                title = "Add ${chosen.site.name}",
                steps = form::findSteps,
                values = form.values,
                finish = "Add site",
                onFinish = { changes -> form.add(changes, props.onAdded) },
                onClose = props.onClose,
                isOneForm = true,
                onTest = form::test,
                onLateProblem = props.onLateProblem,
                numbers = props.numbers,
            ),
        )
        return model.copy(onBack = { if (!model.form.isBusy) onBack() })
    }
}

private fun CatalogSite.toItem(
    accountCount: Int,
    onChoose: (accountCount: Int) -> Unit,
): SiteItemModel {
    val usable = routes.filter { it.obstacle == null }
    val shown = usable.ifEmpty { routes }
    val protocols = shown.map { it.protocol }.distinct()
    val needsAccount = shown.all { it.needsAccount }
    return SiteItemModel(
        id = id,
        name = name,
        text = listOfNotNull(
            protocols.mapNotNull { siteContentText(it, emptyList()) }.joinToString(" and ").ifEmpty { null },
            siteContentText(null, shown.flatMap { it.categories }.distinct()),
        ).joinToString(" · "),
        languages = languagesText,
        account = if (needsAccount) "Account needed" else "No account",
        needsAccount = needsAccount,
        added = when (accountCount) {
            0 -> null
            1 -> "Added"
            else -> "$accountCount accounts added"
        },
        problem = if (usable.isEmpty()) routes.firstNotNullOfOrNull { it.obstacle } else null,
        onChoose = if (usable.isEmpty()) null else ({ onChoose(accountCount) }),
    )
}

private fun SiteIndex.filters(
    filter: SiteFilter,
    onChange: (SiteFilter) -> Unit,
): List<SiteFilterModel> =
    listOf(
        SiteFilterModel(
            id = "protocol",
            title = "Type",
            options = listOf(SettingOption("", "Torrents and Usenet")) + protocols.map {
                SettingOption(it.name, if (it == DownloadProtocol.TORRENT) "Torrents" else "Usenet")
            },
            selected = filter.protocol?.name.orEmpty(),
            isChanged = filter.protocol != null,
            onSelect = { value -> onChange(filter.copy(protocol = DownloadProtocol.entries.find { it.name == value })) },
        ),
        SiteFilterModel(
            id = "content",
            title = "Content",
            options = contents.map { SettingOption(it.name, it.label) },
            selected = filter.content.name,
            isChanged = filter.content != SiteContent.WATCH,
            onSelect = { value -> onChange(filter.copy(content = SiteContent.entries.find { it.name == value } ?: SiteContent.ALL)) },
        ),
        SiteFilterModel(
            id = LANGUAGE_FILTER,
            title = "Language",
            options = listOf(SettingOption("", "Any language")) + languages,
            selected = filter.language.orEmpty(),
            isChanged = filter.language != serverLanguage,
            onSelect = { value -> onChange(filter.copy(language = value.ifEmpty { null })) },
        ),
    ).filter { it.options.size > 2 || it.isChanged || (it.id == LANGUAGE_FILTER && filter.language != null) }

/** Everything that is asked for a new site. What was entered is only here, and in the requests. */
private class NewSiteForm(
    private val client: AnyStreamClient,
    private val chosen: ChosenSite,
) {
    private val site = chosen.site
    private val routes = site.routes.filter { it.obstacle == null }

    /** Of the last test that worked, so that it isn't repeated. */
    private var tested: List<Any?>? = null

    /** What the person was told and wants anyway. */
    private var accepted: SiteWarning? = null
    private var warned: SiteWarning? = null

    private fun id(
        name: String,
        route: SiteRoute,
    ) = if (routes.size > 1) "$name.${route.id}" else name

    val values: Map<String, SettingValue> = buildMap {
        put(ROUTE, valueOf(chosen.route.id))
        put(SITE_NAME, valueOf(""))
        put(SITE_USER_AGENT, valueOf(""))
        put(NOT_ENCRYPTED, valueOf(NOT_ENCRYPTED_TEXT))
        SiteCredential.entries.forEach { put(it.id, if (it.isTyped) valueOf("") else secretValue(isSaved = false)) }
        routes.forEach { route ->
            put(id(SITE_ADDRESS, route), valueOf(route.addresses.firstOrNull() ?: SITE_OTHER))
            put(id(SITE_OTHER_ADDRESS, route), valueOf(""))
            put(id(SITE_SIGN_IN, route), valueOf("0"))
        }
    }

    /** What is chosen, which decides about the other fields. */
    private inner class Choice(
        get: (id: String) -> String,
    ) {
        val route: SiteRoute = routes.find { it.id == get(ROUTE) } ?: chosen.route
        val signInIndex: Int = get(id(SITE_SIGN_IN, route)).toIntOrNull()?.takeIf { it in route.knownSignIns.indices } ?: 0
        val needed: List<SiteCredential> = route.knownSignIns[signInIndex]
        val optional: List<SiteCredential> = route.optionalFields.toCredentials() - needed.toSet()

        /** The first one, unless there is another. */
        val address: String = get(id(SITE_ADDRESS, route)).let { value ->
            if (value == SITE_OTHER ||
                route.addresses.isEmpty()
            ) {
                get(id(SITE_OTHER_ADDRESS, route)).trim()
            } else {
                value.ifEmpty { route.addresses.first() }
            }
        }

        /** Those that aren't necessary count once there is something in them. */
        val used: List<SiteCredential> = needed + optional.filter { get(it.id).isNotBlank() }
        val isNotEncrypted: Boolean = !address.isEncrypted && used.isNotEmpty()
        val takesCookies: Boolean = SiteCredential.COOKIES in needed + optional
    }

    fun findSteps(entered: FormValues): List<FormStep> {
        val choice = Choice(entered::text)
        // Another one leads to other fields.
        val id = listOf(choice.route.id, choice.signInIndex, choice.isNotEncrypted).joinToString("/")
        return listOf(FormStep(id, "Add ${site.name}", fields = fields(choice), onNext = ::check))
    }

    private fun fields(choice: Choice): List<FormField> {
        val route = choice.route
        val signIns = route.knownSignIns
        val connection = choiceField(
            id = ROUTE,
            title = "Connection",
            options = routes.map { SettingOption(it.id, it.name) },
            help = "How your server connects to the site. Keep the first one if you aren't sure." + excludedText,
            examples = routes.associate { route ->
                route.id to listOfNotNull(siteContentText(route.protocol, route.categories), route.accountText).joinToString(" · ")
            },
        )
        val signIn = choiceField(
            id = id(SITE_SIGN_IN, route),
            title = "Sign in with",
            options = signIns.mapIndexed { index, fields -> SettingOption("$index", signInText(fields)) },
        )
        return listOfNotNull(connection.takeIf { routes.size > 1 }, signIn.takeIf { signIns.size > 1 }) +
            (choice.needed.map { it to false } + choice.optional.map { it to true })
                .sortedBy { (credential, _) -> credential == SiteCredential.PIN }
                .map { (credential, isOptional) -> credentialField(credential, site.name, isOptional, isNew = true) } +
            listOfNotNull(userAgentField().takeIf { choice.takesCookies }) +
            addressFields(route.addresses, id(SITE_ADDRESS, route), id(SITE_OTHER_ADDRESS, route)) +
            listOfNotNull(notEncryptedField().takeIf { choice.isNotEncrypted }) +
            siteNameField(if (chosen.accountCount == 0) site.name else "${site.name} ${chosen.accountCount + 1}")
    }

    /** Why some of the connections aren't offered. */
    private val excludedText: String
        get() = site.routes
            .filter { it.obstacle != null }
            .joinToString("") { " ${it.name} isn't possible here: ${it.obstacle}" }

    private fun List<SettingChange>.toChoice() = Choice { id -> (find { it.id == id }?.value ?: values[id]?.value).orEmpty() }

    private fun List<SettingChange>.text(id: String): String = find { it.id == id }?.value.orEmpty()

    private fun List<SettingChange>.toBody(choice: Choice): NewReleaseProviderBody {
        val entered = (choice.needed + choice.optional).associate { it.name to text(it.id) }.filterValues { it.isNotEmpty() }
        val settings = ReleaseProviderSettings(
            // Nobody adds one to leave it off.
            isEnabled = true,
            address = choice.address.takeIf { it != choice.route.addresses.firstOrNull() },
            name = text(SITE_NAME).ifEmpty { null },
            userAgent = text(SITE_USER_AGENT).takeIf { choice.takesCookies && it.isNotEmpty() },
        )
        return NewReleaseProviderBody(choice.route.id, settings, entered)
    }

    /** The name doesn't matter for a test. */
    private val NewReleaseProviderBody.tried: List<Any?> get() = listOf(routeId, settings.address, settings.userAgent, credentials)

    suspend fun test(changes: List<SettingChange>): SettingsAnswer<SettingActionResult> {
        val choice = changes.toChoice()
        return try {
            SettingsAnswer.Done(tryOut(changes.toBody(choice)).toResult(site.name, choice.used))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SettingsAnswer.Refused(refused("", e.explanation ?: throw e))
        }
    }

    private suspend fun tryOut(body: NewReleaseProviderBody) =
        client.releaseProviders.check(body).also { tested = if (it.isWorking) body.tried else null }

    /** After the main button. Something new can speak against it, so nothing counts that was accepted before. */
    private suspend fun check(changes: List<SettingChange>): StepProblem? {
        accepted = null
        return findProblem(changes)
    }

    private suspend fun findProblem(changes: List<SettingChange>): StepProblem? {
        val choice = changes.toChoice()
        val body = changes.toBody(choice)
        warned = null
        if (choice.isNotEncrypted && accepted == null) {
            warned = SiteWarning.NOT_ENCRYPTED
            return StepProblem("$NOT_ENCRYPTED_TEXT Choose an address with https if there is one.", skipText = ADD_ANYWAY)
        }
        if (accepted == SiteWarning.TEST_FAILED || tested == body.tried) return null
        val result = try {
            tryOut(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return StepProblem(e.explanation ?: throw e)
        }
        if (result.isWorking) return null
        warned = SiteWarning.TEST_FAILED
        return StepProblem("${result.problem.siteText(choice.used)}.", skipText = ADD_ANYWAY)
    }

    suspend fun add(
        changes: List<SettingChange>,
        onAdded: (ReleaseProviderInfo) -> Unit,
    ): StepsResult {
        // Only the button of a warning leads here with one.
        warned?.let { warning ->
            accepted = warning
            findProblem(changes)?.let { return StepsResult.Failed(it) }
        }
        val added = try {
            client.releaseProviders.add(changes.toBody(changes.toChoice()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return StepsResult.Failed(StepProblem(e.explanation ?: throw e))
        }
        onAdded(added)
        return StepsResult.Done()
    }
}
