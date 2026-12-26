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

import kotlinx.serialization.Serializable

@Serializable
enum class ProblemCode(
    val blocking: Boolean,
    val retriable: Boolean,
) {
    PATH_UNAVAILABLE(blocking = true, retriable = true),
    FILE_UNREADABLE(blocking = true, retriable = true),
    PROBE_FAILED(blocking = true, retriable = true),
    NO_MATCH(blocking = true, retriable = false),
    NEEDS_EPISODE(blocking = true, retriable = false),
    WRONG_MEDIA_TYPE(blocking = true, retriable = false),
    PROVIDER_UNAVAILABLE(blocking = true, retriable = true),

    /** The provider is still loading the title. The server asks again by itself, only then it becomes a real problem. */
    WAITING_FOR_DETAILS(blocking = false, retriable = true),
    UNCERTAIN_MATCH(blocking = false, retriable = false),
    UNSUPPORTED(blocking = true, retriable = false),
    DEPENDENCY_FAILED(blocking = true, retriable = true),
    IMAGE_FAILED(blocking = false, retriable = true),
    INTERNAL(blocking = true, retriable = true),
    ;

    /** Shown in Needs attention; background problems only appear on the file and its run. */
    val needsAttention: Boolean get() = this != IMAGE_FAILED && this != WAITING_FOR_DETAILS
}

@Serializable
enum class RunCause {
    USER,
    WATCHER,
    SCHEDULE,
    STARTUP,
    SYSTEM,
}

@Serializable
enum class ItemChangeKind {
    MATCHED,
    MATCH_CHANGED,
    MANUALLY_MATCHED,
    ANALYZED,
    METADATA_UPDATED,
    IMAGES_UPDATED,
    RESOLVED,
}
