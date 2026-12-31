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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import anystream.presentation.policies.PolicyImportance
import anystream.presentation.policies.PolicyOptionModel
import anystream.presentation.policies.ReleaseScorePartModel
import anystream.ui.forms.FormFrame
import anystream.ui.forms.OptionColor
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.OptionRow
import anystream.ui.forms.PressSurface
import anystream.ui.forms.takesFormFocus
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.scrollsWithKeys

/** One of a few options, which is chosen with a single press. */
@Composable
internal fun OptionPicker(
    title: String,
    options: List<PolicyOptionModel>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    help: String? = null,
) = FormFrame(
    title = title,
    mainText = null,
    onMain = {},
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    modifier = modifier,
    isLow = true,
) {
    if (help != null) FrameHelp(help)
    OptionRows(options, onChoose = onClose)
}

@Composable
internal fun OptionRows(
    options: List<PolicyOptionModel>,
    onChoose: () -> Unit,
    modifier: Modifier = Modifier,
) = Column(modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    options.forEach { option ->
        key(option.id) {
            OptionRow(
                title = option.name,
                isChosen = option.isSelected,
                onChoose = {
                    option.onSelect()
                    onChoose()
                },
                detail = option.help,
            )
        }
    }
}

/** At the top of a form. */
@Composable
internal fun FrameHelp(text: String) =
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(bottom = Space.m),
    )

/** How much an item counts. Nothing is chosen for points without a name. */
@Composable
internal fun ImportanceBar(
    selected: PolicyImportance?,
    onChoose: (PolicyImportance) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(OptionCorners)
            .background(OptionColor)
            .selectableGroup(),
    ) {
        PolicyImportance.entries.forEach { importance ->
            key(importance) {
                val isChosen = importance == selected
                PressSurface(
                    modifier = Modifier.weight(1f).takesFormFocus(isChosen || (selected == null && importance == PolicyImportance.OFF)),
                    pressModifier = Modifier.selectable(isChosen, role = Role.RadioButton) { onChoose(importance) },
                    shape = OptionCorners,
                    // White is what has the focus on a TV.
                    color = if (isChosen) {
                        colors.onSurface.copy(
                            alpha = if (isTelevision) 0.2f else 1f,
                        )
                    } else {
                        colors.surface.copy(alpha = 0f)
                    },
                    contentColor = if (isChosen && !isTelevision) colors.surface else colors.onSurface,
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = importance.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.bodyMedium.fontSize),
                        color = LocalContentColor.current,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = Space.s),
                    )
                    if (isChosen && isTelevision) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 6.dp)
                                .width(20.dp)
                                .height(3.dp)
                                .clip(Corners.full)
                                .background(colors.primary),
                        )
                    }
                }
            }
        }
    }
}

/** What to know about a release at a glance. */
@Composable
internal fun ReleaseLabels(
    labels: List<String>,
    modifier: Modifier = Modifier,
) {
    if (labels.isEmpty()) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { labels.forEach { LabelText(it) } }
}

@Composable
internal fun LabelText(
    text: String,
    modifier: Modifier = Modifier,
) = Text(
    text = text,
    style = MaterialTheme.typography.bodySmall,
    fontWeight = FontWeight.Medium,
    color = colors.onSurface,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier
        .clip(Corners.full)
        .background(colors.surfaceContainerHighest)
        .padding(horizontal = 10.dp, vertical = 3.dp),
)

/** A remote control scrolls to it, and its ring keeps a distance to the text. */
@Composable
internal fun Modifier.readsWithKeys(): Modifier =
    if (LocalKeyFocus.current.isTelevision) scrollsWithKeys().padding(Space.xs) else scrollsWithKeys()

/** What each item of a policy gives to a release. */
@Composable
internal fun ScoreParts(
    parts: List<ReleaseScorePartModel>,
    modifier: Modifier = Modifier,
) = Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    parts.forEach { part ->
        key(part.type) {
            Row(
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(part.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Box(
                    Modifier
                        .width(80.dp)
                        .height(5.dp)
                        .clip(Corners.full)
                        .background(colors.surfaceContainerHighest)
                        .clearAndSetSemantics {},
                ) { Box(Modifier.fillMaxHeight().fillMaxWidth(part.share.coerceIn(0f, 1f)).background(colors.primary)) }
                Text(
                    text = part.points,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 56.dp),
                )
            }
        }
    }
}
