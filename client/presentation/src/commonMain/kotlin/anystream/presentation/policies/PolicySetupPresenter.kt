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
package anystream.presentation.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyQuestion
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicySetupResult
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerContent
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Those that the server makes from the answers. */
private val SETUP_NAMES = listOf("Movies", "Shows", "Anime", "Movies in 4K", "Shows in 4K")

/** Of the made-up titles, in the order of the server. */
private val MADE_UP_NAMES = listOf("A movie", "A show", "An anime")

data class PolicySetupProps(
    /** Leads back to the list. The text is told there, null when nothing was changed. */
    val onDone: (message: String?) -> Unit,
)

sealed interface PolicySetupModel {
    data object Loading : PolicySetupModel

    class Failed(
        /** Whether this user may not set it up, so trying again doesn't help. */
        val isForbidden: Boolean,
        val onRetry: () -> Unit,
    ) : PolicySetupModel

    /** The server is too old. */
    data object Unsupported : PolicySetupModel

    /** One page of the questions. */
    class Question(
        /** From 0. */
        val index: Int,
        val count: Int,
        val title: String,
        val text: String,
        /** One is always selected. */
        val answers: List<PolicyOptionModel>,
        /** "Next", or "Show the result" for the last one. */
        val nextText: String,
        val onNext: () -> Unit,
        /** "Back", or "Skip for now" for the first one. */
        val backText: String,
        val onBack: () -> Unit,
        /** Whether something was answered, so leaving has to be confirmed. */
        val hasChanges: Boolean,
    ) : PolicySetupModel {
        val progressText: String get() = "Question ${index + 1} of $count"

        /** Of the bar, from 0 to 1. */
        val progress: Float get() = (index + 1f) / count
    }

    /** The page after the questions. Nothing is saved before [onSave]. */
    class Result(
        /** One sentence for each answer. */
        val summary: List<String>,
        /** What was changed by hand before and is set by the answers now, null without any. */
        val warning: String?,
        /** Titles with what would be picked, null while loading. Empty when nothing is known. */
        val examples: List<PolicyExampleModel>?,
        /** Whether the titles are from the library. Otherwise they and their releases are made up. */
        val hasTitles: Boolean,
        val isSaving: Boolean,
        val error: String?,
        val onSave: () -> Unit,
        val onBack: () -> Unit,
    ) : PolicySetupModel {
        val title: String get() = "Here is what AnyStream will do"
        val text: String get() = "You can change every detail later in Settings."
        val examplesTitle: String get() = if (hasTitles) "With titles from your library" else "For example"
        val examplesText: String
            get() = if (hasTitles) {
                "Nothing is downloaded now. This is what it would have picked."
            } else {
                "Nothing is downloaded now. This is what it would pick."
            }
        val saveText: String get() = "Save and start"
    }
}

class PolicyExampleModel(
    /** Like "Winter Bakery · Season 2, episode 5". */
    val title: String,
    /** Of the release that would be picked. Empty when none fits. */
    val labels: List<String>,
) {
    /** In place of [labels]. */
    val emptyText: String? get() = "No release fits".takeIf { labels.isEmpty() }
}

