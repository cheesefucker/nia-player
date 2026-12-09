package cheese.nia.player.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import cheese.nia.player.ui.components.MiniCover
import cheese.nia.player.ui.theme.Base

@Composable
fun ArtistMosaic(
    covers: List<String>,
    opacity: Float = 0.2f,
    columns: Int = 3,
    rows: Int = 8,
    modifier: Modifier = Modifier,
) {
    if (covers.isEmpty()) {
        return
    }
    val count = columns * rows
    val tiles = List(count) { i -> covers[(i * 7 + i / covers.size) % covers.size] }
    val base = Base
    Box(modifier.fillMaxSize().clipToBounds()) {
        Column(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = opacity
                    rotationZ = -8f
                    scaleX = 1.3f
                    scaleY = 1.3f
                }
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            for (row in tiles.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    for (cover in row) {
                        Box(
                            Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp)),
                        ) {
                            MiniCover(cover, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to Color.Transparent, 1f to base.copy(alpha = 0.6f * opacity / 0.2f))),
        )
    }
}
