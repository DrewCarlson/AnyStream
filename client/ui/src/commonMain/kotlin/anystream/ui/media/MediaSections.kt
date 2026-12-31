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
package anystream.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.BonusFile
import anystream.models.CollectionId
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.UserMediaState
import anystream.presentation.manage.TitleFilesModel
import anystream.presentation.media.FileModel
import anystream.presentation.media.PersonModel
import anystream.presentation.media.TitleListModel
import anystream.presentation.media.TrackModel
import anystream.presentation.media.firstTracks
import anystream.presentation.media.summary
import anystream.ui.collection.CollectionCard
import anystream.ui.components.BottomSheet
import anystream.ui.components.ErrorState
import anystream.ui.components.PersonImage
import anystream.ui.components.PosterCard
import anystream.ui.components.SectionHeader
import anystream.ui.components.SheetTitle
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.FocusedInPlace
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.endsRow
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusRing
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.playsWithKey
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize

private val personImageSize: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) 80.dp else 104.dp

/** @param title null when something else is above the row. */
@Composable
internal fun <T> SectionRow(
    title: String?,
    items: List<T>,
    key: (T) -> String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    buildItem: @Composable (T) -> Unit,
) {
    // The focus first comes to the start of what is shown, and not to whatever is right below. Coming back, the same card has it.
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val start = remember { FocusRequester() }
    val startIndex = remember { items.indexOfFirst { key(it) == focusedKey }.takeIf { it >= 0 } ?: state.firstVisibleItemIndex }
    Column(modifier) {
        if (title != null) SectionHeader(title)
        FocusedInPlace {
            LazyRow(
                state = state,
                horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
                contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
                modifier = Modifier.keepsFocusInside().focusRestorer(start),
            ) {
                itemsIndexed(items, key = { _, item -> key(item) }, contentType = { _, _ -> title }) { index, item ->
                    val itemKey = key(item)
                    val requester = if (index == startIndex) Modifier.focusRequester(start) else Modifier
                    Box(
                        requester
                            .onFocusChanged { if (it.hasFocus) focusedKey = itemKey }
                            .endsRow(index == items.lastIndex),
                    ) { buildItem(item) }
                }
            }
        }
    }
}

@Composable
internal fun TitleRow(
    list: TitleListModel,
    userStates: Map<MetadataId, UserMediaState>,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionRow(list.name, list.titles.distinctBy { it.id }, key = { it.id.value }, modifier) { title ->
        PosterCard(
            title = title.name,
            mediaId = title.id,
            onClick = { onMetadataClick(title.id) },
            onPlayClick = null,
            state = userStates[title.id],
        )
    }
}

