package cat.alysis.vhscam

/** The complete, intentionally small tuning surface for the VHS look. */
data class VhsParameters(
    val lumaBlurPixels: Float = 1.6f,
    val chromaBleedPixels: Float = 5.5f,
    val colorNoise: Float = 0.035f,
    val headSwitchHeight: Float = 0.075f,
    val headSwitchStrength: Float = 0.028f,
    val verticalJitter: Float = 0.0025f,
    val lineTearStrength: Float = 0.018f,
    val grain: Float = 0.055f,
    val vignette: Float = 0.28f,
)
