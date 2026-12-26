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
package anystream.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import anystream.client.AnyStreamClient
import anystream.client.PlatformCoreBindings
import anystream.client.downloads.Downloads
import anystream.models.api.Notification
import anystream.ui.util.ChangedPictures
import anystream.ui.util.PictureChecks
import anystream.ui.util.RevalidatingCacheStrategy
import anystream.ui.util.asImageInterceptor
import anystream.ui.util.findStoredPicture
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.merge

/** Loads all pictures of the app. Like the image loader it stays when the system creates the window again. */
@SingleIn(AppScope::class)
@Inject
class Pictures(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Not the client of the API, which pictures could hold up. */
    private val httpClient by lazy { HttpClient(PlatformCoreBindings.provideHttpClientEngine()) }
    internal val changed = ChangedPictures()

    /** @param context of the app, not of a window. */
    @OptIn(ExperimentalCoilApi::class)
    internal fun createLoader(context: PlatformContext): ImageLoader {
        val checks = PictureChecks(scope, { SingletonImageLoader.get(context) }, context)
        val cacheStrategy = RevalidatingCacheStrategy(changed = changed, onOutdated = checks::start)
        return ImageLoader
            .Builder(context)
            .components {
                add(client.asImageInterceptor(findStored = { downloads?.findStoredPicture(it) }, onSlow = checks::start))
                add(KtorNetworkFetcherFactory(httpClient = { httpClient }, cacheStrategy = { cacheStrategy }))
            }.build()
    }
}

/** Uses [pictures] everywhere, and forgets those that changed on the server. */
@Composable
internal fun SetUpPictures(
    pictures: Pictures,
    client: AnyStreamClient,
) {
    val platformContext = LocalPlatformContext.current
    LaunchedEffect(pictures, client) {
        val received = client.notifications.notifications.filterIsInstance<Notification.MediaImageChanged>()
        merge(received, client.mediaEdit.imageChanges).collect { change ->
            pictures.changed.add(change.metadataId)
            val loaded = SingletonImageLoader.get(platformContext).memoryCache ?: return@collect
            loaded.keys.filter { "/${change.metadataId.value}/" in it.key }.forEach(loaded::remove)
        }
    }
    setSingletonImageLoaderFactory(pictures::createLoader)
}
