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
package anystream.ui.manage

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.ImageType
import anystream.models.api.MediaField
import anystream.presentation.manage.ArtworkModel
import anystream.presentation.manage.ArtworkSection
import anystream.presentation.manage.EditDetailsModel
import anystream.presentation.manage.EditFieldModel
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.ManagementAction
import anystream.presentation.manage.ManagementModel
import anystream.presentation.manage.MatchFinderModel
import anystream.presentation.manage.MatchOption
import anystream.presentation.manage.isRequired
import anystream.presentation.server.TitleFinderModel
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MenuRow
import anystream.ui.components.TextFieldKeys
import anystream.ui.forms.RenameSheet
import anystream.ui.media.SecondaryTextColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.takesFocus
import coil3.compose.AsyncImage

/** Empty for those who can't change the library. */
internal fun ManagementModel.menuActions(title: ManagedTitle): List<MenuAction> =
    actionsFor(title.type).map { MenuAction(it.label, it.icon) { onAction(title, it) } }

internal fun ManagementModel.menuGroup(title: ManagedTitle) = MenuGroup(menuActions(title), title = "Manage")

private val ManagementAction.icon: ImageVector
    get() = when (this) {
        ManagementAction.EDIT, ManagementAction.RENAME -> Icons.Rounded.Edit
        ManagementAction.ARTWORK -> Icons.Rounded.Image
        ManagementAction.MATCH -> Icons.Rounded.Search
        ManagementAction.REFRESH -> Icons.Rounded.Refresh
    }

/** What was opened from the menu of a title. */
@Composable
internal fun ManagementSheets(model: ManagementModel) {
    model.editing?.let { EditDetailsSheet(it) }
    model.rename?.let { RenameSheet(it) }
    model.matching?.let { MatchSheet(it) }
    model.artwork?.let { ArtworkSheet(it) }
}

@Composable
private fun EditDetailsSheet(model: EditDetailsModel) {
    val save = remember { FocusRequester() }
    BottomSheet(
        onDismiss = model.onDismiss,
        header = {
            SheetHeader("Edit details", model.error, isBusy = model.isSaving || (model.fields == null && model.error == null)) {
                if (model.fields != null) {
                    TextButton(onClick = model.onSave, modifier = Modifier.focusRequester(save), enabled = model.canSave) {
                        Text(if (model.isSaving) "Saving…" else "Save")
                    }
                }
            }
        },
    ) {
        model.fields?.forEachIndexed { index, field ->
            val modifier = if (index == 0) {
                // The handle of the sheet would be closer.
                Modifier.takesFocus().focusProperties { if (model.canSave) up = save }
            } else {
                Modifier
            }
            EditField(field, isReadOnly = model.isSaving, modifier = modifier)
        }
    }
}

@Composable
private fun EditField(
    model: EditFieldModel,
    isReadOnly: Boolean,
    modifier: Modifier = Modifier,
) {
    // What is typed must not wait for the model.
    var text by remember { mutableStateOf(model.text) }
    var isUndone by remember { mutableStateOf(false) }
    LaunchedEffect(model.text, isUndone) {
        if (isUndone && !model.isLocked) {
            text = model.text
            isUndone = false
        }
    }
    val isLong = model.field == MediaField.OVERVIEW
    val input = remember { FocusRequester() }
    val hasKeyFocus = LocalKeyFocus.current.isShown
    val note = "Edited by you. Metadata updates won't change it.".takeIf { model.isLocked } ?: model.hint
    EditFieldKeys(isLong) { keys, isKeyReadOnly ->
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.take(model.field.maxLength)
                isUndone = false
                model.onChange(text)
            },
            label = { Text(model.label) },
            supportingText = note?.let { { Text(it) } },
            trailingIcon = if (model.isLocked) {
                {
                    IconButton(
                        onClick = {
                            isUndone = true
                            // The button is gone afterwards.
                            if (hasKeyFocus) input.requestFocus()
                            model.onUndo()
                        },
                    ) { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo edit of ${model.label}") }
                }
            } else {
                null
            },
            isError = model.field.isRequired && text.isBlank(),
            readOnly = isReadOnly || isKeyReadOnly,
            singleLine = !isLong,
            minLines = if (isLong) 3 else 1,
            maxLines = if (isLong) 8 else 1,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                keyboardType = if (model.field in numbers) KeyboardType.Number else KeyboardType.Text,
                imeAction = if (isLong) ImeAction.Default else ImeAction.Next,
            ),
            modifier = modifier
                .focusRequester(input)
                .then(keys)
                .fillMaxWidth()
                .padding(horizontal = Space.l, vertical = Space.xs),
        )
    }
}

