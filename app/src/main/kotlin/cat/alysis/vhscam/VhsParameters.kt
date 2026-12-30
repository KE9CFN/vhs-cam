package cat.alysis.vhscam

/** How the picture is toned after the tape effects. */
enum class Tone(val label: String, val red: Float, val green: Float, val blue: Float) {
    COLOR("COLOR", 1f, 1f, 1f),
    BLACK_AND_WHITE("B&W", 1f, 1f, 1f),
    NIGHTSHOT("NIGHTSHOT", 0.45f, 1.25f, 0.4f),
    SEPIA("SEPIA", 1.2f, 0.95f, 0.68f),
    COLD("COLD", 0.75f, 0.95f, 1.3f),
}

/**
 * The tuning surface for the VHS look. The first nine values are the original look; everything after
 * them defaults to "off", so the default instance renders exactly as the app always has.
 */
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
    val glitchRate: Float = 0.035f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val fade: Float = 0f,
    val scanlines: Float = 0f,
    val trackingBar: Float = 0f,
    val dropouts: Float = 0f,
    val wobble: Float = 0f,
    val ghost: Float = 0f,
    val crtCurve: Float = 0f,
    val tone: Tone = Tone.COLOR,
) {
    /** Flat text form for saving; unknown or missing keys fall back to the defaults. */
    fun toMap(): Map<String, String> =
        LookControl.ALL.associate { it.key to it.get(this).toString() } + (KEY_TONE to tone.name)

    companion object {
        const val KEY_TONE = "tone"

        fun fromMap(values: Map<String, String>): VhsParameters {
            var look = VhsParameters()
            for (control in LookControl.ALL) {
                val value = values[control.key]?.toFloatOrNull() ?: continue
                look = control.set(look, value.coerceIn(control.min, control.max))
            }
            val tone = Tone.entries.firstOrNull { it.name == values[KEY_TONE] } ?: Tone.COLOR
            return look.copy(tone = tone)
        }
    }
}

/** One slider: where it lives in [VhsParameters] and the range it may take. */
class LookControl(
    val key: String,
    val label: String,
    val min: Float,
    val max: Float,
    val get: (VhsParameters) -> Float,
    val set: (VhsParameters, Float) -> VhsParameters,
) {
    companion object {
        val ALL = listOf(
            LookControl("lumaBlur", "SOFTNESS", 0f, 6f, { it.lumaBlurPixels }, { l, v -> l.copy(lumaBlurPixels = v) }),
            LookControl("chromaBleed", "COLOR BLEED", 0f, 20f, { it.chromaBleedPixels }, { l, v -> l.copy(chromaBleedPixels = v) }),
            LookControl("colorNoise", "COLOR NOISE", 0f, 0.15f, { it.colorNoise }, { l, v -> l.copy(colorNoise = v) }),
            LookControl("saturation", "SATURATION", 0f, 2f, { it.saturation }, { l, v -> l.copy(saturation = v) }),
            LookControl("warmth", "WARMTH", -1f, 1f, { it.warmth }, { l, v -> l.copy(warmth = v) }),
            LookControl("fade", "FADED BLACKS", 0f, 0.5f, { it.fade }, { l, v -> l.copy(fade = v) }),
            LookControl("grain", "GRAIN", 0f, 0.25f, { it.grain }, { l, v -> l.copy(grain = v) }),
            LookControl("vignette", "VIGNETTE", 0f, 0.8f, { it.vignette }, { l, v -> l.copy(vignette = v) }),
            LookControl("scanlines", "SCANLINES", 0f, 0.6f, { it.scanlines }, { l, v -> l.copy(scanlines = v) }),
            LookControl("ghost", "GHOSTING", 0f, 0.6f, { it.ghost }, { l, v -> l.copy(ghost = v) }),
            LookControl("wobble", "TAPE WOBBLE", 0f, 0.01f, { it.wobble }, { l, v -> l.copy(wobble = v) }),
            LookControl("trackingBar", "TRACKING BAR", 0f, 1f, { it.trackingBar }, { l, v -> l.copy(trackingBar = v) }),
            LookControl("dropouts", "DROPOUTS", 0f, 1f, { it.dropouts }, { l, v -> l.copy(dropouts = v) }),
            LookControl("glitchRate", "GLITCH RATE", 0f, 0.6f, { it.glitchRate }, { l, v -> l.copy(glitchRate = v) }),
            LookControl("jitter", "PICTURE JUMP", 0f, 0.02f, { it.verticalJitter }, { l, v -> l.copy(verticalJitter = v) }),
            LookControl("tear", "LINE TEARING", 0f, 0.08f, { it.lineTearStrength }, { l, v -> l.copy(lineTearStrength = v) }),
            LookControl("headHeight", "HEAD-SWITCH BAND", 0f, 0.2f, { it.headSwitchHeight }, { l, v -> l.copy(headSwitchHeight = v) }),
            LookControl("headStrength", "HEAD-SWITCH BEND", 0f, 0.08f, { it.headSwitchStrength }, { l, v -> l.copy(headSwitchStrength = v) }),
            LookControl("crtCurve", "TV CURVE", 0f, 0.5f, { it.crtCurve }, { l, v -> l.copy(crtCurve = v) }),
        )
    }
}

