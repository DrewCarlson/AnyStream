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
package anystream.acquisition

import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.api.AcquisitionProblem
import anystream.models.api.RefusedRelease
import anystream.models.api.ReleaseFileChoice

/** Something that a person asked for wasn't done. Problems of a client are a [anystream.acquisition.download.DownloadClientException]. */
class AcquisitionException(
    val problem: AcquisitionProblem,
    /** Set when a site is the reason. */
    val providerProblem: ProviderProblem? = null,
    /** What speaks most against a release that was suggested. */
    val refusal: Refusal? = null,
    /** What speaks against a release that was chosen from a search. */
    val refused: RefusedRelease? = null,
    cause: Throwable? = null,
) : Exception("Download: $problem", cause)

/** Somebody has to choose one of several files, nothing was downloaded yet. */
class FileChoiceException(
    val choice: ReleaseFileChoice,
) : Exception("The release has several files")
