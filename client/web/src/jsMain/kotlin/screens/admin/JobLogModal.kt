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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import anystream.LocalAnyStreamClient
import anystream.commands.JobId
import anystream.components.Modal
import anystream.components.ModalCloseButton
import anystream.components.ModalSize
import anystream.models.api.JobLogEntryView
import org.jetbrains.compose.web.css.padding
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H5
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr

@Composable
fun JobLogModal(
    jobId: JobId,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val entries by produceState<List<JobLogEntryView>?>(null, jobId) {
        value = runCatching { client.jobs.jobLog(jobId) }.getOrDefault(emptyList())
    }
    Modal(
        id = "job-log-modal-${jobId.value}",
        size = ModalSize.Large,
        scrollable = true,
        onHidden = { onClose() },
        header = { _ ->
            H5({ classes("modal-title") }) { Text("Job ${jobId.value} log") }
            ModalCloseButton()
        },
        body = { _ ->
            val rows = entries
            if (rows == null) {
                Div { Text("Loading...") }
            } else if (rows.isEmpty()) {
                Div({
                    style {
                        property("opacity", "0.55")
                        padding(8.px)
                    }
                }) {
                    Text("No log entries.")
                }
            } else {
                Table({ classes("table", "table-sm") }) {
                    Thead {
                        Tr {
                            Th { Text("At") }
                            Th { Text("Event") }
                            Th { Text("Detail") }
                        }
                    }
                    Tbody {
                        rows.forEach { entry ->
                            Tr {
                                Td { Text(entry.at.toString()) }
                                Td { Text(entry.event) }
                                Td { Text(entry.detail.orEmpty()) }
                            }
                        }
                    }
                }
            }
        },
    )
}
