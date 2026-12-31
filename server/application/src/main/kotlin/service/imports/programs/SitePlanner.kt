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

import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.merge
import anystream.acquisition.provider.ReleaseProviderDescription
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.findCatalog
import anystream.acquisition.provider.findNames
import anystream.acquisition.provider.findSite
import anystream.json
import anystream.models.DownloadProtocol
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue
import anystream.models.api.ProgramSiteChoice
import kotlinx.serialization.encodeToString

private const val PER_HOUR = 1
private const val OWN_PACK_GOAL = 1
private val PRIORITIES = 1..100

/** A site of any of the programs. */
internal class RemoteSite(
    val id: Int,
    val name: String,
    val names: List<String>,
    val addresses: List<String>,
    /** Null when the program doesn't say it. */
    val protocol: DownloadProtocol?,
    val values: SiteValues,
    /** The server only counts requests per day. */
    val hasLimitPerHour: Boolean = false,
    /** Whether the program can have a goal of its own for whole seasons. */
    val knowsPacks: Boolean = false,
    /** The same for their ratio, which not all of these programs have. */
    val knowsPackRatio: Boolean = false,
)

private fun findProtocol(name: String): DownloadProtocol? = DownloadProtocol.entries.find { it.name.equals(name, ignoreCase = true) }

/** @param values of the program that it's from, for its languages. */
internal fun ArrSite.toRemote(values: ArrValues): RemoteSite {
    val packGoal = fields.int(FIELD_PACK_GOAL)
    val hasPackGoal = packGoal == OWN_PACK_GOAL
    // Versions without that field only have a time.
    val packSeedMinutes = fields.int(FIELD_PACK_SEED_TIME).takeIf { hasPackGoal || packGoal == null }
    return RemoteSite(
        id = id,
        name = name,
        names = listOf(name.removeSuffix(" (Prowlarr)")),
        addresses = listOfNotNull(fields.text(FIELD_ADDRESS)),
        protocol = findProtocol(protocol),
        values = SiteValues(
            isEnabled = enableRss || enableAutomaticSearch || enableInteractiveSearch,
            priority = priority,
            minimumSeeders = fields.int(FIELD_MINIMUM_SEEDERS) ?: 1,
            ratio = fields.double(FIELD_RATIO),
            seedMinutes = fields.int(FIELD_SEED_TIME),
            packRatio = fields.double(FIELD_PACK_RATIO).takeIf { hasPackGoal },
            packSeedMinutes = packSeedMinutes,
            multiLanguages = fields.ints(FIELD_LANGUAGES).mapNotNull(values::findLanguage).distinct(),
        ),
        knowsPacks = hasPackGoal || packSeedMinutes != null,
        knowsPackRatio = hasPackGoal,
    )
}

internal fun ProwlarrSite.toRemote(profiles: List<ProwlarrAppProfile>): RemoteSite {
    val isPerHour = fields.int(FIELD_LIMIT_UNIT) == PER_HOUR
    val searchLimit = fields.int(FIELD_SEARCH_LIMIT)?.takeIf { it > 0 }
    val downloadLimit = fields.int(FIELD_DOWNLOAD_LIMIT)?.takeIf { it > 0 }
    val hasLimitPerHour = isPerHour && (searchLimit != null || downloadLimit != null)
    return RemoteSite(
        id = id,
        name = name,
        names = listOf(definitionName, name),
        addresses = listOfNotNull(fields.text(FIELD_ADDRESS)) + indexerUrls,
        protocol = findProtocol(protocol),
        values = SiteValues(
            isEnabled = enable && !hasLimitPerHour,
            priority = priority,
            minimumSeeders = fields.int(FIELD_APP_MINIMUM_SEEDERS) ?: profiles.find { it.id == appProfileId }?.minimumSeeders ?: 1,
            ratio = fields.double(FIELD_APP_RATIO),
            seedMinutes = fields.int(FIELD_APP_SEED_TIME),
            packSeedMinutes = fields.int(FIELD_APP_PACK_SEED_TIME),
            searchLimit = searchLimit.takeUnless { isPerHour },
            downloadLimit = downloadLimit.takeUnless { isPerHour },
        ),
        hasLimitPerHour = hasLimitPerHour,
        knowsPacks = true,
    )
}

