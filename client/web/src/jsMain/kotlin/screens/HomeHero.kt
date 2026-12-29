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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.IconButton
import anystream.components.PosterImage
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import anystream.components.media.TitleLogo
import anystream.models.ImageType
import anystream.playerMediaLinkId
import anystream.presentation.media.MediaCardModel
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

private const val TITLE_ID = "home-hero-title"

/** The title at the top of the home screen. [isContinued] says why it is there. */
@Composable
internal fun HomeHero(
    card: MediaCardModel,
    isContinued: Boolean,
    menu: ContextMenuState,
    menuItems: List<ContextMenuItem>,
) {
    Section({
        classes("as-home-hero")
        attr("aria-labelledby", TITLE_ID)
    }) {
        Div({
            classes("as-home-hero-backdrop")
            attr("aria-hidden", "true")
        }) {
            val episode = card.showId?.let { CardImage(card.metadataId) }
            PosterImage(listOfNotNull(CardImage(card.titleId, ImageType.BACKDROP), episode), card.title, 1920, isMain = true)
        }
        Div({ classes("as-home-hero-content") }) {
            P({ classes("as-home-hero-reason") }) {
                Text(
                    when {
                        !isContinued -> "Recently added"
                        card.remaining == null -> "Up next"
                        else -> "Continue watching"
                    },
                )
            }
            if (card.hasLogo) TitleLogo(card.titleId)
            H2({ id(TITLE_ID) }) { Text(card.title) }
            if (card.facts.isNotEmpty()) P({ classes("as-home-hero-facts") }) { Text(card.facts.joinToString(" · ")) }
            card.state?.progress?.let { progress ->
                Div({
                    classes("as-home-hero-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width((progress * 100).percent) } }) }
            }
            HeroActions(card, menu, menuItems)
        }
    }
}

@Composable
private fun HeroActions(
    card: MediaCardModel,
    menu: ContextMenuState,
    menuItems: List<ContextMenuItem>,
) {
    val play = card.play
    Div({ classes("as-home-hero-actions") }) {
        if (play != null) {
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                attr("aria-label", "${play.label} ${card.title}")
                onClick { playerMediaLinkId.value = play.mediaLinkId }
            }) {
                BiIcon("bi-play-fill")
                Text(play.label)
            }
        }
        CardLink("/media/${card.titleId}", {
            classes(if (play == null) "as-btn-primary" else "as-btn-secondary")
            attr("aria-label", "Details for ${card.title}")
        }) {
            BiIcon("bi-info-circle")
            Text("Details")
        }
        if (menuItems.isNotEmpty()) MoreButton(menu, menuItems)
    }
}

/** The [menu] is outside of the hero, which would cut it off. */
@Composable
private fun MoreButton(
    menu: ContextMenuState,
    items: List<ContextMenuItem>,
) {
    var button by remember { mutableStateOf<HTMLElement?>(null) }
    IconButton(
        icon = "bi-three-dots",
        label = "More",
        attrs = {
            attr("aria-haspopup", "menu")
            attr("aria-expanded", menu.isOpenFrom(button).toString())
        },
    ) { event ->
        val element = event.currentTarget as HTMLElement
        button = element
        if (menu.isOpenFrom(element)) menu.close() else menu.openFrom(element, items)
    }
}

@Composable
internal fun HomeHeroSkeleton() {
    Div({ classes("as-home-hero") }) {
        Div({ classes("as-home-hero-content") }) { TextSkeleton() }
    }
}
