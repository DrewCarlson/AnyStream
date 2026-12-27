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
package anystream.ui.server

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.presentation.server.HealthModel
import anystream.presentation.server.ServerFeedback
import anystream.routing.OverviewPage
import anystream.ui.components.PageActionButton
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.WebRow
import anystream.ui.theme.Space

/** Whether the server works and what it needs. The log would be too much here, it opens in the browser. */
@Composable
internal fun HealthPage(
    model: HealthModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val checks = model.checks
    ServerSettings(
        title = OverviewPage.HEALTH.title,
        feedback = ServerFeedback(),
        onBackClick = onBackClick,
        modifier = modifier,
        actions = {
            if (checks != null) {
                PageActionButton(
                    icon = Icons.Rounded.Refresh,
                    label = if (model.isChecking) HealthModel.CHECKING else HealthModel.CHECK_AGAIN,
                    onClick = model.onCheckAgain,
                )
            }
        },
    ) {
        SettingsGroup(model.summary, lineStart = ICON_LINE) {
            if (checks == null && !model.hasFailed) LoadingRows(count = 4)
            checks.orEmpty().forEachIndexed { index, check -> key(check.name) { CheckRow(check, isFirst = index == 0) } }
            if (model.hasFailed) RetryMessage(HealthModel.FAILED, model.onCheckAgain, isFirst = checks == null)
        }
        SettingsGroup(HealthModel.SYSTEM) {
            val system = model.system
            when {
                system != null -> system.forEach { InfoRow(it.title, listOfNotNull(it.value, it.help)) }
                model.hasSystemFailed -> SettingsMessage(HealthModel.SYSTEM_FAILED, Modifier.padding(vertical = Space.xs))
                else -> LoadingRows(count = 4)
            }
        }
        model.webAddress?.let { address -> SettingsGroup(title = null) { WebRow(HealthModel.LOG, address) } }
    }
}

@Composable
private fun CheckRow(
    check: HealthCheck,
    isFirst: Boolean,
) {
    InfoRow(
        title = check.name,
        details = listOf(check.message).filter { check.status != HealthStatus.ERROR },
        problem = check.message.takeIf { check.status == HealthStatus.ERROR },
        isFirst = isFirst,
        leading = {
            when (check.status) {
                HealthStatus.OK -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, Modifier.size(22.dp), tint = DoneColor)

                HealthStatus.ERROR -> Icon(
                    Icons.Rounded.ErrorOutline,
                    "Failed",
                    Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.error,
                )

                HealthStatus.WARNING, null -> Icon(Icons.Rounded.WarningAmber, "Warning", Modifier.size(22.dp), tint = WarningColor)
            }
        },
    )
}