/** Trailers, interviews and the like, which are played from here. */
@Composable
internal fun ExtrasRow(
    extras: List<BonusFile>,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionRow("Extras", extras, key = { it.mediaLinkId.value }, modifier) { extra ->
        Row(
            modifier = Modifier
                .focusHighlight()
                .focusShape(Corners.medium)
                .playsWithKey { onPlayClick(extra.mediaLinkId) }
                .clickable(onClickLabel = "Play", role = Role.Button) { onPlayClick(extra.mediaLinkId) }
                .background(CardColor)
                .padding(Space.s)
                .width(240.dp)
                // The names of the others can take two lines.
                .heightIn(min = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = extra.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (extra.summary.isNotEmpty()) {
                    Text(
                        text = extra.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryTextColor,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CollectionRow(
    collections: List<MediaCollection>,
    onCollectionClick: (collectionId: CollectionId) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionRow("Collections", collections, key = { it.id.value }, modifier) { collection ->
        CollectionCard(collection, { onCollectionClick(collection.id) }, width = windowSize.stillWidth)
    }
}

@Composable
internal fun PeopleRow(
    people: List<PersonModel>,
    onPersonClick: (personId: TagId) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionRow("Cast & crew", people, key = { it.key }, modifier) { model ->
        PersonCard(model, onClick = { onPersonClick(model.person.id) })
    }
}

/** Only the picture shows the focus and presses, a frame around its texts would be larger than the cards of titles. */
@Composable
private fun PersonCard(
    model: PersonModel,
    onClick: () -> Unit,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val interactions = remember { MutableInteractionSource() }
    var isFocused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .padding(start = if (model.startsGroup) Space.l else 0.dp)
            .keepsFocus()
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(interactions, indication = null, onClickLabel = "Show titles", role = Role.Button, onClick = onClick)
            .padding(4.dp)
            // Names are often longer than the picture, above all with a language.
            .width(
                personImageSize + when {
                    isTelevision && model.language != null -> Space.xl
                    isTelevision || model.language != null -> Space.m
                    else -> 0.dp
                },
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PersonImage(
            person = model.person,
            size = personImageSize,
            modifier = Modifier
                .focusRing(CircleShape, isFocused)
                .clip(CircleShape)
                .indication(interactions, ripple(enableFocusIndication = false)),
        )
        val typography = MaterialTheme.typography
        val nameStyle = if (isTelevision || model.language != null) typography.titleSmall else typography.titleMedium
        Box(contentAlignment = Alignment.Center) {
            // As high as the names without a language, which are larger.
            if (!isTelevision && model.language != null) Text("", Modifier.clearAndSetSemantics {}, style = typography.titleMedium)
            // The end of a long name is cut off, but never the language.
            Row(Modifier.clearAndSetSemantics { text = AnnotatedString(model.spokenName) }) {
                Text(
                    text = model.person.name,
                    style = nameStyle,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                model.language?.let { Text(" (${it.label})", style = nameStyle, maxLines = 1) }
            }
        }
        // Always as high, otherwise the page would move while the row is scrolled.
        Text(
            text = model.role,
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryTextColor,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            minLines = 2,
            maxLines = 2,
            modifier = if (model.role.isEmpty()) Modifier.clearAndSetSemantics {} else Modifier,
        )
    }
}

@Composable
internal fun InformationSection(
    information: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    // The ring of the focus stays as far from the end of the window as from the text at the start.
    val end = screenMargin
    Column(
        modifier = modifier.padding(end = (screenEndMargin - end).coerceAtLeast(0.dp)).scrollsWithKeys().padding(bottom = Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        SectionHeader("Details")
        information.forEach { (label, value) ->
            Row(
                modifier = Modifier.padding(start = screenMargin, end = end).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                Text(label, Modifier.width(112.dp), style = MaterialTheme.typography.bodyMedium, color = SecondaryTextColor)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** The files with their technical details. */
@Composable
internal fun FilesSheet(
    files: List<FileModel>,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss) {
        SheetTitle(if (files.size == 1) "File" else "Files")
        Column(Modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            files.forEachIndexed { index, file ->
                FileCard(
                    file = file,
                    isOnly = files.size == 1,
                    onPlayClick = {
                        onDismiss()
                        onPlayClick(file.id)
                    },
                    isFirst = index == 0,
                )
            }
        }
    }
}

/** Of a title that is played or read as a whole. */
@Composable
internal fun FilesSheet(model: TitleFilesModel) {
    BottomSheet(model.onClose) {
        val files = model.files
        val onRetry = model.onRetry
        SheetTitle(model.title)
        when {
            onRetry != null -> ErrorState("Couldn't load the file details.", onRetry)

            files == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(Space.l))

            files.isEmpty() -> Text(
                "There are no files for this title.",
                Modifier.padding(horizontal = Space.l),
                color = SecondaryTextColor,
            )

            else -> Column(Modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                files.forEachIndexed { index, file ->
                    FileCard(file, isOnly = files.size == 1, onPlayClick = null, isFirst = index == 0)
                }
            }
        }
    }
}

@Composable
private fun FileCard(
    file: FileModel,
    isOnly: Boolean,
    onPlayClick: (() -> Unit)?,
    isFirst: Boolean,
) {
    var isExpanded by rememberSaveable(file.id.value) { mutableStateOf(isOnly) }
    val arrow = animateFloatAsState(if (isExpanded) 180f else 0f, if (prefersReducedMotion()) snap() else Motion.enter())
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Corners.medium)
            .background(CardColor),
    ) {
        Row(
            modifier = Modifier
                .takesFocus(isFirst)
                .focusShape(Corners.medium)
                .clickable(onClickLabel = if (isExpanded) "Hide details" else "Show details", role = Role.Button) {
                    isExpanded = !isExpanded
                }.semantics { stateDescription = if (isExpanded) "Expanded" else "Collapsed" }
                .padding(Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = file.fullLabel,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (file.label != file.name) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryTextColor,
                        maxLines = if (isExpanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
            }
            Icon(
                Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.graphicsLayer { rotationZ = arrow.value },
            )
        }
        AnimatedVisibility(visible = isExpanded, enter = fadeIn(Motion.enter()), exit = ExitTransition.None) {
            Column(
                modifier = Modifier.padding(start = Space.s, end = Space.s, bottom = Space.xxs),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                file.path?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = SecondaryTextColor) }
                if (!file.isAnalyzed) {
                    Text(
                        text = "This file hasn't been analyzed yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryTextColor,
                    )
                }
                Tracks("Video", file.video)
                Tracks("Audio", file.audio)
                Tracks("Subtitles", file.subtitles)
                if (onPlayClick != null) {
                    TextButton(onClick = onPlayClick, contentPadding = PaddingValues(horizontal = Space.xxs)) {
                        Text("Play this file", color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun Tracks(
    label: String,
    tracks: List<TrackModel>,
) {
    if (tracks.isEmpty()) return
    var showsAll by rememberSaveable { mutableStateOf(false) }
    val first = tracks.firstTracks()
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(
            text = if (tracks.size == 1) label else "$label · ${tracks.size}",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        (if (showsAll) tracks else first).forEachIndexed { index, track ->
            // Keys scroll through the others one by one.
            Track(track, if (index >= first.size) Modifier.scrollsWithKeys() else Modifier)
        }
        if (first.size < tracks.size) {
            TextButton(onClick = { showsAll = !showsAll }, contentPadding = PaddingValues(horizontal = Space.xxs)) {
                Text(if (showsAll) "Show fewer" else "Show all ${tracks.size}", color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun Track(
    track: TrackModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(track.name, style = MaterialTheme.typography.bodyMedium)
        if (track.details.isNotEmpty()) {
            Text(
                text = track.details,
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryTextColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
