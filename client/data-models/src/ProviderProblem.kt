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
package anystream.models

/** Why a site couldn't be searched, or didn't give a release. */
enum class ProviderProblem {
    UNREACHABLE,

    /** Took longer than a search waits. */
    TOO_SLOW,

    /** The site wants to see a browser or a person, or it's blocked by the internet provider. */
    BLOCKED,

    /** The site sends the server to another address, which can be its new one. It isn't followed there. */
    MOVED,

    /** No more requests are allowed for now, by the site or by the settings. */
    LIMIT_REACHED,

    /** The key is wrong or missing. Nothing is asked until the settings change. */
    LOGIN_REFUSED,

    /** The site has changed, or something else has that address. */
    UNEXPECTED_ANSWER,

    /** The site doesn't have the release anymore. */
    NOT_FOUND,

    /** The site only gives its files to those who post thanks, which isn't allowed in its settings. */
    THANKS_NEEDED,
}

internal object ProviderProblemSerializer : TolerantEnumSerializer<ProviderProblem>(ProviderProblem.entries)
