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
package anystream.di

import android.content.Context
import anystream.client.CoreBindings
import anystream.client.downloads.Downloads
import anystream.ui.downloads.MediaTransfers
import anystream.ui.launcher.WatchNextPublisher
import anystream.ui.util.ActivityProvider
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides

@DependencyGraph(
    scope = AppScope::class,
    bindingContainers = [CoreBindings::class],
)
interface AndroidAppGraph : AppGraph {
    val context: Context
    val activityProvider: ActivityProvider
    val watchNextPublisher: WatchNextPublisher

    /** Null on televisions. */
    val downloads: Downloads?
    val mediaTransfers: MediaTransfers?

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(
            @Provides context: Context,
        ): AndroidAppGraph
    }
}