/**
 * @param rows what the server has stored of its sites.
 * @param choices the ids of the sites that a person has chosen, by those of the program.
 * @param canSignIn whether an account has all that it needs to be searched.
 */
internal class SitePlanner(
    private val program: ImportProgram,
    private val factory: ReleaseProviderFactory,
    rows: List<ReleaseProviderRow>,
    records: List<ImportRecordRow>,
    private val choices: Map<Int, String>,
    private val canSignIn: (ReleaseProviderRow) -> Boolean,
) {
    private val rows = rows.associateBy { it.id }
    private val names = factory.findNames(rows)
    private val records = records.filter { it.kind == ImportRecordKind.SITE }

    /** By everything that they are called, without anything but letters and digits. */
    private val sites: Map<String, List<ReleaseProviderDescription>> = factory.descriptions
        .flatMap { site -> (site.aliases + site.routeId + site.name).map { simplify(it) to site } }
        .distinct()
        .groupBy({ it.first }, { it.second })

    /** Those that tell the ways to connect to one site from each other. */
    private val routeNames: Map<String, String> by lazy {
        factory
            .findCatalog()
            .flatMap { site -> site.routes.map { it to site.name } }
            .associate { (route, name) ->
                route.id to
                    if (route.name == factory.find(route.id)?.name) route.name else "$name (${route.name})"
            }
    }

    /** What a site of the program is here. */
    private class Match(
        /** Null while nobody knows. */
        val site: ReleaseProviderDescription?,
        /** Null when it was clear. */
        val choices: List<ProgramSiteChoice>? = null,
    ) {
        /** Adds the choice to what is shown. */
        fun with(planned: PlannedSite): PlannedSite {
            if (choices == null) return planned
            val item = planned.item.run {
                ProgramPreviewItem(
                    key = key,
                    kind = kind,
                    group = group,
                    title = title,
                    values = values,
                    problem = problem,
                    siteChoices = choices,
                    chosenSite = site?.routeId,
                    siteId = key.substringAfter(':').toIntOrNull(),
                )
            }
            return planned.copy(item = item)
        }
    }

    /**
     * When several are the same for the server, one that is turned on counts, and of those the one with the best priority. Also has the
     * sites that are gone there.
     */
    fun plan(remote: List<RemoteSite>): List<PlannedSite> {
        val used = mutableSetOf<ReleaseProviderId>()
        val present = remote.sortedWith(compareBy({ !it.values.isEnabled }, { it.values.priority })).map { site ->
            val match = findSite(site)
            val local = match.site
            val accountId = local?.let { findAccountId(site, it) }
            val problem = if (local == null) match.describe() else local.problem
            val planned = when {
                accountId == null || problem != null -> planImpossible(site, problem ?: match.describe(), routeId = local?.routeId)
                used.add(accountId) -> plan(site, local, accountId)
                else -> planImpossible(site, "Another entry for this site is used.", accountId, local.routeId)
            }
            match.with(planned)
        }
        return present + findGone(remote).mapNotNull(::planRemoved)
    }

    private fun Match.describe(): String =
        if (choices.isNullOrEmpty()) "AnyStream doesn't support this site." else "It can be one of several sites. Choose which one it is."

    /** What is left of entries that are gone, and doesn't matter anymore. */
    fun findOutdated(remote: List<RemoteSite>): List<ImportRecordRow> = findGone(remote).filter { planRemoved(it) == null }

    /** Without sites that another entry is there for. */
    private fun findGone(remote: List<RemoteSite>): List<ImportRecordRow> {
        val keys = remote.map { "${it.id}" }.toSet()
        val used = remote.mapNotNull { site -> findSite(site).site?.let { findAccountId(site, it).value } }.toSet()
        return records.filter { it.remoteKey !in keys && it.localId !in used }
    }

    /** Null when the site is turned off already. */
    private fun planRemoved(record: ImportRecordRow): PlannedSite? {
        val present = record.findAccount()?.takeIf { it.isEnabled } ?: return null
        return PlannedSite(
            item = ProgramPreviewItem(
                key = "site:${record.remoteKey}",
                kind = ImportRecordKind.SITE,
                group = ProgramPreviewGroup.REMOVED_THERE,
                title = names.getValue(present.id),
                values = listOf(ProgramPreviewValue("Turned on", "No", "Yes")),
                problem = "It's no longer in ${program.label}. Select it to turn it off.",
            ),
            present = present,
            row = present.copy(isEnabled = false),
            record = null,
            replacedKeys = listOf(record.remoteKey),
        )
    }

    /** Null when it was removed since. */
    private fun ImportRecordRow.findAccount(): ReleaseProviderRow? = localId?.let { rows[ReleaseProviderId(it)] }

    private fun ImportRecordRow.findRouteId(): String? =
        read<SiteRecord>()?.routeId ?: findAccount()?.let(factory::findSite)?.routeId ?: localId

    private fun findSite(remote: RemoteSite): Match {
        val all = findSites(remote)
        val found = all.filter { it.problem == null }.ifEmpty { all }
        found.singleOrNull()?.let { return Match(it) }
        val chosen = choices[remote.id] ?: records.find { it.remoteKey == "${remote.id}" }?.findRouteId()
        return Match(
            site = chosen?.let(factory::find),
            choices = found.map { site ->
                val isOneOfSeveral = found.count { it.siteId == site.siteId } > 1
                ProgramSiteChoice(site.routeId, if (isOneOfSeveral) routeNames.getValue(site.routeId) else site.name)
            },
        )
    }

    /** By its address, else by its name. Several when nobody knows which one is meant. */
    private fun findSites(remote: RemoteSite): List<ReleaseProviderDescription> {
        val named = remote.names.firstNotNullOfOrNull { name -> findNamed(name, remote.protocol).ifEmpty { null } }.orEmpty()
        val hint = named.singleOrNull()?.routeId
        val found = remote.addresses.firstNotNullOfOrNull { factory.findByAddress(it, remote.protocol, hint).ifEmpty { null } }.orEmpty()
        return when {
            found.isEmpty() -> named
            found.size == 1 -> found
            else -> found.filter { it in named }.takeIf { it.size == 1 } ?: found
        }
    }

    private fun findNamed(
        name: String,
        protocol: DownloadProtocol?,
    ): List<ReleaseProviderDescription> {
        val found = sites[simplify(name)].orEmpty().filter { protocol == null || it.protocol == protocol }
        return found.filter { simplify(it.routeId) == simplify(name) }.ifEmpty { found }
    }

    /** The one that it was taken over to, else the first one of the site. A new one has the same id as the site. */
    private fun findAccountId(
        remote: RemoteSite,
        site: ReleaseProviderDescription,
    ): ReleaseProviderId {
        fun ReleaseProviderRow.isThere() = factory.findSite(this)?.routeId == site.routeId
        val known = records.find { it.remoteKey == "${remote.id}" }?.findAccount()?.takeIf { it.isThere() }
        val first = known ?: rows.values.filter { it.isThere() }.minWithOrNull(compareBy({ it.id.value != site.routeId }, { it.id.value }))
        return first?.id ?: ReleaseProviderId(site.routeId)
    }

    private fun planImpossible(
        remote: RemoteSite,
        problem: String,
        usedSiteId: ReleaseProviderId? = null,
        routeId: String? = null,
    ) = PlannedSite(
        item = ProgramPreviewItem(remote.key, ImportRecordKind.SITE, ProgramPreviewGroup.NOT_POSSIBLE, remote.name, problem = problem),
        present = null,
        row = null,
        record = PlannedRecord(
            kind = ImportRecordKind.SITE,
            remoteKey = "${remote.id}",
            localId = null,
            value = json.encodeToString(SiteRecord(remote.name, routeId = routeId)),
            problem = problem,
        ),
        usedSiteId = usedSiteId,
    )

    private fun plan(
        remote: RemoteSite,
        site: ReleaseProviderDescription,
        accountId: ReleaseProviderId,
    ): PlannedSite {
        val present = rows[accountId]
        val isTorrent = site.protocol == DownloadProtocol.TORRENT
        val hasAccount = canSignIn(present ?: site.emptyRow())
        val wanted = remote.values.run {
            copy(
                isEnabled = isEnabled && hasAccount,
                priority = priority.coerceIn(PRIORITIES),
                minimumSeeders = if (isTorrent) minimumSeeders.coerceAtLeast(0) else 0,
                ratio = ratio?.takeIf { isTorrent && it.isFinite() && it >= 0 },
                seedMinutes = seedMinutes?.takeIf { isTorrent && it >= 0 },
                packRatio = packRatio?.takeIf { isTorrent && it.isFinite() && it >= 0 },
                packSeedMinutes = packSeedMinutes?.takeIf { isTorrent && it >= 0 },
            )
        }
        // A site that was added again has another id there.
        val ownRecords = records
            .filter { it.localId != null }
            .filter { it.localId == accountId.value || (it.findAccount() == null && it.findRouteId() == site.routeId) }
            .sortedByDescending { it.remoteKey == "${remote.id}" }
        val known = ownRecords.firstNotNullOfOrNull { it.read<SiteRecord>()?.values }
        val presentValues = present?.toValues(hasLanguages = wanted.multiLanguages != null, remote)
        // Radarr doesn't have goals for whole seasons, so what was set up with it has none.
        val filled = present?.withPackGoals(wanted)?.takeIf { known == null && program == ImportProgram.SONARR }
        val merged = when {
            presentValues == null -> null

            // Without a record, a person has set it up.
            known == null -> merge(null, wanted, presentValues)

            else -> merge(known, wanted, presentValues)
        }
        val group = when {
            filled != null -> ProgramPreviewGroup.CHANGED
            merged == null -> if (known == null) ProgramPreviewGroup.NEW else ProgramPreviewGroup.REMOVED_HERE
            merged.change == ValueChange.THERE -> ProgramPreviewGroup.CHANGED
            merged.change == ValueChange.BOTH -> ProgramPreviewGroup.BOTH_CHANGED
            else -> ProgramPreviewGroup.UNCHANGED
        }
        val problem = when {
            remote.hasLimitPerHour && !present.hasOwnLimit() -> {
                "Its limit applies to an hour. Enter one for a day to turn the site on."
            }

            remote.values.isEnabled && !hasAccount -> {
                if (site.needsKey) "Enter the key of your account to turn the site on." else "Enter your account to turn the site on."
            }

            else -> {
                null
            }
        }
        return PlannedSite(
            item = ProgramPreviewItem(
                key = remote.key,
                kind = ImportRecordKind.SITE,
                group = group,
                title = names[accountId] ?: site.name,
                values = if (filled == null) {
                    describe(wanted, presentValues, isTorrent)
                } else {
                    describe(filled.toValues(hasLanguages = false, remote), present.toValues(hasLanguages = false, remote), isTorrent)
                        .filter { it.value != it.present }
                },
                problem = problem,
            ),
            present = present,
            row = filled ?: wanted.applyTo(present ?: site.emptyRow(), remote).takeIf {
                merged == null ||
                    merged.change == ValueChange.THERE
            },
            record = PlannedRecord(
                kind = ImportRecordKind.SITE,
                remoteKey = "${remote.id}",
                localId = accountId.value,
                value = json.encodeToString(SiteRecord(remote.name, if (merged == null) wanted else merged.known, site.routeId)),
                problem = problem,
            ),
            replacedKeys = ownRecords.map { it.remoteKey } - "${remote.id}",
        )
    }
}

