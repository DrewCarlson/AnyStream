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
package anystream.client.util

import anystream.models.api.FolderView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView

/** Whether the run is about the files of a folder. Refreshing the metadata of a title says nothing about its folder. */
val OperationSummaryView.changesFolder: Boolean
    get() = kind == OperationKindView.SCAN || kind == OperationKindView.IDENTIFY

/** The scan or file matching in the folder at the moment, also when something else was started later. */
val FolderView.activeScan: OperationSummaryView?
    get() = activeOperation?.takeIf { it.changesFolder } ?: latestScan?.takeIf { it.pendingCount + it.runningCount > 0 }
