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
package anystream.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.SubtitlePreferences
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.server.HardwareModel
import anystream.presentation.server.hardware
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.HomeSettingsScreenPresenter
import anystream.presentation.settings.HomeSettingsScreenProps
import anystream.presentation.settings.things.ThingKind
import anystream.routing.Routes
import anystream.ui.LocalAppGraph
import anystream.ui.forms.FormServer
import anystream.ui.forms.rememberFormServer
import anystream.ui.policies.PolicyPageState
import anystream.ui.policies.PolicySlot
import anystream.ui.policies.rememberPolicySlot
import kotlinx.coroutines.CancellationException

/** What the screens on a page show that the apps draw themselves. Everything is null on pages that don't need it. */
internal class SettingsSlots(
    /** For `account.sign-in` and `account.connections`. */
    val account: AccountScreenModel? = null,
    /** For `home.rows`. */
    val home: HomeSettingsScreenModel? = null,
    /** For the preview above `device.subtitles`. */
    val subtitles: SubtitlePreferences? = null,
    /** For what only the web client has. */
    val serverUrl: String? = null,
    /** How many of the user's own problem reports have an answer. */
    val answeredReports: Int = 0,
    /** For `transcoding.cards`. */
    val hardware: HardwareModel? = null,
    /** Null where files can't be stored. */
    val backups: BackupDownload? = null,
    /** For the fields of all forms on the page. */
    val formServer: FormServer? = null,
    /** For the screen of [ThingKind.QUALITY]. */
    val policies: PolicySlot? = null,
)

/** Loads only what is on the [page]. */
@Composable
internal fun rememberSettingsSlots(
    page: String,
    onOpen: (Routes) -> Unit,
    policyPages: PolicyPageState = remember { PolicyPageState() },
): SettingsSlots {
    val graph = LocalAppGraph.current
    val client = graph.client
    val serverUrl by client.core.serverUrlFlow.collectAsState()
    return SettingsSlots(
        account = if (page == "account") remember(client) { AccountScreenPresenter(client) }.model(AccountScreenProps) else null,
        home = if (page == "home") remember(client) { HomeSettingsScreenPresenter(client) }.model(HomeSettingsScreenProps) else null,
        subtitles = client.playbackPreferences.subtitles,
        serverUrl = serverUrl,
        answeredReports = if (page == "help") answeredReports(client) else 0,
        hardware = if (page == "transcoding") hardware(client) else null,
        backups = if (page == ThingKind.BACKUP.page) rememberBackupDownload(client) else null,
        formServer = rememberFormServer(client, serverUrl, "settings/$page"),
        policies = if (page == ThingKind.QUALITY.page) rememberPolicySlot(graph.policyPresenters, policyPages, onOpen) else null,
    )
}

@Composable
private fun answeredReports(client: AnyStreamClient): Int {
    var count by remember(client) { mutableIntStateOf(0) }
    LaunchedEffect(client) {
        count = try {
            client.problems
                .getOwn()
                .reports
                .count { it.answer != null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The row works without it.
            0
        }
    }
    return count
}