/** Ready-made looks. The first one is the look the app has always had. */
class LookPreset(val name: String, val look: VhsParameters) {
    companion object {
        val ALL = listOf(
            LookPreset("HOME MOVIE", VhsParameters()),
            LookPreset(
                "FRESH TAPE",
                VhsParameters(
                    lumaBlurPixels = 0.8f, chromaBleedPixels = 2.5f, colorNoise = 0.012f, headSwitchHeight = 0.03f,
                    headSwitchStrength = 0.012f, verticalJitter = 0f, lineTearStrength = 0f, grain = 0.025f,
                    vignette = 0.15f, glitchRate = 0f,
                ),
            ),
            LookPreset(
                "WORN RENTAL",
                VhsParameters(
                    lumaBlurPixels = 2.6f, chromaBleedPixels = 11f, colorNoise = 0.08f, headSwitchHeight = 0.1f,
                    headSwitchStrength = 0.045f, verticalJitter = 0.006f, lineTearStrength = 0.04f, grain = 0.1f,
                    vignette = 0.35f, glitchRate = 0.15f, saturation = 1.15f, fade = 0.08f, trackingBar = 0.45f,
                    dropouts = 0.5f, wobble = 0.002f,
                ),
            ),
            LookPreset(
                "EP 6-HOUR",
                VhsParameters(
                    lumaBlurPixels = 4.2f, chromaBleedPixels = 15f, colorNoise = 0.1f, grain = 0.12f,
                    saturation = 0.85f, fade = 0.12f, wobble = 0.004f, dropouts = 0.2f, glitchRate = 0.08f,
                ),
            ),
            LookPreset(
                "BAD TRACKING",
                VhsParameters(
                    headSwitchHeight = 0.16f, headSwitchStrength = 0.07f, verticalJitter = 0.014f,
                    lineTearStrength = 0.07f, glitchRate = 0.4f, trackingBar = 1f, dropouts = 0.7f, wobble = 0.006f,
                    colorNoise = 0.07f,
                ),
            ),
            LookPreset(
                "TV RECORDING",
                VhsParameters(
                    scanlines = 0.35f, crtCurve = 0.3f, ghost = 0.3f, saturation = 1.2f, vignette = 0.45f,
                    chromaBleedPixels = 7f, glitchRate = 0.02f,
                ),
            ),
            LookPreset(
                "WEDDING '87",
                VhsParameters(
                    warmth = 0.55f, fade = 0.2f, saturation = 0.9f, lumaBlurPixels = 2.4f, chromaBleedPixels = 8f,
                    ghost = 0.15f, vignette = 0.4f, glitchRate = 0.02f,
                ),
            ),
            LookPreset(
                "SECURITY CAM",
                VhsParameters(
                    tone = Tone.BLACK_AND_WHITE, scanlines = 0.45f, grain = 0.14f, lumaBlurPixels = 2.2f,
                    vignette = 0.5f, fade = 0.1f, dropouts = 0.15f, chromaBleedPixels = 0f, colorNoise = 0f,
                ),
            ),
            LookPreset(
                "NIGHTSHOT",
                VhsParameters(
                    tone = Tone.NIGHTSHOT, grain = 0.2f, vignette = 0.65f, scanlines = 0.2f, lumaBlurPixels = 2f,
                    chromaBleedPixels = 0f, colorNoise = 0f, glitchRate = 0.02f,
                ),
            ),
        )
    }
}