/** Whether a person has turned it on with a limit per day. */
private fun ReleaseProviderRow?.hasOwnLimit(): Boolean = this != null && isEnabled && (searchLimit != null || downloadLimit != null)

private val RemoteSite.key: String get() = "site:$id"

private fun simplify(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }

private fun ReleaseProviderDescription.emptyRow() =
    ReleaseProviderRow(
        id = ReleaseProviderId(routeId),
        routeId = routeId,
        isEnabled = false,
        priority = 25,
        minimumSeeders = 1,
        needsBothGoals = false,
        packNeedsBothGoals = false,
        multiLanguages = "[]",
    )

/** Without what the other program doesn't know, as that never changes there. */
private fun ReleaseProviderRow.toValues(
    hasLanguages: Boolean,
    remote: RemoteSite,
) = SiteValues(
    isEnabled = isEnabled,
    priority = priority,
    minimumSeeders = minimumSeeders,
    ratio = ratioGoal,
    seedMinutes = seedMinutesGoal,
    packRatio = packRatioGoal.takeIf { remote.knowsPackRatio },
    packSeedMinutes = packSeedMinutesGoal.takeIf { remote.knowsPacks },
    multiLanguages = if (hasLanguages) json.decodeFromString<List<String>>(multiLanguages) else null,
    searchLimit = searchLimit,
    downloadLimit = downloadLimit,
)

