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

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.*
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.playerMediaLinkId
import anystream.presentation.library.LibraryScreenModel
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun LibraryScreen(screenModel: LibraryScreenModel) {
    when (screenModel) {
        is LibraryScreenModel.Loaded -> {
            if (screenModel.mediaItems.isEmpty()) {
                LibraryEmpty(screenModel.library)
            } else {
                val router = Router.current
                VerticalGridScroller(screenModel.mediaItems) { mediaItem ->
                    PosterCard(
                        title = {
                            LinkedText("/media/${mediaItem.mediaId}") {
                                Text(mediaItem.contentTitle)
                            }
                        },
                        metadataId = mediaItem.mediaId,
                        isAdded = true,
                        onPlayClicked = {
                            playerMediaLinkId.value = mediaItem.playableMediaLink?.id
                        }.takeIf { mediaItem.playableMediaLink != null },
                        onBodyClicked = {
                            router.navigate("/media/${mediaItem.mediaId}")
                        },
                    )
                }
            }
        }

        LibraryScreenModel.Loading -> {
            FullSizeCenteredLoader()
        }

        is LibraryScreenModel.LoadingFailed -> {
            Div({
                classes("as-media-empty")
                attr("role", "alert")
            }) {
                P { Text("Failed to load library") }
                Button({
                    classes("as-btn-secondary")
                    onClick { screenModel.onRetry() }
                }) { Text("Try again") }
            }
        }

        LibraryScreenModel.NotFound -> {
            Text("Library not found")
        }
    }
}

private data class LibraryEmptyConfig(
    val kind: EmptyStateKind,
    val headerSubtitle: String,
    val title: String,
    val body: String,
    val primaryLabel: String,
    val secondaryLabel: String,
    val features: List<String>,
)

private fun configFor(mediaKind: MediaKind): LibraryEmptyConfig =
    when (mediaKind) {
        MediaKind.MOVIE -> LibraryEmptyConfig(
            kind = EmptyStateKind.MOVIES,
            headerSubtitle = "0 titles",
            title = "No movies in your library yet.",
            body = "Add a folder that contains movie files and AnyStream will automatically " +
                "identify them, fetch posters, and metadata, and make them streamable " +
                "everywhere.",
            primaryLabel = "Add movies library",
            secondaryLabel = "Request a movie",
            features = listOf(
                "MP4, MKV, MOV, WebM",
                "HDR10, Dolby Vision",
                "Hardware transcoding",
            ),
        )

        MediaKind.TV -> LibraryEmptyConfig(
            kind = EmptyStateKind.SERIES,
            headerSubtitle = "0 shows",
            title = "No shows tracked yet.",
            body = "Add a folder of TV episodes (any standard naming like Show.S01E02 works) and " +
                "AnyStream will organize them into seasons, track new episodes, and keep you " +
                "watching across devices.",
            primaryLabel = "Add TV library",
            secondaryLabel = "Request a show",
            features = listOf(
                "Automatic season grouping",
                "New episode tracking",
                "Up-next & continue watching",
            ),
        )

        MediaKind.MUSIC -> LibraryEmptyConfig(
            kind = EmptyStateKind.MUSIC,
            headerSubtitle = "0 tracks",
            title = "No music in your library yet.",
            body = "Point AnyStream at a folder of audio files and we'll organize it by artist and " +
                "album, fetch cover art, and stream your collection to any device — on Wi-Fi or over " +
                "the web.",
            primaryLabel = "Add music library",
            secondaryLabel = "Browse genres",
            features = listOf(
                "FLAC, MP3, Opus, AAC",
                "Artist & album grouping",
                "Gapless playback",
            ),
        )

        else -> LibraryEmptyConfig(
            kind = EmptyStateKind.LIBRARY,
            headerSubtitle = "0 items",
            title = "This library is empty.",
            body = "Add a folder of ${mediaKind.libraryName.lowercase()} and AnyStream will scan it " +
                "and make everything available here.",
            primaryLabel = "Add a folder",
            secondaryLabel = "Back to search",
            features = emptyList(),
        )
    }

@Composable
private fun LibraryEmpty(library: Library) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val canRequest = Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val config = remember(library.mediaKind) { configFor(library.mediaKind) }

    Div({
        classes("overflow-auto")
        style {
            paddingTop(16.px)
            paddingBottom(60.px)
            paddingLeft(32.px)
            paddingRight(32.px)
        }
    }) {
        Div({
            classes("d-flex", "align-items-baseline", "justify-content-between")
            style { marginBottom(28.px) }
        }) {
            Div {
                H1({
                    style {
                        margin(0.px)
                        fontSize(44.px)
                        letterSpacing((-1.1).px)
                        fontWeight(700)
                    }
                }) { Text(library.name) }
                Div({
                    style {
                        opacity(0.55)
                        fontSize(13.px)
                        marginTop(4.px)
                    }
                }) { Text(config.headerSubtitle) }
            }
        }

        EmptyState(
            kind = config.kind,
            title = config.title,
            body = if (canConfigure) {
                config.body
            } else {
                "Ask your server administrator to add a ${library.mediaKind.libraryName.lowercase()} " +
                    "library. New items will appear here automatically."
            },
            primary = if (canConfigure) {
                EmptyAction(
                    label = config.primaryLabel,
                    icon = "bi-plus-lg",
                    onClick = { router.navigate("/settings/library") },
                )
            } else {
                null
            },
            secondary = if (canRequest) {
                EmptyAction(
                    label = config.secondaryLabel,
                    icon = "bi-search",
                    onClick = { router.navigate("/search") },
                )
            } else {
                null
            },
        ) {
            if (config.features.isNotEmpty()) {
                EmptyFeatureRow(config.features)
            }
        }
    }
}
