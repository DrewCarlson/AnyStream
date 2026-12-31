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
package anystream.service.settings

import anystream.models.Permission
import anystream.models.api.MORE_SETTINGS
import anystream.models.api.SettingCondition
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingScope
import anystream.models.api.SettingSection
import anystream.models.api.YOUR_SETTINGS
import anystream.settings.ServerSettings
import anystream.settings.Setting

internal const val TEST_OPENSUBTITLES = "opensubtitles.test"
internal const val TEST_LASTFM = "lastfm.test"
internal const val TEST_TRAKT = "trakt.test"

/** @param permissions one of them is needed, none for everybody. */
internal class SettingsLayoutGroup(
    val group: SettingGroup,
    val rows: List<SettingRow>,
    val permissions: Set<Permission>,
) {
    fun isVisibleTo(permissions: Set<Permission>): Boolean =
        this.permissions.isEmpty() || this.permissions.any { Permission.check(it, permissions) }
}

private class LayoutPage(
    val page: SettingPage,
    val groups: List<SettingsLayoutGroup>,
)

private class LayoutSection(
    val section: SettingSection,
    val pages: List<LayoutPage>,
)

/**
 * The order of the settings and the names of their pages and groups. Those of the users themselves are in
 * [YOUR_SETTINGS], as clients also need them without a server, and all others only here. Links and older versions of clients
 * use the ids, so those of pages and groups stay the same when something is moved or gets another name.
 */
internal object SettingsLayout {
    private val everybody = emptySet<Permission>()
    private val configure = setOf(Permission.ConfigureSystem)
    private val administrator = setOf(Permission.Global)
    private val manageOrConfigure = setOf(Permission.ManageCollection, Permission.ConfigureSystem)