/** The arrows of a keyboard move the cursor in a text with several lines. */
@Composable
private fun EditFieldKeys(
    isLong: Boolean,
    content: @Composable (modifier: Modifier, isReadOnly: Boolean) -> Unit,
) {
    if (isLong && !LocalKeyFocus.current.isTelevision) content(Modifier, false) else TextFieldKeys(content)
}

private const val POSTER_RATIO = 2f / 3

private val numbers = setOf(MediaField.YEAR, MediaField.DISC_NUMBER, MediaField.TRACK_NUMBER)

@Composable
private fun MatchSheet(model: MatchFinderModel) {
    BottomSheet(model.onDismiss, header = { SheetHeader("Fix match", model.message, model.isBusy) }) {
        SearchField(model.kind.titleLabel, model.title, model.onTitleChange, model.onSearch, Modifier.takesFocus())
        model.kind.creatorLabel?.let { SearchField(it, model.creator, model.onCreatorChange, model.onSearch) }
        MenuRow("Search", Icons.Rounded.Search, model.onSearch, isEnabled = model.canSearch)
        model.options?.forEach { MatchRow(it, if (model.kind.hasPoster) POSTER_RATIO else 1f, isEnabled = !model.isChoosing) }
        if (model.kind.canFindAutomatically) {
            MenuRow(
                label = "Find automatically",
                icon = Icons.Rounded.AutoAwesome,
                onClick = model.onFindAutomatically,
                detail = "Undo what was chosen here",
                isEnabled = !model.isChoosing,
            )
        }
    }
}

/** For files that need attention. */
@Composable
internal fun TitleFinderSheet(model: TitleFinderModel) {
    BottomSheet(model.onDismiss, header = { SheetHeader(model.heading, model.message ?: model.description, model.isBusy) }) {
        SearchField("Name", model.query, model.onQueryChange, model.onSearch, Modifier.takesFocus())
        MenuRow("Search", Icons.Rounded.Search, model.onSearch, isEnabled = model.canSearch)
        model.options?.forEach { MatchRow(it, isEnabled = !model.isChoosing) }
    }
}

/** For a sheet. */
@Composable
internal fun SearchField(
    label: String,
    initialText: String,
    onChange: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember { mutableStateOf(initialText) }
    TextFieldKeys { keys, isReadOnly ->
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onChange(it)
            },
            label = { Text(label) },
            readOnly = isReadOnly,
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = modifier.then(keys).fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
        )
    }
}

