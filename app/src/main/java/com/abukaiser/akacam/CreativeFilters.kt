package com.abukaiser.akacam

internal enum class PhotoFilter(val label: String, val matrix: FloatArray) {
    ORIGINAL("Original", floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,1f,0f,0f, 0f,0f,0f,1f,0f)),
    MONO("Mono", floatArrayOf(.299f,.587f,.114f,0f,0f, .299f,.587f,.114f,0f,0f, .299f,.587f,.114f,0f,0f, 0f,0f,0f,1f,0f)),
    WARM("Warm", floatArrayOf(1.08f,0f,0f,0f,9f, 0f,1.01f,0f,0f,2f, 0f,0f,.90f,0f,0f, 0f,0f,0f,1f,0f)),
    COOL("Cool", floatArrayOf(.91f,0f,0f,0f,0f, 0f,1.01f,0f,0f,3f, 0f,0f,1.12f,0f,8f, 0f,0f,0f,1f,0f)),
    VIVID("Vivid", floatArrayOf(1.36f,-.16f,-.04f,0f,-9f, -.08f,1.28f,-.04f,0f,-9f, -.08f,-.16f,1.48f,0f,-9f, 0f,0f,0f,1f,0f)),
    FADE("Fade", floatArrayOf(.86f,0f,0f,0f,24f, 0f,.84f,0f,0f,21f, 0f,0f,.82f,0f,20f, 0f,0f,0f,1f,0f)),
    SEPIA("Sepia", floatArrayOf(.393f,.769f,.189f,0f,0f, .349f,.686f,.168f,0f,0f, .272f,.534f,.131f,0f,0f, 0f,0f,0f,1f,0f)),
    LIFT("Low-light lift", floatArrayOf(1.05f,0f,0f,0f,20f, 0f,1.05f,0f,0f,20f, 0f,0f,1.05f,0f,20f, 0f,0f,0f,1f,0f)),
    SOFT("Soft tone", floatArrayOf(.88f,.04f,.02f,0f,17f, .03f,.89f,.02f,0f,16f, .03f,.04f,.87f,0f,15f, 0f,0f,0f,1f,0f));

    fun atIntensity(intensity: Float): FloatArray {
        val t = intensity.coerceIn(0f, 1f)
        return FloatArray(20) { index -> ORIGINAL.matrix[index] + (matrix[index] - ORIGINAL.matrix[index]) * t }
    }
}

internal fun boundedPhotoSize(width: Int, height: Int, limit: Int = 4096): Pair<Int, Int> {
    require(width > 0 && height > 0 && limit > 0)
    val factor = minOf(1.0, limit.toDouble() / maxOf(width,height))
    return maxOf(1,(width * factor).toInt()) to maxOf(1,(height * factor).toInt())
}
