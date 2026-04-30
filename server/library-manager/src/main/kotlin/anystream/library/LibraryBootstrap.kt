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
                coordinator.addLibraryRoot(library.id, directory.normalize().absolutePathString())
            }
        }
    }
}
