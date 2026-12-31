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
package anystream.ui.books

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.api.BookAuthorResponse
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.seriesLabel
import anystream.presentation.books.summary
import anystream.ui.audiobook.AudiobookCard
import anystream.ui.components.PersonImage
import anystream.ui.media.ExpandableText
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.SectionRow
import anystream.ui.music.CoverPage
import anystream.ui.music.HeaderLayout
import anystream.ui.music.roundCoverHeight
import anystream.ui.theme.Space
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize

/**
 * Everything of an author, to read and to listen to.
 *
 * @param playingId the audiobook in the player.
 */
@Composable
internal fun BookAuthorScreen(
    model: BookAuthorScreenModel,
    playingId: MetadataId?,
    onBookClick: (MetadataId) -> Unit,
    onAudiobookClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) = Box(modifier) {
    CoverPage(model.state, "author", title = { it.name }, onBackClick) { author ->
        item(key = "author") { AuthorHeader(author) }
        author.about?.biography?.ifEmpty { null }?.let { biography ->
            item(key = "biography") {
                ExpandableText(biography, Modifier.padding(horizontal = screenMargin, vertical = Space.xs), isAlwaysReachable = true)
            }
        }
        if (author.books.isNotEmpty()) {
            item(key = "books") {
                SectionRow("Books", author.books, key = { it.id.value }) {
                    BookCard(it, onBookClick, width = windowSize.posterWidth, subtitle = it.seriesLabel, marks = model.marks)
                }
            }
        }
        if (author.audiobooks.isNotEmpty()) {
            item(key = "audiobooks") {
                SectionRow("Audiobooks", author.audiobooks, key = { it.id.value }) { book ->
                    AudiobookCard(
                        book = book,
                        onClick = onAudiobookClick,
                        width = windowSize.posterWidth,
                        subtitle = book.seriesLabel,
                        marks = model.marks.takeIf { book.id != playingId },
                    )
                }
            }
        }
    }
    BookMessage(model.marks)
}

@Composable
private fun AuthorHeader(author: BookAuthorResponse) {
    // Without a picture there are the initials.
    val person = Person(author.about?.id ?: TagId(author.name), author.name, tmdbId = null, hasPicture = author.about?.hasPicture == true)
    HeaderLayout(
        coverRatio = 1f,
        height = roundCoverHeight,
        cover = { PersonImage(person, roundCoverHeight, imageType = "authors") },
    ) { textAlign ->
        Text(
            text = author.name,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = textAlign,
            modifier = Modifier.semantics { heading() },
        )
        Text(author.summary(), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
    }
}
