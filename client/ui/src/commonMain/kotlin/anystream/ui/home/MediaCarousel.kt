/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.home

import androidx.compose.desktop.ui.tooling.preview.Preview
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.ui.theme.AppTheme
import anystream.ui.util.LocalImageProvider
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter

@Composable
internal fun MediaCarousel(
    pagerState: PagerState,
    media: List<Pair<Movie, MediaLink?>>,
    onClick: (MetadataId) -> Unit,
) {
    HorizontalPager(pagerState, modifier = Modifier.height(375.dp)) { page ->
        val movie = media[page].first
        Box(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open details") { onClick(movie.id) },
        ) {
            val imageUrlBuilder = LocalImageProvider.current
            val painter = rememberAsyncImagePainter(
                // todo: restore size selection w1920_and_h800_multi_faces
                model = imageUrlBuilder.url("backdrop", movie.id),
            )
            val state by painter.state.collectAsState()
            Box(
                modifier = Modifier.height(375.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                when (state) {
                    is AsyncImagePainter.State.Success -> {
                        Image(
                            painter = painter,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }

                    is AsyncImagePainter.State.Loading -> {
                        Box(Modifier.size(375.dp).background(color = Color(0xFFBDBDBD)))
                    }

                    AsyncImagePainter.State.Empty -> {
                        Unit
                    }

                    is AsyncImagePainter.State.Error -> {
                        Unit
                    }
                }
            }

            Spacer(
                Modifier
                    .height(230.dp)
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0x00181A20),
                                Color(0xFF181A20),
                            ),
                        ),
                    ),
            )

            Column(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 40.dp),
            ) {
                Text(
                    movie.title,
                    style = MaterialTheme.typography.headlineMedium,
                )
                Spacer(Modifier.height(8.dp))
                /*
                TODO: Restore genre labels
                Text(
                    media[pagerState.currentPage].first.genres.map { it.name }.take(3)
                        .joinToString(),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.2.sp,
                    ),
                )*/
            }
        }
    }
}

@Preview
@Composable
private fun MediaCarousel_Preview() =
    AppTheme {
        MediaCarousel(rememberPagerState(0) { 5 }, media = listOf(), onClick = {})
    }
