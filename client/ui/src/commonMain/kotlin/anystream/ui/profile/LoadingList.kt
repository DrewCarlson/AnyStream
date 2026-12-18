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
package anystream.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.theme.Space
import anystream.ui.util.listWidth

/** Enough for the highest window. */
private const val ROWS = 16

/** The place of a list whose rows have a small poster, a title and a line about it. */
@Composable
internal fun LoadingList() {
    Skeleton(Modifier.fillMaxSize().clipToBounds()) {
        Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).listWidth().padding(top = Space.xs)) {
            repeat(ROWS) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SkeletonBox(Modifier.size(width = 48.dp, height = 72.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        SkeletonBox(Modifier.fillMaxWidth(0.5f).height(Space.m))
                        SkeletonBox(Modifier.fillMaxWidth(0.3f).height(Space.s))
                    }
                }
            }
        }
    }
}
