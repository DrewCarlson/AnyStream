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
                Div({ style { property("opacity", "0.55"); padding(8.px) } }) {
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
