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
package anystream.ui.policies

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.policies.PolicyTextInput
import anystream.presentation.policies.SeasonGroupModel
import anystream.presentation.policies.SeasonGroupsModel
import anystream.presentation.policies.TitlePolicyModel
import anystream.ui.forms.FieldError
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.SwitchRow
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus

/** What a person decides about a single title. Everything is saved at once. */
@Composable
internal fun TitlePolicyFrame(
    model: TitlePolicyModel,
    onClose: () -> Unit,
) = FormFrame(
    title = "Download policy",
    mainText = null,
    onMain = {},
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    isLow = true,
) {
    FieldLabel(model.animeTitle)
    OptionRows(model.animeOptions, onChoose = {})
    FieldHelp(model.animeHelp)
    SwitchRow(model.ownFilesTitle, model.replacesOwnFiles, model.onReplaceOwnFiles, Modifier.padding(top = Space.l))
    FieldHelp(model.ownFilesHelp)
    model.error?.let { FieldError(it) }
}

/** Who made the release of an episode, and whether another one is expected. */
internal data class EpisodeGroupLine(
    val text: String,
    val isPending: Boolean,
)

/** One line for each version that has something to tell. */
internal fun SeasonGroupsModel.episodeLines(): Map<MetadataId, List<EpisodeGroupLine>> =
    versions
        .flatMap { version ->
            version.episodes.map { (id, episode) ->
                val text = listOfNotNull(version.label, episode.group, episode.text).joinToString(" · ")
                id to EpisodeGroupLine(text, episode.isPending)
            }
        }.groupBy({ (id) -> id }) { (_, line) -> line }

/** Small buttons with the release group that a season follows, above its episodes. One for each version. */
@Composable
internal fun SeasonGroupButtons(
    versions: List<SeasonGroupModel>,
    modifier: Modifier = Modifier,
) = FlowRow(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(Space.xs),
    verticalArrangement = Arrangement.spacedBy(Space.xs),
) {
    versions.forEach { version -> key(version.versionId.value) { SeasonGroupButton(version) } }
}

@Composable
private fun SeasonGroupButton(model: SeasonGroupModel) {
    var isChoosing by rememberSaveable(model.versionId.value) { mutableStateOf(false) }
    FormButton(
        text = model.buttonText,
        onClick = { isChoosing = true },
        modifier = Modifier.keepsFocus(),
        isEnabled = !model.isBusy,
        icon = Icons.Rounded.Groups,
        minHeight = 40.dp,
        label = model.buttonLabel,
    )
    if (isChoosing) GroupFrame(model, onClose = { isChoosing = false })
    model.question?.let { QuestionDialog(it) }
}

@Composable
private fun GroupFrame(
    model: SeasonGroupModel,
    onClose: () -> Unit,
) = FormFrame(
    title = model.changeLabel,
    mainText = null,
    onMain = {},
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    isLow = true,
) {
    FieldLabel(listOfNotNull(model.label, model.title).joinToString(" · "))
    FieldHelp(model.text)
    model.replace?.let { replace ->
        FormButton(
            text = replace.title,
            onClick = {
                onClose()
                replace.onRun()
            },
            modifier = Modifier.padding(vertical = Space.s),
            isBusy = replace.isBusy,
            isEnabled = replace.isEnabled,
        )
    }
    OptionRows(model.options, onChoose = onClose)
    FieldLabel("Another group", Modifier.padding(top = Space.l))
    val input = PolicyTextInput("Name of the group") { name ->
        model.onEnterGroup(name)
        onClose()
    }
    TextEntry(input, button = "Follow")
}
