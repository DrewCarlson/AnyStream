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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import anystream.presentation.policies.PolicyPreviewModel
import anystream.presentation.policies.PolicyReleaseModel
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.PickRow
import anystream.ui.forms.SuccessColor
import anystream.ui.forms.takesFormFocus
import anystream.ui.requests.ReleaseName
import anystream.ui.settings.LoadingRows
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors

private const val TITLE = "What this would pick"

/** For windows with room beside the policy. */
@Composable
internal fun PolicyPreviewCard(
    model: PolicyPreviewModel,
    modifier: Modifier = Modifier,
) = Column(
    modifier
        .fillMaxWidth()
        .clip(Corners.medium)
        .background(colors.surfaceContainer)
        .padding(Space.m),
) {
    Text(
        text = TITLE,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(bottom = Space.s).semantics { heading() },
    )
    PreviewContent(model)
}

@Composable
internal fun PolicyPreviewFrame(
    model: PolicyPreviewModel,
    onClose: () -> Unit,
) = FormFrame(
    title = TITLE,
    mainText = null,
    onMain = {},
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
) { PreviewContent(model) }

@Composable
private fun PreviewContent(model: PolicyPreviewModel) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    Column {
        if (model.titles.isNotEmpty()) {
            PickRow("Try it with", model.titles.find { it.isSelected }?.name, onOpen = { isChoosing = true })
        }
        if (model.hasFailed) {
            FormProblem("Couldn't find out what it would pick.", Modifier.padding(top = Space.s)) {
                FormButton("Try again", model.onRetry, Modifier.takesFormFocus(), isBusy = model.isLoading)
            }
        }
        model.explanation?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = Space.m).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (model.releases.isEmpty() && model.isLoading) LoadingRows(count = 3)
        model.releases.forEachIndexed { index, release ->
            key(release.name) {
                if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                PreviewRelease(release)
            }
        }
    }
    if (isChoosing) OptionPicker("Try it with", model.titles, onClose = { isChoosing = false })
}

@Composable
private fun PreviewRelease(release: PolicyReleaseModel) {
    val score = release.score
    Column(
        modifier = Modifier.fillMaxWidth().readsWithKeys().padding(vertical = Space.s),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            Text(release.heading, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(
                text = score.text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    score.refused != null -> colors.error
                    release.isBest -> SuccessColor
                    else -> colors.onSurface
                },
            )
        }
        ReleaseLabels(release.labels)
        ReleaseName(release.name)
        // Of the others only the percent is needed to compare them.
        if (release.isBest) ScoreParts(score.parts, Modifier.padding(top = Space.xxs))
    }
}
