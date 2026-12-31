/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

private val RENDER_NODES = Path.of("/dev/dri")
internal const val INTEL = "0x8086"
internal const val AMD = "0x1002"
internal const val NVIDIA = "0x10de"

/** The cards of other makers have their own platform. */
private val MAKERS = mapOf(INTEL to "Intel", AMD to "AMD", NVIDIA to "NVIDIA")

/**
 * @param maker the number that the PCI standard gave them, null when it isn't known.
 * @param model the number that the maker gave the card.
 */
internal class RenderNode(
    val path: Path,
    val maker: String?,
    val model: String? = null,
    val isIntegrated: Boolean? = null,
) {
    fun toDevice(
        idPrefix: String,
        platformName: String,
    ) = HardwareDevice(
        id = "$idPrefix-${path.name}",
        name = "${MAKERS[maker] ?: "Video accelerator"} ($platformName, ${path.name})",
        card = path.toString(),
        address = path.toString(),
        maker = maker,
        model = model,
        isIntegrated = isIntegrated,
    )
}

/** Linux has one for each graphics card. */
internal fun findRenderNodes(): List<RenderNode> =
    if (RENDER_NODES.isDirectory()) {
        RENDER_NODES
            .listDirectoryEntries("renderD*")
            .sortedBy { it.name.removePrefix("renderD").toIntOrNull() }
            .map { node ->
                val device = Path.of("/sys/class/drm/${node.name}/device")
                val maker = device.readNumber("vendor")
                val slot = runCatching { device.toRealPath().name }.getOrNull()
                RenderNode(node, maker, device.readNumber("device"), integratedGraphics(maker, slot))
            }
    } else {
        emptyList()
    }

/** Null for a card that isn't connected with PCI, like that of a small board. */
private fun Path.readNumber(file: String): String? = runCatching { resolve(file).readText().trim() }.getOrNull()

/** Intel processor graphics occupy device 2 on the root PCI bus. */
internal fun integratedGraphics(
    maker: String?,
    slot: String?,
): Boolean? =
    when {
        maker == NVIDIA -> false
        maker != INTEL || slot == null -> null
        slot.endsWith(":00:02.0") -> true
        slot.matches(Regex("[0-9a-f]{4}:[0-9a-f]{2}:[0-9a-f]{2}[.][0-7]")) -> false
        else -> null
    }
