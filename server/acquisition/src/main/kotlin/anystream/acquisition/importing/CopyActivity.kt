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

import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.CopyStep
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap

/** What the imports that copy files do right now. */
@SingleIn(ServerScope::class)
@Inject
class CopyActivity {
    class Copying(
        val step: CopyStep,
        /** From 0 to 1, where half of it is comparing. */
        val progress: Float,
    )

    /** One file of a download. */
    class Meter internal constructor(
        private val totalBytes: Long,
        /** Of the files before this one. */
        private val doneBytes: Long,
        private val fileBytes: Long,
        private val report: (Copying) -> Unit,
    ) {
        private var step = CopyStep.COPYING
        private var bytes = 0L

        /** From the start of the file. */
        fun start(step: CopyStep) {
            this.step = step
            bytes = 0
            add(0)
        }

        fun add(count: Long) {
            bytes += count
            val steps = if (step == CopyStep.COPYING) bytes else fileBytes + bytes
            val progress = if (totalBytes == 0L) 1.0 else (doneBytes * 2 + steps).toDouble() / (totalBytes * 2)
            report(Copying(step, progress.toFloat().coerceIn(0f, 1f)))
        }
    }

    private val present = ConcurrentHashMap<AcquisitionId, Copying>()

    fun find(id: AcquisitionId): Copying? = present[id]

    fun createMeter(
        id: AcquisitionId,
        totalBytes: Long,
        doneBytes: Long,
        fileBytes: Long,
    ) = Meter(totalBytes, doneBytes, fileBytes) { present[id] = it }

    fun finish(id: AcquisitionId) {
        present -= id
    }
}