/** Null when it has some already, or there are none. */
private fun ReleaseProviderRow.withPackGoals(values: SiteValues): ReleaseProviderRow? {
    val isEmpty = packRatioGoal == null && packSeedMinutesGoal == null
    if (!isEmpty || (values.packRatio == null && values.packSeedMinutes == null)) return null
    return copy(packRatioGoal = values.packRatio, packSeedMinutesGoal = values.packSeedMinutes)
}

private fun SiteValues.applyTo(
    row: ReleaseProviderRow,
    remote: RemoteSite,
): ReleaseProviderRow =
    row.copy(
        isEnabled = isEnabled,
        priority = priority,
        minimumSeeders = minimumSeeders,
        ratioGoal = ratio,
        seedMinutesGoal = seedMinutes,
        packRatioGoal = if (remote.knowsPackRatio) packRatio else row.packRatioGoal,
        packSeedMinutesGoal = if (remote.knowsPacks) packSeedMinutes else row.packSeedMinutesGoal,
        multiLanguages = multiLanguages?.let { json.encodeToString(it) } ?: row.multiLanguages,
        searchLimit = searchLimit,
        downloadLimit = downloadLimit,
    )

private fun describe(
    values: SiteValues,
    present: SiteValues?,
    isTorrent: Boolean,
): List<ProgramPreviewValue> {
    fun value(
        name: String,
        read: (SiteValues) -> Any?,
    ): ProgramPreviewValue? {
        val new = read(values)
        val old = present?.let(read)
        return if (new == null && old == null) null else ProgramPreviewValue(name, "${new ?: "None"}", present?.let { "${old ?: "None"}" })
    }
    return listOfNotNull(
        value("Turned on") { if (it.isEnabled) "Yes" else "No" },
        value("Priority") { it.priority },
        value("Minimum seeders") { it.minimumSeeders }.takeIf { isTorrent },
        value("Ratio to seed to") { it.ratio },
        value("Minutes to seed") { it.seedMinutes },
        value("Ratio to seed whole seasons to") { it.packRatio },
        value("Minutes to seed whole seasons") { it.packSeedMinutes },
        value("Languages of MULTI") { site -> site.multiLanguages?.joinToString()?.ifEmpty { null } },
        value("Searches per day") { it.searchLimit },
        value("Downloads per day") { it.downloadLimit },
    )
}
