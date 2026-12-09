package cheese.nia.player.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import cheese.nia.player.R

@OptIn(ExperimentalTextApi::class)
private fun Font(weight: FontWeight): Font {
    return Font(
        resId = R.font.unbounded,
        weight = weight,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
    )
}

@OptIn(ExperimentalTextApi::class)
private fun MonoFontEntry(weight: FontWeight): Font {
    return Font(
        resId = R.font.jetbrains_mono,
        weight = weight,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
    )
}

val DisplayFont = FontFamily(
    Font(FontWeight.W400),
    Font(FontWeight.W500),
    Font(FontWeight.W600),
    Font(FontWeight.W700),
    Font(FontWeight.W800),
    Font(FontWeight.W900),
)

val MonoFont = FontFamily(
    MonoFontEntry(FontWeight.W400),
    MonoFontEntry(FontWeight.W500),
    MonoFontEntry(FontWeight.W600),
    MonoFontEntry(FontWeight.W700),
    MonoFontEntry(FontWeight.W800),
    MonoFontEntry(FontWeight.W900),
)