@Composable
internal fun MatchRow(
    option: MatchOption,
    pictureRatio: Float = POSTER_RATIO,
    isEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClickLabel = "Choose") { if (isEnabled) option.onChoose() }
            .semantics { selected = option.isCurrent }
            .padding(horizontal = Space.l, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Picture(option.pictureUrl, Modifier.width(48.dp).aspectRatio(pictureRatio))
        Column(Modifier.weight(1f)) {
            Text(option.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (option.detail.isNotEmpty()) {
                Text(
                    text = option.detail,
                    color = SecondaryTextColor,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (option.isCurrent) Icon(Icons.Rounded.Check, contentDescription = "Current match")
    }
}

@Composable
private fun ArtworkSheet(model: ArtworkModel) {
    BottomSheet(
        onDismiss = model.onDismiss,
        header = {
            SheetHeader("Change artwork", model.message, isBusy = model.isBusy || (model.sections == null && model.onRetry == null)) {
                model.onRetry?.let { TextButton(onClick = it, modifier = Modifier.takesFocus()) { Text("Try again") } }
            }
        },
    ) {
        model.sections?.forEachIndexed { index, section -> Column { ArtworkRow(section, isFirst = index == 0) } }
    }
}

@Composable
private fun ColumnScope.ArtworkRow(
    section: ArtworkSection,
    isFirst: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.l),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(section.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        // It keeps the focus after it was pressed.
        var isOffered by remember { mutableStateOf(false) }
        val isEnabled = section.onReset != null
        LaunchedEffect(isEnabled) { if (isEnabled) isOffered = true }
        if (isEnabled || isOffered) {
            TextButton(
                onClick = { section.onReset?.invoke() },
                modifier = Modifier.alpha(if (isEnabled) 1f else 0.5f).semantics {
                    contentDescription = "Choose ${section.name} automatically"
                    if (!isEnabled) disabled()
                },
            ) { Text("Automatic") }
        }
    }
    if (section.options.isEmpty()) {
        Text("No artwork yet", Modifier.padding(horizontal = Space.l), color = SecondaryTextColor)
        return
    }
    // The first picture is composed again when it comes back into view.
    var hasTakenFocus by remember { mutableStateOf(false) }
    LazyRow(
        contentPadding = PaddingValues(horizontal = Space.l - Space.xxs, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        itemsIndexed(section.options) { index, option ->
            val isInitial = remember { isFirst && index == 0 && !hasTakenFocus }
            if (isInitial) LaunchedEffect(Unit) { hasTakenFocus = true }
            val description = (listOf("${section.name} ${index + 1} of ${section.options.size}", option.originLabel) + option.details)
            Column(
                modifier = Modifier
                    .width(pictureHeight * section.ratio + Space.xxs * 2)
                    .takesFocus(isInitial)
                    .focusShape(Corners.small)
                    .selectable(selected = option.isShown, role = Role.RadioButton, onClick = option.onChoose)
                    .semantics { contentDescription = description.joinToString() }
                    // Between the picture and the frame of the focus.
                    .padding(Space.xxs),
                verticalArrangement = Arrangement.spacedBy(Space.xxs),
            ) {
                Box {
                    val border = if (option.isShown) MaterialTheme.colorScheme.primary else Color.Transparent
                    Picture(
                        url = option.url,
                        modifier = Modifier.fillMaxWidth().height(pictureHeight).border(3.dp, border, Corners.small),
                        isLogo = section.type == ImageType.LOGO,
                    )
                    if (option.isShown) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .background(MaterialTheme.colorScheme.primary, Corners.small)
                                .padding(Space.xxs)
                                .size(18.dp),
                        )
                    }
                }
                listOfNotNull(option.caption.ifEmpty { null }, option.credit).forEach {
                    Text(
                        text = it,
                        color = SecondaryTextColor,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val pictureHeight = 168.dp

@Composable
internal fun Picture(
    url: String?,
    modifier: Modifier = Modifier,
    isLogo: Boolean = false,
) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = if (isLogo) ContentScale.Fit else ContentScale.Crop,
        modifier = Modifier
            .clip(Corners.small)
            .background(colors.surfaceContainerHighest)
            .then(modifier)
            .then(if (isLogo) Modifier.padding(Space.m) else Modifier),
    )
}

/** What happens is above the content, where it is never scrolled away. */
@Composable
internal fun ColumnScope.SheetHeader(
    title: String,
    message: String?,
    isBusy: Boolean,
    action: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = Space.m),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.padding(start = Space.l).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        action()
    }
    Text(
        text = message.orEmpty(),
        color = SecondaryTextColor,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .padding(horizontal = Space.l)
            .padding(bottom = if (message == null) 0.dp else Space.xs)
            .heightIn(max = if (message == null) 0.dp else 200.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
    Box(
        Modifier
            .align(Alignment.CenterHorizontally)
            .fillMaxWidth()
            .height(Space.s)
            .padding(horizontal = Space.l),
    ) {
        if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