    private val sections = listOf(
        personalSection(YOUR_SETTINGS),
        section(
            "server",
            "Server",
            page(
                "overview",
                "Overview",
                help = "Now playing, activity, storage",
                words = listOf("server", "dashboard", "streams", "health", "log"),
                screen("overview", null, permissions = manageOrConfigure),
            ),
            page(
                "statistics",
                "Statistics",
                help = "What everyone watches",
                words = listOf("history", "plays", "hours"),
                screen("statistics", null, permissions = administrator),
            ),
            page(
                "libraries",
                "Libraries",
                help = "Folders, scanning, analysis",
                words = listOf("folders"),
                screen("libraries", "Your libraries", permissions = manageOrConfigure),
                group(
                    "libraries.scanning",
                    "Scanning",
                    ServerSettings.WatchFiles,
                    ServerSettings.ScanInterval,
                    ServerSettings.MissingFileDays,
                ),
                group(
                    "libraries.analysis",
                    "Analysis",
                    ServerSettings.DetectMarkers,
                    ServerSettings.CreatePreviews,
                    ServerSettings.MeasureLoudness,
                ),
                group("libraries.cinema", "Cinema mode", ServerSettings.PreRollFolder),
                group(
                    "libraries.files",
                    "Files",
                    ServerSettings.WatcherDelay,
                    ServerSettings.RetryDelays,
                    isAdvanced = true,
                ),
                group(
                    "libraries.performance",
                    "Performance",
                    ServerSettings.DiscoverWorkers,
                    ServerSettings.IdentifyWorkers,
                    ServerSettings.AnalyzeWorkers,
                    ServerSettings.EnrichWorkers,
                    ServerSettings.ImageWorkers,
                    ServerSettings.TasksPerScan,
                    help = "Changes apply after a restart of the server.",
                    isAdvanced = true,
                ),
            ),
            page(
                "metadata",
                "Metadata and subtitles",
                help = "Online details, OpenSubtitles.com",
                words = emptyList(),
                group("metadata.general", "General", ServerSettings.Language),
                group(
                    "metadata.online",
                    "Music and books",
                    ServerSettings.LookUpMusic,
                    ServerSettings.LookUpBooks,
                    ServerSettings.UseMetadataServiceForBooks,
                ),
                group("metadata.subtitles", "Subtitles", ServerSettings.SubtitleLanguages),
                group(
                    "metadata.opensubtitles",
                    "OpenSubtitles.com",
                    ServerSettings.OpenSubtitlesKey,
                    ServerSettings.OpenSubtitlesUser,
                    ServerSettings.OpenSubtitlesPassword,
                    help = "Needed to search for subtitles.",
                    testAction = TEST_OPENSUBTITLES,
                    saveTogether = true,
                ),
                group(
                    "metadata.episodes",
                    "New episodes",
                    ServerSettings.AiringLead,
                    ServerSettings.AiringTrail,
                    isAdvanced = true,
                ),
                group(
                    "metadata.refresh",
                    "How often metadata is updated",
                    ServerSettings.UnreleasedFarRefresh,
                    ServerSettings.UnreleasedNearRefresh,
                    ServerSettings.UnreleasedImminentRefresh,
                    ServerSettings.ReleasedRecentRefresh,
                    ServerSettings.ReleasedOldRefresh,
                    ServerSettings.EndedRefresh,
                    isAdvanced = true,
                ),
            ),
            page(
                "downloads",
                "Downloads",
                help = "Clients, sites, policies, file names",
                words = listOf("torrents", "usenet", "seeding", "indexers", "releases", "quality", "language"),
                screen("downloads.automatic", "Automatic downloads", permissions = configure),
                group(
                    "downloads.requests",
                    "Requests",
                    ServerSettings.RequestMode,
                    help =
                        "From users who can't manage downloads. With Auto download, the server picks and starts a download right away. " +
                            "Titles that were deleted earlier still need approval.",
                ),
                group(
                    "downloads.limits",
                    "Limits for automatic downloads",
                    ServerSettings.AutomaticDownloadsAtOnce,
                    ServerSettings.KeptFreeSpace,
                ),
                screen("downloads.clients", "Download clients", permissions = configure),
                screen("downloads.sites", "Search sites", permissions = configure),
                screen("downloads.quality", "Policies", permissions = configure),
                screen("downloads.names", "File names", permissions = configure),
            ),
            page(
                "transcoding",
                "Transcoding",
                help = "Hardware acceleration, limits",
                words = listOf("gpu", "graphics card", "hdr", "nvenc"),
                group(
                    "transcoding.hardware",
                    "Hardware acceleration",
                    ServerSettings.UseHardware,
                    ServerSettings.EfficientCodecs,
                ),
                screen("transcoding.cards", null, permissions = configure, shownIf = whenHardwareIsUsed()),
                group("transcoding.limits", "Limits", ServerSettings.MaxTranscodes, ServerSettings.DownloadStorage),
                groupOf(
                    "transcoding.optimized",
                    "Optimized versions",
                    listOf(OptimizingHoursRow, rowOf(ServerSettings.OptimizedStorage)),
                ),
                group(
                    "transcoding.advanced",
                    "Graphics cards",
                    ServerSettings.PreferredCard,
                    ServerSettings.TranscodesPerCard,
                    ServerSettings.HardwareToneMapping,
                    ServerSettings.HardwareDecoding,
                    ServerSettings.LowPowerEncoding,
                    isAdvanced = true,
                    shownIf = whenHardwareIsUsed(),
                ),
            ),
            page(
                "network",
                "Network",
                help = "Server name, home network, DLNA",
                words = listOf("remote access"),
                groupOf(
                    "network.home",
                    "At home",
                    listOf(rowOf(ServerSettings.ServerName), rowOf(ServerSettings.AnnounceServer), DlnaRow),
                ),
                group("network.remote", "Away from home", ServerSettings.RemoteBandwidth, ServerSettings.HomeNetworks),
            ),
            page(
                "users",
                "Users",
                help = "Permissions, limits, invites",
                words = emptyList(),
                screen("users", null, permissions = administrator),
                group("users.households", "Households", ServerSettings.FindUsers),
            ),
            page(
                "integrations",
                "Integrations",
                help = "Last.fm, Trakt, webhooks, plugins",
                words = emptyList(),
                groupOf("integrations.connections", "Connections", emptyList(), help = "Users can then connect their own accounts."),
                group(
                    "integrations.lastfm",
                    "Last.fm",
                    ServerSettings.LastFmKey,
                    ServerSettings.LastFmSecret,
                    testAction = TEST_LASTFM,
                    saveTogether = true,
                ),
                group(
                    "integrations.trakt",
                    "Trakt",
                    ServerSettings.TraktId,
                    ServerSettings.TraktSecret,
                    testAction = TEST_TRAKT,
                    saveTogether = true,
                ),
                screen(
                    "webhooks",
                    "Webhooks",
                    permissions = configure,
                    help = "Messages include the names of users and of all titles, even ones that some users can't see.",
                ),
                screen("plugins", "Plugins", permissions = administrator),
            ),
            page(
                "backups",
                "Backups and import",
                help = "Schedule, restore, move to this server",
                words = listOf("maintenance"),
                group("backups.automatic", "Automatic backups", ServerSettings.BackupInterval, ServerSettings.KeptBackups),
                screen(
                    "backups",
                    "Backups",
                    permissions = administrator,
                    help = "Copy them to another computer in case a disk fails. Keep them private, as they contain password hashes.",
                ),
                screen("import", "Import", permissions = administrator),
                screen("program-imports", "Radarr, Sonarr and Prowlarr", permissions = administrator),
            ),
        ),
        personalSection(MORE_SETTINGS),
    )

