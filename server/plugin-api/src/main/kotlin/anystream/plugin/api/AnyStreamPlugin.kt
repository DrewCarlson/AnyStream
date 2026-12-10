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
package anystream.plugin.api

import kotlinx.coroutines.CoroutineScope
import java.nio.file.Path

/**
 * The version of this interface, which a plugin names in its manifest. Additions that don't break existing plugins
 * raise it as well, so that an older server refuses a plugin that needs them.
 */
public const val PLUGIN_API_VERSION: Int = 1

/**
 * What a plugin consists of. The manifest names the class, which needs a constructor without parameters.
 *
 * The server reads the properties once after [start], so they can be set there. All functions of a plugin
 *  - can be called at the same time,
 *  - may throw anything, which the server logs and shows to administrators,
 *  - are cancelled when they take too long.
 */
public abstract class AnyStreamPlugin {
    /** Finds titles that the server itself doesn't know. */
    public open val metadataProvider: MetadataProvider? get() = null

    /** Finds subtitles, in addition to those the server finds itself. */
    public open val subtitleProvider: SubtitleProvider? get() = null

    /** Is told what happens on the server. */
    public open val notifier: Notifier? get() = null

    /** Regular work, each with its own id. */
    public open val tasks: List<ScheduledTask> get() = emptyList()

    /**
     * Prepares everything else. The plugin is not used when it fails. After a change of the settings, the server stops
     * the plugin and starts a new instance.
     */
    public abstract suspend fun start(context: PluginContext)

    /** Closes connections and files. Isn't called when the server ends unexpectedly or [start] failed. */
    public open suspend fun stop() {}
}

/** What the server gives to a plugin. */
public interface PluginContext {
    /** The values of all settings in the manifest by their key. Empty when there is neither a value nor a default. */
    public val settings: Map<String, String>

    /** An existing folder that belongs to the plugin and stays when it is updated. */
    public val dataPath: Path

    /** For work next to the calls of the server, it is cancelled when the plugin stops. */
    public val scope: CoroutineScope

    /** Writes to the log of the server, which administrators can download. Never log secrets. */
    public val log: PluginLog
}

public interface PluginLog {
    public fun debug(message: String)

    public fun info(message: String)

    public fun warn(
        message: String,
        cause: Throwable? = null,
    )

    public fun error(
        message: String,
        cause: Throwable? = null,
    )
}

/** Tells users why something isn't possible at the moment, like a limit that is reached. It doesn't count as a failure. */
public class UserMessageException(
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
