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
package anystream.library

import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.models.MediaKind
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.Path
import kotlin.io.path.absolutePathString

/**
 * One-shot helper invoked from [Application.module] on startup. Inserts the
 * default `(MediaKind, Library)` rows the first time the database boots, then
 * dispatches `AddLibraryRoot` commands for every preconfigured directory.
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryBootstrap(
    private val libraryDao: LibraryDao,
    private val coordinator: LibraryCoordinator,
) {
    suspend fun initializeLibraries(preconfiguredDirectories: Map<MediaKind, List<Path>>) {
        if (!libraryDao.insertDefaultLibraries()) return
        libraryDao.all().forEach { library ->
            val directories = preconfiguredDirectories[library.mediaKind] ?: return@forEach
            directories.forEach { directory ->
                coordinator.addLibraryRoot(
                    library.id,
                    directory.normalize().absolutePathString(),
                    cause = anystream.models.RunCause.STARTUP,
                )
            }
        }
    }
}