    val groups: List<SettingsLayoutGroup> = sections.flatMap { it.pages }.flatMap { it.groups }

    /** Without what somebody with these [permissions] can't see. */
    fun visibleTo(permissions: Set<Permission>): SettingPages =
        SettingPages(
            sections.mapNotNull { (section, pages) ->
                val visible = pages.mapNotNull { page ->
                    val groups = page.groups.filter { it.isVisibleTo(permissions) }.map { it.group }
                    if (groups.isEmpty()) null else page.page.copy(groups = groups)
                }
                if (visible.isEmpty()) null else section.copy(pages = visible)
            },
        )

    private operator fun LayoutSection.component1() = section

    private operator fun LayoutSection.component2() = pages

    private fun whenHardwareIsUsed() = SettingCondition(ServerSettings.UseHardware.key, "true")

    private fun personalSection(section: SettingSection) =
        LayoutSection(
            section,
            section.pages.map { page -> LayoutPage(page, page.groups.map { SettingsLayoutGroup(it, emptyList(), everybody) }) },
        )

    private fun section(
        id: String,
        title: String,
        vararg pages: LayoutPage,
    ) = LayoutSection(SettingSection(id, title, emptyList()), pages.toList())

    private fun page(
        id: String,
        title: String,
        help: String?,
        words: List<String>,
        vararg groups: SettingsLayoutGroup,
        icon: String = id,
    ) = LayoutPage(SettingPage(id, title, help, icon, words, emptyList()), groups.toList())

    /** Settings of the server. */
    private fun group(
        id: String,
        title: String,
        vararg settings: Setting<*>,
        help: String? = null,
        isAdvanced: Boolean = false,
        saveTogether: Boolean = false,
        testAction: String? = null,
        shownIf: SettingCondition? = null,
    ) = groupOf(id, title, settings.map(::rowOf), help, isAdvanced, saveTogether, testAction, shownIf)

    private fun groupOf(
        id: String,
        title: String,
        rows: List<SettingRow>,
        help: String? = null,
        isAdvanced: Boolean = false,
        saveTogether: Boolean = false,
        testAction: String? = null,
        shownIf: SettingCondition? = null,
    ) = SettingsLayoutGroup(
        SettingGroup(
            id = id,
            title = title,
            help = help,
            scope = SettingScope.SERVER,
            isAdvanced = isAdvanced,
            saveTogether = saveTogether,
            testAction = testAction,
            shownIf = shownIf,
            fields = rows.map { it.field },
        ),
        rows,
        configure,
    )

    /** What clients draw themselves. The id is also the name of the screen. */
    private fun screen(
        id: String,
        title: String?,
        permissions: Set<Permission>,
        shownIf: SettingCondition? = null,
        help: String? = null,
    ) = SettingsLayoutGroup(
        SettingGroup(id = id, title = title, help = help, scope = SettingScope.SERVER, shownIf = shownIf, screen = id),
        emptyList(),
        permissions,
    )
}
