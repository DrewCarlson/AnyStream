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
package anystream.acquisition.importing

import anystream.models.AcquisitionId
import anystream.models.AcquisitionState

/** Brings finished downloads into the library, those of the same folder one after the other. */
interface Importer {
    /**
     * Goes on with all downloads that are [AcquisitionState.IMPORTING], from the last step of each file. Has to run before the
     * first scan, and returns when no file is at a step in between anymore. The rest continues in the background.
     */
    suspend fun start()

    /**
     * The download is [AcquisitionState.IMPORTING] now. Returns right away. Asking for the same again does nothing.
     *
     * @param replacesFile whether the files that were in the way may be moved into the recycle bin, as a person has allowed it.
     */
    fun request(
        id: AcquisitionId,
        replacesFile: Boolean = false,
    )

    /**
     * Goes on with an import that nobody works on, like after an error. Does nothing when it's running, or was cancelled a
     * moment ago.
     */
    fun resume(id: AcquisitionId)

    /**
     * Starts no other file of the download. Waits until the present one is completely imported, or not at all. Files that
     * are in the library stay there.
     */
    suspend fun cancel(id: AcquisitionId)
}
