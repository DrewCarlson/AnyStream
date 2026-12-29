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
package anystream.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.presentation.media.MediaScreenModel
import anystream.ui.ScreenFixture
import anystream.ui.featuredHomeModel
import anystream.ui.home.HomeScreen
import anystream.ui.media.MediaScreen
import anystream.ui.movieModel
import anystream.ui.util.ImageProvider
import anystream.ui.util.LocalImageProvider
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.emptyFlow
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TitleLogoTest :
    FunSpec({
        val folder = tempdir()

        fun logo(
            width: Int,
            height: Int,
        ): File =
            folder.resolve("$width-$height.png").also { file ->
                val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
                image.createGraphics().run {
                    color = Color.WHITE
                    fillOval(0, 0, width, height)
                    dispose()
                }
                ImageIO.write(image, "png", file)
            }

        val missing = folder.resolve("missing.png")
        val logos = listOf(logo(600, 120), logo(200, 400), missing)

        val details = movieModel.copy(details = movieModel.details.copy(hasLogo = true))
        val name = details.details.name

        test("a logo stands above the title and moves nothing") {
            fun place(
                model: MediaScreenModel.Loaded,
                file: File,
                width: Int,
                height: Int,
            ) = ScreenFixture(
                width = width,
                height = height,
                isTelevision = height == 540,
                hasTabs = false,
                screens = mapOf("title" to { WithLogo(file) { MediaScreen(model, {}, {}, {}, {}) } }),
            ).use { screen ->
                screen.names shouldContain name
                screen.boundsOf("Resume").bottom shouldBeLessThan height.toFloat()
                screen.boundsOf(name).run { left to top }
            }
            listOf(390 to 844, 1200 to 900, 960 to 540).forEach { (width, height) ->
                val places = logos.map { place(details, it, width, height) }
                places.toSet().size shouldBe 1
                // Pages with one aren't longer, except on TVs, where the title is close to the top.
                if (height != 540) places.first() shouldBe place(movieModel, logos.first(), width, height)
            }
        }

        test("the start of the home screen stays as high with a logo as without one that can be loaded") {
            val featured = featuredHomeModel.featured!!.copy(hasLogo = true)
            val buttons = logos.map { file ->
                ScreenFixture(isTelevision = false) {
                    WithLogo(file) { HomeScreen(featuredHomeModel.copy(featured = featured), {}, {}, {}, emptyFlow()) }
                }.use { screen ->
                    screen.names shouldContain "Featured"
                    screen.boundsOf("Details")
                }
            }
            buttons.toSet().size shouldBe 1
        }

        test("the rows of a TV stay where they are when a title has a logo") {
            val section = featuredHomeModel.sections.first()

            fun row(hasLogo: Boolean) =
                ScreenFixture {
                    val sections = listOf(section.copy(cards = section.cards.map { it.copy(hasLogo = hasLogo) }))
                    WithLogo(logos.first()) { HomeScreen(featuredHomeModel.copy(sections = sections), {}, {}, {}, emptyFlow()) }
                }.use { screen ->
                    screen.names shouldContain "Selected: ${section.cards.first().title}"
                    screen.boundsOf("Watching 2")
                }
            row(hasLogo = true) shouldBe row(hasLogo = false)
        }
    })

/** Everything but logos is missing. */
@Composable
private fun WithLogo(
    file: File,
    content: @Composable () -> Unit,
) {
    val images = object : ImageProvider {
        override fun url(
            imageType: String,
            metadataId: MetadataId,
            width: Int,
        ): String = "file://${file.path}".takeIf { imageType == "logo" } ?: "file:///missing"

        override fun url(
            imageType: String,
            tagId: TagId,
            width: Int,
        ): String = "file:///missing"
    }
    CompositionLocalProvider(LocalImageProvider provides images, content)
}
