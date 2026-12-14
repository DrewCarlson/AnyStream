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
package anystream.ui.util

import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.darwin.dispatch_queue_create
import kotlin.concurrent.Volatile

/** Watches the network as long as the app runs, since the system tells it only later. */
internal class IosMobileData : MobileData {
    @Volatile
    private var isExpensive = false

    private val monitor = nw_path_monitor_create()

    init {
        // The main thread is busy while the app starts.
        nw_path_monitor_set_queue(monitor, dispatch_queue_create("anystream.network", null))
        nw_path_monitor_set_update_handler(monitor) { path -> isExpensive = nw_path_is_expensive(path) }
        nw_path_monitor_start(monitor)
    }

    override fun isActive(): Boolean = isExpensive
}
