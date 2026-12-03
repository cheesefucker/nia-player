package ru.ponos.music.ui.theme

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class Palette(
    val hue: Float,
    val sat: Float,
    val base: Int,
    val crust: Int,
    val mantle: Int,
    val surface0: Int,
    val surface1: Int,
    val surface2: Int,
    val overlay0: Int,
    val overlay1: Int,
    val overlay2: Int,
    val subtext0: Int,
    val subtext1: Int,
    val text: Int,
    val accent: Int,
    val onAccent: Int,
)

fun hsl(h: Float, s: Float, l: Float): Int {
    val hNorm = (h % 360f + 360f) % 360f
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((hNorm / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        hNorm < 60f -> Triple(c, x, 0f)
        hNorm < 120f -> Triple(x, c, 0f)
        hNorm < 180f -> Triple(0f, c, x)
        hNorm < 240f -> Triple(0f, x, c)
        hNorm < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color.argb(
        255,
        ((r + m) * 255f).roundToInt().coerceIn(0, 255),
        ((g + m) * 255f).roundToInt().coerceIn(0, 255),
        ((b + m) * 255f).roundToInt().coerceIn(0, 255),
    )
}

private fun offsetColor(hue: Float, sat: Float, lOffset: Float, satFactor: Float): Int {
    return hsl(hue, (sat * satFactor).coerceIn(0f, 1f), (0.1f + lOffset).coerceIn(0f, 1f))
}

fun buildPalette(hue: Float, baseSat: Float, accentHue: Float, accentSat: Float): Palette {
    val tint = min(0.42f, baseSat * 0.6f)
    return Palette(
        hue = hue,
        sat = tint,
        base = hsl(hue, 0f, 0.10f),
        crust = offsetColor(hue, tint, -0.045f, 1f),
        mantle = offsetColor(hue, tint, -0.025f, 1f),
        surface0 = offsetColor(hue, tint, 0.07f, 1f),
        surface1 = offsetColor(hue, tint, 0.12f, 1f),
        surface2 = offsetColor(hue, tint, 0.18f, 0.8f),
        overlay0 = offsetColor(hue, tint, 0.30f, 0.6f),
        overlay1 = offsetColor(hue, tint, 0.37f, 0.55f),
        overlay2 = offsetColor(hue, tint, 0.44f, 0.5f),
        subtext0 = offsetColor(hue, tint, 0.53f, 0.45f),
        subtext1 = offsetColor(hue, tint, 0.62f, 0.4f),
        text = offsetColor(hue, tint, 0.72f, 0.35f),
        accent = hsl(accentHue, accentSat, 0.72f),
        onAccent = hsl(accentHue, accentSat * 0.6f, 0.08f),
    )
}

val NeutralPalette = buildPalette(0f, 0f, 0f, 0f)

private const val HUE_BUCKETS = 18

private class Bucket {
    var weight = 0f
    var vivid = 0f
    var x = 0f
    var y = 0f
    var s = 0f
}

private fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
    val rN = r / 255f
    val gN = g / 255f
    val bN = b / 255f
    val maxC = maxOf(rN, gN, bN)
    val minC = minOf(rN, gN, bN)
    val l = (maxC + minC) / 2f
    if (maxC == minC) {
        return floatArrayOf(0f, 0f, l)
    }
    val d = maxC - minC
    val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
    var h = 0f
    when (maxC) {
        rN -> h = ((gN - bN) / d + (if (gN < bN) 6f else 0f)) * 60f
        gN -> h = ((bN - rN) / d + 2f) * 60f
        else -> h = ((rN - gN) / d + 4f) * 60f
    }
    if (h < 0f) h += 360f
    return floatArrayOf(h, s, l)
}

private fun circularHue(b: Bucket): Float {
    return ((Math.atan2(b.y.toDouble(), b.x.toDouble()) * 180.0 / Math.PI).toFloat() + 360f) % 360f
}

fun seedFromPixels(pixels: IntArray): Palette {
    val buckets = Array(HUE_BUCKETS) { Bucket() }
    var total = 0
    for (p in pixels) {
        val alpha = (p shr 24) and 0xFF
        if (alpha < 128) {
            continue
        }
        val hsl = rgbToHsl(((p shr 16) and 0xFF) / 255f, ((p shr 8) and 0xFF) / 255f, (p and 0xFF) / 255f)
        val h = hsl[0]
        val s = hsl[1]
        val l = hsl[2]
        val chroma = s * (1f - abs(2f * l - 1f))
        val weight = 0.15f + chroma
        val bucket = buckets[((h / (360f / HUE_BUCKETS)).toInt() % HUE_BUCKETS + HUE_BUCKETS) % HUE_BUCKETS]
        val radians = Math.toRadians(h.toDouble())
        bucket.weight += weight
        bucket.vivid += chroma * chroma * (1f - abs(l - 0.55f))
        bucket.x += cos(radians).toFloat() * weight
        bucket.y += sin(radians).toFloat() * weight
        bucket.s += s * weight
        total += 1
    }
    if (total == 0) {
        return NeutralPalette
    }
    var dominant = buckets[0]
    var vivid = buckets[0]
    for (b in buckets) {
        if (b.weight > dominant.weight) {
            dominant = b
        }
        if (b.vivid > vivid.vivid) {
            vivid = b
        }
    }
    val baseHue = circularHue(dominant)
    val baseSat = if (dominant.weight > 0f) dominant.s / dominant.weight else 0f
    val colorful = vivid.vivid / total > 0.004f
    val accentHue = if (colorful) circularHue(vivid) else baseHue
    val accentSat = if (colorful) (vivid.s / vivid.weight).coerceIn(0.6f, 0.9f) else 0.12f
    return buildPalette(baseHue, baseSat, accentHue, accentSat)
}

fun parseImagePalette(bitmap: Bitmap): Palette {
    val size = 32
    val src = Bitmap.createScaledBitmap(bitmap, size, size, true)
    val pixels = IntArray(size * size)
    src.getPixels(pixels, 0, size, 0, 0, size, size)
    if (src !== bitmap) {
        src.recycle()
    }
    return seedFromPixels(pixels)
}
