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
package anystream.presentation.imports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.AutomationMode
import anystream.models.ImportProgram
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramProblem
import anystream.models.api.ProgramSource
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerContent
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.effect
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.explanation
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data object ProgramImportProps

class ProgramImportModel(
    /** Null until they are loaded. */
    val sources: List<ProgramSource>?,
    /** The last import since the server started. */
    val run: ProgramImportRun?,
    val hasFailed: Boolean,
    val isBusy: Boolean,
    val feedback: ServerFeedback,
    /** Null while no import is prepared. */
    val steps: ProgramImportSteps?,
    val handover: ProgramHandoverModel?,
    val problems: ProgramProblemsModel?,
    /** Null for a program that wasn't imported from yet. */
    val onImport: (ProgramSource?) -> Unit,
    val onCloseSteps: () -> Unit,
    val onCancelRun: () -> Unit,
    /** Shows what it means first. */
    val onHandOver: (ProgramSource) -> Unit,
    val onHandBack: (ProgramSource) -> Unit,
    val onForget: (ProgramSource) -> Unit,
    val onShowProblems: (ProgramSource) -> Unit,
    val onRetry: () -> Unit,
)

/** Asks before the server takes care of what a program has. */
class ProgramHandoverModel(
    val source: ProgramSource,
    /** Null until it's loaded. */
    val info: ProgramHandoverInfo?,
    /** Decides what happens afterwards and isn't changed. Null when it isn't known. */
    val mode: AutomationMode?,
    val hasFailed: Boolean,
    val includesMissing: Boolean,
    val isTurnedOff: Boolean,
    val isBusy: Boolean,
    val error: String?,
    val onSelectMissing: (includes: Boolean) -> Unit,
    val onTurnedOffChange: (Boolean) -> Unit,
    val onConfirm: () -> Unit,
    val onRetry: () -> Unit,
    val onDismiss: () -> Unit,
) {
    val canConfirm: Boolean get() = info != null && info.hasRecentImport && !isBusy && (isTurnedOff || !info.isAnswering)
}

/** What couldn't be taken over. */
class ProgramProblemsModel(
    val source: ProgramSource,
    /** Null until they are loaded. */
    val problems: List<ProgramProblem>?,
    val hasFailed: Boolean,
    val onRetry: () -> Unit,
    val onDismiss: () -> Unit,
)

