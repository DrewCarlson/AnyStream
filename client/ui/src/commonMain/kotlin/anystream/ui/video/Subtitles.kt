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
package anystream.ui.video

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import anystream.client.isAtTop
import anystream.client.toSpans
import anystream.models.SubtitleCue

/** Compared to the height of the picture. */
private const val TEXT_HEIGHT = 0.052f
private const val TOP_MARGIN = 0.05f
private val MIN_TEXT_SIZE = 15.dp

/** Draw [cues] over the picture like [look], at least [bottomInset] above the lower end. */
@Composable
internal fun Subtitles(
    cues: List<SubtitleCue>,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    look: SubtitleLook = SubtitleLook(),
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Most videos fill this, the bars around it are far away from the picture on upright phones.
        val pictureHeight = (maxWidth * 9 / 16).coerceAtMost(maxHeight)
        val barHeight = (maxHeight - pictureHeight) / 2
        val bottomMargin by animateDpAsState((barHeight + pictureHeight * look.margin).coerceAtLeast(bottomInset))
        val textHeight = (pictureHeight * TEXT_HEIGHT).coerceAtLeast(MIN_TEXT_SIZE) * look.scale
        val textSize = with(LocalDensity.current) { textHeight.toSp() }
        val style = TextStyle(
            color = look.color,
            fontFamily = look.fontFamily,
            fontSize = textSize,
            lineHeight = textSize * 1.25f,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        val (topCues, bottomCues) = cues.partition(SubtitleCue::isAtTop)
        CueColumn(topCues, look, style, Modifier.align(Alignment.TopCenter).padding(top = barHeight + pictureHeight * TOP_MARGIN))
        CueColumn(bottomCues, look, style, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomMargin))
    }
}

@Composable
private fun CueColumn(
    cues: List<SubtitleCue>,
    look: SubtitleLook,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(0.9f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        cues.forEach { cue ->
            val text = remember(cue) { cue.toAnnotatedString() }
            val textSize = with(LocalDensity.current) { style.fontSize.toPx() }
            val lineSize = with(LocalDensity.current) { style.fontSize.toDp() }
            val window = if (look.window.alpha > 0f) Modifier.background(look.window).padding(lineSize * 0.3f) else Modifier
            val box = if (look.background.alpha > 0f) {
                Modifier.background(look.background).padding(horizontal = lineSize * 0.4f, vertical = lineSize * 0.1f)
            } else {
                Modifier
            }
            Box(window.then(box)) {
                if (look.edge == SubtitleEdge.OUTLINE) {
                    val outline = Stroke(width = textSize * 0.16f, join = StrokeJoin.Round)
                    Text(text, style = style.copy(color = look.edgeColor, drawStyle = outline), modifier = Modifier.clearAndSetSemantics {})
                }
                val shadow = Shadow(look.edgeColor, Offset(textSize * 0.06f, textSize * 0.06f), blurRadius = textSize * 0.1f)
                Text(text, style = if (look.edge == SubtitleEdge.SHADOW) style.copy(shadow = shadow) else style)
            }
        }
    }
}

private fun SubtitleCue.toAnnotatedString(): AnnotatedString =
    buildAnnotatedString {
        toSpans().forEach { span ->
            val style = SpanStyle(
                fontWeight = FontWeight.Bold.takeIf { span.isBold },
                fontStyle = FontStyle.Italic.takeIf { span.isItalic },
                textDecoration = TextDecoration.Underline.takeIf { span.isUnderlined },
            )
            withStyle(style) { append(span.text) }
        }
    }
