/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.config

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists

/**
 * Lookup function for environment variables. Swappable so tests can inject a fake without mutating the
 * JVM-global process environment via reflection. Production callers should never reassign this.
 */
internal var envLookup: (String) -> String? = System::getenv
internal var getPath: (String) -> Path = { FileSystems.getDefault().getPath(it) }

private fun env(name: String): String? = envLookup(name)?.takeIf { it.isNotBlank() }

@OptIn(ExperimentalSerializationApi::class)
@Poko
@Serializable
class AnyStreamConfig(
    // Not part of the generated file, where they would hide later changes of the environment variables.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val port: Int = env("PORT")?.toIntOrNull() ?: 8888,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val host: String = env("HOST") ?: "0.0.0.0",
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("base_url")
    val baseUrl: String? = env("BASE_URL"),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val web: WebConfig = WebConfig(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val paths: PathsConfig = PathsConfig(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val transcoding: TranscodingConfig = TranscodingConfig(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val network: NetworkConfig = NetworkConfig(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(DatabaseUrlSerializer::class)
    @SerialName("database_url")
    val databaseUrl: String = env("DATABASE_URL")
        ?.let { "jdbc:sqlite:${getPath(it).normalize().absolutePathString()}" }
        ?: "jdbc:sqlite:${paths.data.resolve("anystream.db")}",
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val qbittorrent: QbittorrentCredentials? = env("QBT_URL")?.let {
        QbittorrentCredentials(url = it, user = env("QBT_USER").orEmpty(), password = env("QBT_PASSWORD").orEmpty())
    },
    val oidc: Oidc = Oidc(enable = false),
    val libraries: LibrariesConfig = LibrariesConfig(),
) {
    @Poko
    @Serializable
    class Oidc(
        val enable: Boolean = false,
        val provider: Provider? = null,
    ) {
        @Poko
        @Serializable
        class Provider(
            val name: String,
            @SerialName("endpoint")
            val endpoint: String,
            @SerialName("client_id")
            val clientId: String,
            @SerialName("client_secret")
            val clientSecret: String,
            @SerialName("admin_group")
            val adminGroup: String = "anystream-admin",
            @SerialName("viewer_group")
            val viewerGroup: String = "anystream-viewer",
            @SerialName("groups_field")
            val groupsField: String = "groups",
            @SerialName("username_fields")
            val usernameFields: List<String> = listOf("preferred_username", "username"),
            val scopes: List<String> = listOf("openid", "profile", "email", "groups"),
            @SerialName("link_by_username")
            val linkByUsername: Boolean = false,
        )
    }

    @Poko
    @Serializable
    class QbittorrentCredentials(
        val url: String,
        val user: String,
        val password: String,
    )

    @Poko
    @Serializable
    class LibrariesConfig(
        val tv: LibraryConfig = LibraryConfig(),
        val movies: LibraryConfig = LibraryConfig(),
        val music: LibraryConfig = LibraryConfig(),
        val audiobooks: LibraryConfig = LibraryConfig(),
        val books: LibraryConfig = LibraryConfig(),
    )

    @Poko
    @Serializable
    class LibraryConfig(
        @Serializable(PathListSerializer::class)
        val directories: List<Path> = emptyList(),
    )

    @Poko
    @Serializable
    class WebConfig(
        val enable: Boolean = true,
        @Serializable(PathSerializer::class)
        val path: Path? = env("WEB_PATH")?.let(::Path),
    )

    @Poko
    @Serializable
    class PathsConfig(
        @Serializable(PathSerializer::class)
        @SerialName("data_path")
        val data: Path = env("DATA_PATH")?.let(getPath)
            ?: getPath(System.getProperty("user.home")).resolve("anystream"),
        @Serializable(PathSerializer::class)
        @SerialName("transcode_path")
        val transcode: Path = env("TRANSCODE_PATH")?.let(getPath) ?: getPath("/tmp"),
        @Serializable(PathSerializer::class)
        @SerialName("ffmpeg_path")
        val ffmpeg: Path = env("FFMPEG_PATH")?.let(getPath)
            ?: findInstalledFfmpeg()
            ?: data.resolve("ffmpeg"),
    ) {
        /** Only used by this server, others on the same computer can have the same [transcode] path. */
        val streams: Path
            get() = transcode.resolve(
                "anystream-streams-%08x".format(
                    data
                        .toAbsolutePath()
                        .normalize()
                        .toString()
                        .hashCode(),
                ),
            )
    }

    @Poko
    @Serializable
    class TranscodingConfig(
        /** Encode video on the graphics card when that works, instead of always in software. */
        @SerialName("hardware_encoding")
        val hardwareEncoding: Boolean = env("HARDWARE_ENCODING")?.trim()?.lowercase() !in setOf("false", "off", "no", "0"),
        /** Encode to HEVC and AV1 when the player supports them and the hardware is fast enough, instead of always to H.264. */
        @SerialName("efficient_codecs")
        val efficientCodecs: Boolean = env("EFFICIENT_CODECS")?.trim()?.lowercase() in setOf("true", "on", "yes", "1"),
    )

    @Poko
    @Serializable
    class NetworkConfig(
        /** The addresses and networks of reverse proxies, whose forwarded headers are believed. */
        @SerialName("trusted_proxies")
        val trustedProxies: List<String> = env("TRUSTED_PROXIES")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
            ?: PRIVATE_NETWORKS,
    )
}

/** Proxies usually run on the same computer, in a container or at home. The internet is never part of it. */
internal val PRIVATE_NETWORKS = listOf(
    "127.0.0.0/8",
    "10.0.0.0/8",
    "172.16.0.0/12",
    "192.168.0.0/16",
    "::1",
    "fc00::/7",
)

private val FFMPEG_FOLDERS = listOf(
    "/usr/bin",
    "/usr/local/bin",
    "/opt/homebrew/bin",
    "/opt/local/bin",
    "/usr/lib/jellyfin-ffmpeg",
    "C:\\Program Files\\ffmpeg\\bin",
    "C:\\ProgramData\\chocolatey\\bin",
)

private fun findInstalledFfmpeg(): Path? =
    (env("PATH").orEmpty().split(File.pathSeparator).filter(String::isNotBlank) + FFMPEG_FOLDERS)
        // The PATH can contain anything.
        .mapNotNull { runCatching { getPath(it) }.getOrNull() }
        .firstOrNull(Path::hasFfmpeg)

internal fun Path.hasFfmpeg(): Boolean = listOf("ffmpeg", "ffprobe").all { resolve(it).exists() || resolve("$it.exe").exists() }
