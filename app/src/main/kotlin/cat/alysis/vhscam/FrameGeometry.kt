package cat.alysis.vhscam

/** Which shape the tape frame takes. AUTO follows how the phone is held. */
enum class FrameMode(val label: String) {
    AUTO("AUTO"),
    WIDE("WIDE 4:3"),
    TALL("TALL 3:4"),
}

/**
 * Pure geometry for putting the camera picture into the 4:3 (or 3:4) tape frame: which way to turn it
 * and how much to crop so it fills the frame without being stretched.
 */
object FrameGeometry {
    const val WIDE_ASPECT = 4f / 3f
    const val TALL_ASPECT = 3f / 4f

    fun isTall(mode: FrameMode, viewWidth: Int, viewHeight: Int): Boolean = when (mode) {
        FrameMode.AUTO -> viewHeight > viewWidth
        FrameMode.WIDE -> false
        FrameMode.TALL -> true
    }

    /**
     * Quarter turns to apply to the picture. The camera hands over a picture that is already upright for
     * the phone's natural (portrait) hold, so only the screen's own rotation needs undoing, plus whatever
     * the user chose with ROTATE for this hold.
     */
    fun quarterTurns(displayRotationDegrees: Int, userOffsetDegrees: Int): Int =
        ((AUTO_SIGN * displayRotationDegrees + userOffsetDegrees) / 90 % 4 + 4) % 4

    /**
     * Fractions of the picture's width and height (measured along the frame's own axes) that stay visible.
     * [naturalAspect] is the picture's width / height before any turn.
     */
    fun cropFractions(naturalAspect: Float, quarterTurns: Int, frameAspect: Float): Pair<Float, Float> {
        val contentAspect = if (quarterTurns % 2 == 0) naturalAspect else 1f / naturalAspect
        return if (contentAspect > frameAspect) Pair(frameAspect / contentAspect, 1f) else Pair(1f, contentAspect / frameAspect)
    }

    /**
     * Column-major 4x4 matrix taking frame coordinates (0..1) to picture coordinates (0..1): crop about the
     * centre, then turn by [quarterTurns] quarter turns.
     */
    fun textureMatrix(quarterTurns: Int, cropX: Float, cropY: Float): FloatArray {
        val (cos, sin) = when ((quarterTurns % 4 + 4) % 4) {
            1 -> 0f to 1f
            2 -> -1f to 0f
            3 -> 0f to -1f
            else -> 1f to 0f
        }
        val matrix = FloatArray(16)
        matrix[0] = cos * cropX
        matrix[1] = sin * cropX
        matrix[4] = -sin * cropY
        matrix[5] = cos * cropY
        matrix[10] = 1f
        matrix[15] = 1f
        matrix[12] = 0.5f - 0.5f * (matrix[0] + matrix[4])
        matrix[13] = 0.5f - 0.5f * (matrix[1] + matrix[5])
        return matrix
    }

    /** Applies [matrix] to a 2D point; used by tests and nowhere on the render path. */
    fun apply(matrix: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        Pair(matrix[0] * x + matrix[4] * y + matrix[12], matrix[1] * x + matrix[5] * y + matrix[13])

    /** Direction in which the screen's rotation is undone. */
    private const val AUTO_SIGN = -1
}
