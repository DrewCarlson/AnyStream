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

import kotlin.time.Duration

/** Regular work, that administrators see and can start in the settings of the server. */
public interface ScheduledTask {
    /** Lowercase letters, digits and hyphens. */
    public val id: String

    public val name: String

    public val description: String

    /** From one start to the next, at least a minute. It also runs some minutes after the server or the plugin started. */
    public val interval: Duration

    /** Never runs twice at the same time, and is cancelled after 6 hours. */
    public suspend fun run()
}