/** A few questions in plain words that fill in the policies. */
@SingleIn(AppScope::class)
@Inject
class PolicySetupPresenter(
    private val client: AnyStreamClient,
) : Presenter<PolicySetupProps, PolicySetupModel> {
    private class Loaded(
        /** Null for an older server. */
        val setup: PolicySetup?,
        val policies: PoliciesResponse?,
    )

    /** Of the answers, null when they can't be tried. */
    private class Examples(
        val answers: Map<String, String>,
        val result: PolicySetupResult?,
    )

    @Composable
    override fun model(props: PolicySetupProps): PolicySetupModel {
        val scope = rememberCoroutineScope()
        val content = remember {
            ServerContent {
                val setup = client.policies.getSetup()
                Loaded(setup?.takeIf { it.questions.isNotEmpty() }, setup?.let { client.policies.getAll() })
            }
        }
        LaunchedEffect(content) { content.load() }
        val chosen = remember { mutableStateMapOf<String, String>() }
        var index by remember { mutableIntStateOf(0) }
        var examples by remember { mutableStateOf<Examples?>(null) }
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var isShown by remember { mutableStateOf(true) }
        val currentProps by rememberUpdatedState(props)
        DisposableEffect(Unit) { onDispose { isShown = false } }

        val loaded = content.value ?: return if (content.hasFailed) {
            PolicySetupModel.Failed(content.isForbidden) { scope.launch { content.load() } }
        } else {
            PolicySetupModel.Loading
        }
        val questions = loaded.setup?.questions ?: return PolicySetupModel.Unsupported
        val answers = questions.mapNotNull { question -> question.answerOf(chosen)?.let { question.id to it.id } }.toMap()
        val isResult = index >= questions.size
        LaunchedEffect(isResult, answers) {
            if (!isResult || examples?.answers == answers) return@LaunchedEffect
            val result = try {
                client.policies.previewSetup(PolicySetupBody(answers))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            examples = Examples(answers, result)
        }
        if (!isResult) {
            val question = questions[index]
            val selected = answers[question.id]
            return PolicySetupModel.Question(
                index = index,
                count = questions.size,
                title = question.title,
                text = question.text,
                answers = question.answers.map { answer ->
                    PolicyOptionModel(answer.id, answer.name, answer.text, isSelected = answer.id == selected) {
                        chosen[question.id] = answer.id
                    }
                },
                nextText = if (index == questions.lastIndex) "Show the result" else "Next",
                onNext = { index = questions.indexOf(question) + 1 },
                backText = if (index == 0) "Skip for now" else "Back",
                onBack = if (index == 0) ({ props.onDone(null) }) else ({ index = questions.indexOf(question) - 1 }),
                hasChanges = index > 0 || chosen.isNotEmpty(),
            )
        }

        fun save() {
            if (isSaving) return
            isSaving = true
            error = null
            scope.startToFinish {
                try {
                    client.policies.setUp(PolicySetupBody(answers))
                    if (isShown) currentProps.onDone("Your policies are set up")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.policyProblem("Couldn't save the policies")
                } finally {
                    isSaving = false
                }
            }
        }
        val found = examples?.takeIf { it.answers == answers }
        return PolicySetupModel.Result(
            summary = questions.mapNotNull { it.answerOf(chosen)?.summary },
            warning = loaded.policies?.overwriteWarning(),
            examples = found?.let { known ->
                val previews = known.result?.examples.orEmpty()
                previews.mapIndexed { index, example ->
                    val best = example.releases.firstOrNull()?.takeIf { it.score.refused == null }
                    val name = example.title?.name ?: MADE_UP_NAMES.getOrNull(index).takeIf { previews.size == MADE_UP_NAMES.size }
                    PolicyExampleModel(name ?: "Example", best?.labels.orEmpty())
                }
            },
            hasTitles = found
                ?.result
                ?.examples
                .orEmpty()
                .any { it.title != null },
            isSaving = isSaving,
            error = error,
            onSave = ::save,
            onBack = {
                if (!isSaving) {
                    error = null
                    index = questions.lastIndex
                }
            },
        )
    }

    private fun PolicyQuestion.answerOf(chosen: Map<String, String>) =
        answers.find { it.id == chosen[id] } ?: answers.find { it.isSelected } ?: answers.firstOrNull()

    private fun PoliciesResponse.overwriteWarning(): String? {
        // Before the first setup, only those of an older version are the work of a person.
        val names = policies.filter { it.name in SETUP_NAMES && (isSetUp || it.isOfOlderVersion) }.map { it.name }
        if (names.isEmpty()) return null
        return "Changes that you have made to ${names.joined("and")} before can be lost."
    }
}
