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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import anystream.LocalAnyStreamClient
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.state.LocalMediaImageVersions
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img

private const val LOGO_WIDTH = 840

/** Above the written title. Its room stays empty until it's loaded, and when that fails. */
@Composable
internal fun TitleLogo(id: MetadataId) {
    val client = LocalAnyStreamClient.current
    val version = LocalMediaImageVersions.current.version(id, ImageType.LOGO)
    val url = client.images.buildImageUrl("logo", id, LOGO_WIDTH) + if (version > 0L) "&t=$version" else ""
    key(url) {
        Div({
            classes("as-title-logo")
            attr("aria-hidden", "true")
        }) {
            Img(url, "") {
                ref { element ->
                    element.classList.add("is-loading")
                    element.onload = {
                        element.classList.remove("is-loading")
                        null
                    }
                    onDispose { element.onload = null }
                }
            }
        }
    }
}
