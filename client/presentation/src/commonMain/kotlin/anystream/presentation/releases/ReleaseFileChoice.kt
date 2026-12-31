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
package anystream.presentation.releases

import anystream.models.api.DownloadReleaseBody
import anystream.models.api.ReleaseFileChoice
import anystream.presentation.downloads.formatBytes

/** A small dialog, for a release that has several files at its site. Nothing is downloaded until one is chosen. */
class ReleaseFileChoiceModel(
    /** Like "Which file?" */
    val title: String,
    val text: String,
    val files: List<ReleaseFileModel>,
    /** Without choosing one. */
    val onDismiss: () -> Unit,
    /** The pages about the release, where more is known about its files. */
    val links: List<ReleaseLink> = emptyList(),
)

class ReleaseFileModel(
    val id: String,
    val name: String,
    /** What else is known, like its size. Null when nobody knows anything. */
    val text: String?,
    /** Downloads this one and closes the dialog. */
    val onChoose: () -> Unit,
)

/** @param name of the release or title. */
internal fun ReleaseFileChoice.toModel(
    name: String,
    links: List<ReleaseLink> = emptyList(),
    onChoose: (fileId: String) -> Unit,
    onDismiss: () -> Unit,
): ReleaseFileChoiceModel {
    val titles = files.groupingBy { it.title }.eachCount()
    val haveSameName = files.size > 1 && titles.size == 1
    return ReleaseFileChoiceModel(
        title = "Which file?",
        text = "There are ${files.size} files for $name. " +
            if (haveSameName) "The site doesn't say what is in them." else "Choose the one to download.",
        files = files.mapIndexed { index, file ->
            val isNumbered = titles.getValue(file.title) > 1 || file.title.isBlank()
            val size = file.sizeBytes?.takeIf { it > 0 }?.let(::formatBytes)
            val title = file.title.takeIf { isNumbered && !haveSameName && it.isNotBlank() }
            ReleaseFileModel(
                id = file.id,
                name = if (isNumbered) "File ${index + 1}" else file.title,
                text = listOfNotNull(title, size).joinToString(" · ").ifEmpty { null },
            ) { onChoose(file.id) }
        },
        onDismiss = onDismiss,
        links = links,
    )
}

internal fun DownloadReleaseBody.withFile(fileId: String) =
    DownloadReleaseBody(
        releaseId = releaseId,
        target = target,
        ignoresRefusals = ignoresRefusals,
        episodeOrder = episodeOrder,
        seeds = seeds,
        requestIds = requestIds,
        replacedFiles = replacedFiles,
        fileId = fileId,
    )