/** What is taken over from Radarr, Sonarr and Prowlarr, and who takes care of the titles. Only for administrators. */
@SingleIn(AppScope::class)
@Inject
class ProgramImportPresenter(
    private val client: AnyStreamClient,
) : Presenter<ProgramImportProps, ProgramImportModel> {
    @Composable
    override fun model(props: ProgramImportProps): ProgramImportModel {
        val scope = rememberCoroutineScope()
        val content = remember { ServerContent { client.programImports.getSources() } }
        var steps by remember { mutableStateOf<ProgramImportSteps?>(null) }
        var handedOver by remember { mutableStateOf<ProgramSource?>(null) }
        var withProblems by remember { mutableStateOf<ProgramSource?>(null) }
        var isBusy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        var isError by remember { mutableStateOf(false) }
        val answer = content.value
        val isRunning = answer?.run?.isRunning == true
        LaunchedEffect(content) { content.load() }
        LaunchedEffect(isRunning) {
            while (isRunning) {
                delay(PROGRAM_POLL_INTERVAL)
                content.load()
            }
        }
        DisposableEffect(Unit) { onDispose { steps?.close() } }

        fun change(
            failure: String,
            action: suspend () -> String?,
        ) {
            if (isBusy) return
            isBusy = true
            scope.startToFinish {
                try {
                    val done = action()
                    isError = false
                    message = done
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    isError = true
                    message = e.programExplanation(failure)
                } finally {
                    isBusy = false
                }
                content.load()
            }
        }

        fun import(source: ProgramSource?) {
            handedOver = null
            steps?.close()
            steps = ProgramImportSteps(
                client = client,
                scope = scope,
                program = source?.program ?: IMPORT_PROGRAMS
                    .find { program -> answer?.sources.orEmpty().none { it.program == program } }
                    ?: ImportProgram.RADARR,
                address = source?.address.orEmpty(),
                onStarted = {
                    content.load()
                    !content.hasFailed
                },
            )
        }
        return ProgramImportModel(
            sources = answer?.sources,
            run = answer?.run,
            hasFailed = content.hasFailed,
            isBusy = isBusy,
            feedback = ServerFeedback(message, onShown = { message = null }, isError = isError),
            steps = steps,
            handover = handedOver?.let { source ->
                handover(source, onDone = { mode ->
                    handedOver = null
                    isError = false
                    val note = mode?.takeIf { it != AutomationMode.ON }?.effect
                    message = "AnyStream takes care of the ${source.program.units.titles} now" + note?.let { ". $it" }.orEmpty()
                    scope.launch { content.load() }
                }, onDismiss = { handedOver = null })
            },
            problems = withProblems?.let { problems(it) { withProblems = null } },
            onImport = ::import,
            onCloseSteps = {
                steps?.close()
                steps = null
            },
            onCancelRun = {
                change("Couldn't cancel the import. Try again.") {
                    client.programImports.cancel()
                    null
                }
            },
            onHandOver = {
                steps?.close()
                steps = null
                handedOver = it
            },
            onHandBack = { source ->
                change("Couldn't change it. Try again.") {
                    client.programImports.handBack(source.id)
                    "${source.name} takes care of its ${source.program.units.titles} again"
                }
            },
            onForget = { source ->
                change("Couldn't remove ${source.name}. Try again.") {
                    client.programImports.forget(source.id)
                    "${source.name} removed"
                }
            },
            onShowProblems = { withProblems = it },
            onRetry = { scope.launch { content.load() } },
        )
    }

    private suspend fun AnyStreamClient.findMode(): AutomationMode? =
        try {
            automation.get().mode
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    @Composable
    private fun handover(
        source: ProgramSource,
        onDone: (AutomationMode?) -> Unit,
        onDismiss: () -> Unit,
    ): ProgramHandoverModel {
        val scope = rememberCoroutineScope()
        val content = remember(source.id) { ServerContent { client.programImports.getHandover(source.id) to client.findMode() } }
        var includesMissing by remember(source.id) { mutableStateOf(false) }
        var isTurnedOff by remember(source.id) { mutableStateOf(false) }
        var isBusy by remember(source.id) { mutableStateOf(false) }
        var error by remember(source.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(content) { content.load() }

        fun confirm() {
            if (isBusy) return
            isBusy = true
            error = null
            scope.startToFinish {
                try {
                    client.programImports.handOver(source.id, HandOverBody(includesMissing, isTurnedOff))
                    onDone(content.value?.second)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.programExplanation("Couldn't switch over. Try again.")
                    // It may answer again, or the import is too old by now.
                    content.load()
                } finally {
                    isBusy = false
                }
            }
        }
        return ProgramHandoverModel(
            source = source,
            info = content.value?.first,
            mode = content.value?.second,
            hasFailed = content.hasFailed,
            includesMissing = includesMissing,
            isTurnedOff = isTurnedOff,
            isBusy = isBusy,
            error = error,
            onSelectMissing = { includesMissing = it },
            onTurnedOffChange = { isTurnedOff = it },
            onConfirm = ::confirm,
            onRetry = { scope.launch { content.load() } },
            onDismiss = onDismiss,
        )
    }

    @Composable
    private fun problems(
        source: ProgramSource,
        onDismiss: () -> Unit,
    ): ProgramProblemsModel {
        val scope = rememberCoroutineScope()
        val content = remember(source.id) { ServerContent { client.programImports.getProblems(source.id) } }
        LaunchedEffect(content) { content.load() }
        return ProgramProblemsModel(source, content.value, content.hasFailed, { scope.launch { content.load() } }, onDismiss)
    }
}

/** What the server says is wrong, it's the only one that knows the other program. */
internal fun Throwable.programExplanation(failure: String): String = explanation ?: failure
