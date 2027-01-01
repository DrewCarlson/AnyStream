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
package anystream.integration

import anystream.acquisition.download.BuiltInDownloadClients
import anystream.acquisition.download.DownloadClientFactory
import anystream.di.ServerScope
import anystream.library.files.DiskLibraryFiles
import anystream.library.files.LibraryFiles
import anystream.library.files.MeasuredFile
import anystream.metadata.testing.WireFixtures
import anystream.service.rename.ExclusiveMove
import anystream.util.PublicHttp
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.nio.file.FileSystem
import java.nio.file.Path

/** Answers requests to external services, or returns null to use the default response. */
typealias ExternalHttpHandler = MockRequestHandleScope.(HttpRequestData) -> HttpResponseData?

/** Reads the streams of a file, since FFmpeg can't open those of the tests. */
typealias MeasureFile = suspend (Path) -> MeasuredFile?

private class MeasuredLibraryFiles(
    private val files: LibraryFiles,
    private val measure: MeasureFile,
) : LibraryFiles by files {
    override suspend fun measure(path: Path): MeasuredFile? = measure.invoke(path)
}

@BindingContainer
class TestIOBindings(
    val fileSystem: FileSystem,
    private val httpHandler: ExternalHttpHandler = { null },
    private val wireHandler: ExternalHttpHandler = { null },
    private val downloadClients: DownloadClientFactory? = null,
    private val measure: MeasureFile? = null,
) {
    @SingleIn(ServerScope::class)
    @Provides
    fun provideFileSystem(): FileSystem = fileSystem

    @Provides
    fun provideExclusiveMove(): ExclusiveMove =
        ExclusiveMove { _, from, to, _ ->
            check(from.fileSystem === fileSystem && to.fileSystem === fileSystem)
            java.nio.file.Files
                .move(from, to)
        }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideHttpClient(): HttpClient {
        val fixtureHandler = WireFixtures.wireRequestHandler()
        val engine = MockEngine { request ->
            if (request.url.host == "wire.anystream.dev") {
                wireHandler(request) ?: fixtureHandler(this, request)
            } else {
                // Image downloads or any other 3rd-party call: return empty 200.
                httpHandler(request) ?: respond(
                    content = byteArrayOf(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                )
            }
        }
        return HttpClient(engine) {
            install(ContentNegotiation) { json() }
        }
    }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideLibraryFiles(files: DiskLibraryFiles): LibraryFiles = measure?.let { MeasuredLibraryFiles(files, it) } ?: files

    @SingleIn(ServerScope::class)
    @Provides
    fun providePublicHttp(http: HttpClient): PublicHttp = PublicHttp { http }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideDownloadClientFactory(http: HttpClient): DownloadClientFactory = downloadClients ?: BuiltInDownloadClients(http.engine)
}
