/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import anystream.models.api.ReaderTheme
import anystream.presentation.books.EpubPages

/** The web view that shows the chapters. */
internal typealias EpubContent = @Composable (pages: EpubPages, modifier: Modifier) -> Unit

/** Null where EPUB files can't be read, because there is no web view: on desktops and on some boxes for TVs. */
@Composable
internal expect fun epubContent(): EpubContent?

/** Whether something else on this device can show a file, which isn't usual on TVs. */
@Composable
internal expect fun hasOtherReaders(): Boolean

internal val ReaderTheme.backgroundColor: Color get() = Color("ff${background.removePrefix("#")}".toLong(16))
