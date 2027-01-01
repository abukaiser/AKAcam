package com.abukaiser.akacam

import android.util.Size
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.FallbackStrategy
import kotlin.math.pow
import kotlin.math.roundToInt

internal fun photoResolution(maximum: Boolean): ResolutionSelector =
    ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(if (maximum) ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY else
            ResolutionStrategy(Size(4000,3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        .setAllowedResolutionMode(if (maximum)
            ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
        else ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
        .build()

internal fun videoQualityLabel(quality: Quality): String = when (quality) {
    Quality.HIGHEST -> "MAX"
    Quality.UHD -> "4K"
    Quality.FHD -> "1080p"
    Quality.HD -> "720p"
    Quality.SD -> "480p"
    else -> "Auto"
}

internal fun videoSelector(quality: Quality): QualitySelector =
    if (quality == Quality.HIGHEST) QualitySelector.from(Quality.HIGHEST)
    else QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality))

// Black and white stay anchored; darker midtones are lifted without inventing detail.
internal fun nightTone(meanLuma: Int): IntArray {
    val gamma = (0.58 + 0.42 * (meanLuma.coerceIn(0, 150) / 150.0))
    return IntArray(256) { i -> (255.0 * (i / 255.0).pow(gamma)).roundToInt().coerceIn(0,255) }
}
internal fun luma(pixel: Int): Int =
    (77 * ((pixel shr 16) and 255) + 150 * ((pixel shr 8) and 255) + 29 * (pixel and 255)) shr 8

// Smooth only similar dark neighbors, leaving high-contrast edges and highlights intact.
internal fun nightPixel(center: Int, left: Int, right: Int, above: Int, below: Int, tone: IntArray): Int {
    val y = luma(center)
    var red = ((center shr 16) and 255) * 4
    var green = ((center shr 8) and 255) * 4
    var blue = (center and 255) * 4
    var weight = 4
    if (y < 115) {
        // Avoid allocating temporary arrays or per-pixel closures for large images.
        for (i in 0..3) {
            val p = when (i) { 0 -> left; 1 -> right; 2 -> above; else -> below }
            if (kotlin.math.abs(luma(p) - y) <= 14) {
                red += (p shr 16) and 255; green += (p shr 8) and 255; blue += p and 255
                weight++
            }
        }
    }
    val r = red / weight; val g = green / weight; val b = blue / weight
    val base = (77*r + 150*g + 29*b) shr 8
    val gain = if (base == 0) 1f else (tone[base].toFloat()/base).coerceAtMost(3f)
    fun channel(c: Int) = (c * gain).roundToInt().coerceIn(0,255)
    return 0xff000000.toInt() or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}
