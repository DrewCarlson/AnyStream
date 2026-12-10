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
package anystream.service.plugins

import java.net.URLClassLoader
import java.nio.file.Path

/** What plugins use from the server, as both exchange these classes. */
private val SHARED_PACKAGES = listOf("anystream.plugin.api.", "kotlin.", "kotlinx.coroutines.")

/**
 * Loads the classes of one plugin. Everything but the plugin interface and Java itself has to be in its [jar], so its
 * libraries can have other versions than those of the server and of other plugins.
 */
internal class PluginClassLoader(
    id: String,
    jar: Path,
) : URLClassLoader("plugin-$id", arrayOf(jar.toUri().toURL()), SharedClasses)

private object SharedClasses : ClassLoader("plugin-api", ClassLoader.getPlatformClassLoader()) {
    override fun findClass(name: String): Class<*> {
        if (SHARED_PACKAGES.none(name::startsWith)) throw ClassNotFoundException(name)
        return PluginClassLoader::class.java.classLoader.loadClass(name)
    }
}
