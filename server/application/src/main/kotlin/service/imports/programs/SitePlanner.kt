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
import io.ktor.http.Url
import kotlinx.serialization.encodeToString

private const val PER_HOUR = 1
private const val OWN_PACK_GOAL = 1
private val PRIORITIES = 1..100

/** Names of sites that differ from ours, without anything but letters and digits. */
private val OTHER_NAMES = mapOf("nyaasi" to "nyaa", "thepiratebay" to "piratebay")

/** Hosts that people enter although no search is possible there. */
private val OTHER_HOSTS = mapOf("nzbgeek" to "nzbgeek.info")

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

/** @param rows what the server has stored of its [sites]. */
internal class SitePlanner(
    private val program: ImportProgram,
    private val sites: List<ReleaseProviderDescription>,
    rows: List<ReleaseProviderRow>,
    records: List<ImportRecordRow>,
) {
    private val rows = rows.associateBy { it.id }
    private val records = records.filter { it.kind == ImportRecordKind.SITE }

    /**
     * When several are the same for the server, one that is turned on counts, and of those the one with the best priority. Also has the
     * sites that are gone there.
     */
    fun plan(remote: List<RemoteSite>): List<PlannedSite> {
        val used = mutableSetOf<Any>()
        val present = remote.sortedWith(compareBy({ !it.values.isEnabled }, { it.values.priority })).map { site ->
            val local = findSite(site)
            when {
                local == null -> planImpossible(site, "AnyStream doesn't support this site.")
                used.add(local.id) -> plan(site, local)
                else -> planImpossible(site, "Another entry for this site is used.", local.id)
            }
        }
        return present + findGone(remote).mapNotNull(::planRemoved)
    }

    /** What is left of entries that are gone, and doesn't matter anymore. */
    fun findOutdated(remote: List<RemoteSite>): List<ImportRecordRow> = findGone(remote).filter { planRemoved(it) == null }

    /** Without sites that another entry is there for. */
    private fun findGone(remote: List<RemoteSite>): List<ImportRecordRow> {
        val keys = remote.map { "${it.id}" }.toSet()
        val used = remote.mapNotNull { findSite(it)?.id?.value }.toSet()
        return records.filter { it.remoteKey !in keys && it.localId !in used }
    }

    /** Null when the site is turned off already. */
    private fun planRemoved(record: ImportRecordRow): PlannedSite? {
        val site = sites.find { it.id.value == record.localId } ?: return null
        val present = rows[site.id]?.takeIf { it.isEnabled } ?: return null
        return PlannedSite(
            item = ProgramPreviewItem(
                key = "site:${record.remoteKey}",
                kind = ImportRecordKind.SITE,
                group = ProgramPreviewGroup.REMOVED_THERE,
                title = site.name,
                values = listOf(ProgramPreviewValue("Turned on", "No", "Yes")),
                problem = "It's no longer in ${program.label}. Select it to turn it off.",
            ),
            present = present,
            row = present.copy(isEnabled = false),
            record = null,
            replacedKeys = listOf(record.remoteKey),
        )
    }

    private fun findSite(remote: RemoteSite): ReleaseProviderDescription? {
        val hosts = remote.addresses.mapNotNull(::findHost)
        val sites = sites.filter { remote.protocol == null || it.protocol == remote.protocol }
        return sites.find { site ->
            (site.addresses.mapNotNull(::findHost) + listOfNotNull(OTHER_HOSTS[site.id.value])).any { known ->
                hosts.any {
                    it == known ||
                        it.endsWith(".$known")
                }
            }
        } ?: remote.names.map(::simplify).firstNotNullOfOrNull { name ->
            sites.find { name == simplify(it.id.value) || name == simplify(it.name) }
        }
    }

    private fun planImpossible(
        remote: RemoteSite,
        problem: String,
        usedSiteId: ReleaseProviderId? = null,
    ) = PlannedSite(
        item = ProgramPreviewItem(remote.key, ImportRecordKind.SITE, ProgramPreviewGroup.NOT_POSSIBLE, remote.name, problem = problem),
        present = null,
        row = null,
        record = PlannedRecord(
            kind = ImportRecordKind.SITE,
            remoteKey = "${remote.id}",
            localId = null,
            value = json.encodeToString(SiteRecord(remote.name)),
            problem = problem,
        ),
        usedSiteId = usedSiteId,
    )

    private fun plan(
        remote: RemoteSite,
        site: ReleaseProviderDescription,
    ): PlannedSite {
        val present = rows[site.id]
        val isTorrent = site.protocol == DownloadProtocol.TORRENT
        val hasKey = !site.needsKey || present?.secret != null
        val wanted = remote.values.run {
            copy(
                isEnabled = isEnabled && hasKey,
                priority = priority.coerceIn(PRIORITIES),
                minimumSeeders = if (isTorrent) minimumSeeders.coerceAtLeast(0) else 0,
                ratio = ratio?.takeIf { isTorrent && it.isFinite() && it >= 0 },
                seedMinutes = seedMinutes?.takeIf { isTorrent && it >= 0 },
                packRatio = packRatio?.takeIf { isTorrent && it.isFinite() && it >= 0 },
                packSeedMinutes = packSeedMinutes?.takeIf { isTorrent && it >= 0 },
            )
        }
        // A site that was added again has another id there.
        val ownRecords = records.filter { it.localId == site.id.value }.sortedByDescending { it.remoteKey == "${remote.id}" }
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
            remote.hasLimitPerHour && !present.hasOwnLimit() -> "Its limit applies to an hour. Enter one for a day to turn the site on."
            remote.values.isEnabled && !hasKey -> "Enter the key of your account to turn the site on."
            else -> null
        }
        return PlannedSite(
            item = ProgramPreviewItem(
                key = remote.key,
                kind = ImportRecordKind.SITE,
                group = group,
                title = site.name,
                values = if (filled == null) {
                    describe(wanted, presentValues, isTorrent)
                } else {
                    describe(filled.toValues(hasLanguages = false, remote), present?.toValues(hasLanguages = false, remote), isTorrent)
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
                localId = site.id.value,
                value = json.encodeToString(SiteRecord(remote.name, if (merged == null) wanted else merged.known)),
                problem = problem,
            ),
            replacedKeys = ownRecords.map { it.remoteKey } - "${remote.id}",
        )
    }
}

/** Whether a person has turned it on with a limit per day. */
private fun ReleaseProviderRow?.hasOwnLimit(): Boolean = this != null && isEnabled && (searchLimit != null || downloadLimit != null)

private val RemoteSite.key: String get() = "site:$id"

private fun findHost(address: String): String? =
    runCatching {
        Url(address).host.lowercase().removePrefix("www.")
    }.getOrNull()?.ifEmpty { null }

private fun simplify(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }.let { OTHER_NAMES[it] ?: it }

private fun ReleaseProviderDescription.emptyRow() =
    ReleaseProviderRow(
        id = id,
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
