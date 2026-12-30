package cat.alysis.vhscam

/** How a tone treats colour: kept, turned to grey, grey as early film saw it, or the two-dye film process. */
enum class ToneStyle { COLOR, MONO, ORTHO, TWO_STRIP }

/** How the picture is toned after the tape effects. New tones go at the end so saved names stay valid. */
enum class Tone(val label: String, val red: Float, val green: Float, val blue: Float, val style: ToneStyle = ToneStyle.MONO) {
    COLOR("COLOR", 1f, 1f, 1f, ToneStyle.COLOR),
    BLACK_AND_WHITE("B&W", 1f, 1f, 1f),
    NIGHTSHOT("NIGHTSHOT", 0.45f, 1.25f, 0.4f),
    SEPIA("SEPIA", 1.2f, 0.95f, 0.68f),
    COLD("COLD", 0.75f, 0.95f, 1.3f),
    /** Early film stock could not see red: lips and skin go dark, skies go pale. */
    EARLY_FILM("EARLY B&W", 1f, 1f, 1f, ToneStyle.ORTHO),
    /** Silent-era tints: amber for lamplit rooms, blue for night. */
    AMBER("AMBER TINT", 1.25f, 0.95f, 0.55f, ToneStyle.ORTHO),
    NIGHT_BLUE("NIGHT BLUE", 0.6f, 0.85f, 1.35f, ToneStyle.ORTHO),
    /** Two dyes only, red-orange and blue-green: no true blue or yellow. */
    TWO_COLOR("TWO-COLOR", 1f, 1f, 1f, ToneStyle.TWO_STRIP),
    POCKET_GREEN("POCKET GREEN", 0.72f, 0.9f, 0.3f),
}

/**
 * The tuning surface for the look. The first nine values are the original tape look; everything after
 * them defaults to "off", so the default instance keeps the original settings.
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
    val contrast: Float = 1f,
    val flicker: Float = 0f,
    val scratches: Float = 0f,
    val dust: Float = 0f,
    val weave: Float = 0f,
    val gate: Float = 0f,
    val leak: Float = 0f,
    val pixelate: Float = 0f,
    val posterize: Float = 0f,
    /** Pictures per second; 30 shows every camera frame. */
    val frameRate: Float = 30f,
) {
    /** Picture rows when pixelated, from 480 down to 72; 0 means off. */
    val pixelRows: Float get() = if (pixelate <= 0f) 0f else 480f - 408f * pixelate

    /** Brightness steps per colour, from 32 down to 2; 0 means off. */
    val posterizeLevels: Float get() = if (posterize <= 0f) 0f else Math.round(32f - 30f * posterize).toFloat()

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
            LookControl("contrast", "CONTRAST", 0.6f, 1.8f, { it.contrast }, { l, v -> l.copy(contrast = v) }),
            LookControl("frameRate", "MOTION SMOOTHNESS", 8f, 30f, { it.frameRate }, { l, v -> l.copy(frameRate = v) }),
            LookControl("flicker", "FILM FLICKER", 0f, 0.5f, { it.flicker }, { l, v -> l.copy(flicker = v) }),
            LookControl("scratches", "FILM SCRATCHES", 0f, 1f, { it.scratches }, { l, v -> l.copy(scratches = v) }),
            LookControl("dust", "FILM DUST", 0f, 1f, { it.dust }, { l, v -> l.copy(dust = v) }),
            LookControl("weave", "FRAME WEAVE", 0f, 0.01f, { it.weave }, { l, v -> l.copy(weave = v) }),
            LookControl("gate", "ROUNDED FRAME", 0f, 1f, { it.gate }, { l, v -> l.copy(gate = v) }),
            LookControl("leak", "LIGHT LEAKS", 0f, 1f, { it.leak }, { l, v -> l.copy(leak = v) }),
            LookControl("pixelate", "BIG PIXELS", 0f, 1f, { it.pixelate }, { l, v -> l.copy(pixelate = v) }),
            LookControl("posterize", "FEWER SHADES", 0f, 1f, { it.posterize }, { l, v -> l.copy(posterize = v) }),
        )
    }
}

enum class PresetGroup(val label: String) { TAPE("TAPE"), FILM("FILM"), TV("TV AND VIDEO"), DIGITAL("EARLY DIGITAL") }

/**
 * Ready-made looks. The first one is the look the app has always had. [display] says whether the look
 * belongs to a camera that printed text on its picture.
 */
class LookPreset(val name: String, val group: PresetGroup, val look: VhsParameters, val display: Boolean = true) {
    companion object {
        /** A picture with none of the tape faults, as a starting point for film and digital looks. */
        private val NO_TAPE = VhsParameters(
            lumaBlurPixels = 0.6f, chromaBleedPixels = 0f, colorNoise = 0f, headSwitchHeight = 0f,
            headSwitchStrength = 0f, verticalJitter = 0f, lineTearStrength = 0f, glitchRate = 0f,
        )

        val ALL = listOf(
            LookPreset("HOME MOVIE", PresetGroup.TAPE, VhsParameters()),
            LookPreset(
                "FRESH TAPE", PresetGroup.TAPE,
                VhsParameters(
                    lumaBlurPixels = 0.8f, chromaBleedPixels = 2.5f, colorNoise = 0.012f, headSwitchHeight = 0.03f,
                    headSwitchStrength = 0.012f, verticalJitter = 0f, lineTearStrength = 0f, grain = 0.025f,
                    vignette = 0.15f, glitchRate = 0f,
                ),
            ),
            LookPreset(
                "WORN RENTAL", PresetGroup.TAPE,
                VhsParameters(
                    lumaBlurPixels = 2.6f, chromaBleedPixels = 11f, colorNoise = 0.08f, headSwitchHeight = 0.1f,
                    headSwitchStrength = 0.045f, verticalJitter = 0.006f, lineTearStrength = 0.04f, grain = 0.1f,
                    vignette = 0.35f, glitchRate = 0.15f, saturation = 1.15f, fade = 0.08f, trackingBar = 0.45f,
                    dropouts = 0.5f, wobble = 0.002f,
                ),
            ),
            LookPreset(
                "EP 6-HOUR", PresetGroup.TAPE,
                VhsParameters(
                    lumaBlurPixels = 4.2f, chromaBleedPixels = 15f, colorNoise = 0.1f, grain = 0.12f,
                    saturation = 0.85f, fade = 0.12f, wobble = 0.004f, dropouts = 0.2f, glitchRate = 0.08f,
                ),
            ),
            LookPreset(
                "BAD TRACKING", PresetGroup.TAPE,
                VhsParameters(
                    headSwitchHeight = 0.16f, headSwitchStrength = 0.07f, verticalJitter = 0.014f,
                    lineTearStrength = 0.07f, glitchRate = 0.4f, trackingBar = 1f, dropouts = 0.7f, wobble = 0.006f,
                    colorNoise = 0.07f,
                ),
            ),
            LookPreset(
                "WEDDING '87", PresetGroup.TAPE,
                VhsParameters(
                    warmth = 0.55f, fade = 0.2f, saturation = 0.9f, lumaBlurPixels = 2.4f, chromaBleedPixels = 8f,
                    ghost = 0.15f, vignette = 0.4f, glitchRate = 0.02f,
                ),
            ),
            // Hi8 kept the smeared colour of tape but drew a much sharper picture.
            LookPreset(
                "HI8 '95", PresetGroup.TAPE,
                VhsParameters(
                    lumaBlurPixels = 0.9f, chromaBleedPixels = 5f, colorNoise = 0.018f, headSwitchHeight = 0.025f,
                    headSwitchStrength = 0.012f, verticalJitter = 0f, lineTearStrength = 0f, grain = 0.03f,
                    vignette = 0.15f, glitchRate = 0.01f, dropouts = 0.12f, saturation = 1.05f,
                ),
            ),

            // Hand-cranked, red-blind film: about 16 pictures a second.
            LookPreset(
                "SILENT FILM", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.EARLY_FILM, frameRate = 16f, flicker = 0.28f, scratches = 0.5f, dust = 0.55f,
                    weave = 0.004f, gate = 0.8f, contrast = 1.35f, grain = 0.16f, vignette = 0.6f, lumaBlurPixels = 1.4f,
                ),
                display = false,
            ),
            LookPreset(
                "NICKELODEON", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.AMBER, frameRate = 14f, flicker = 0.4f, scratches = 0.8f, dust = 0.8f, weave = 0.007f,
                    gate = 1f, contrast = 1.45f, grain = 0.2f, vignette = 0.7f, lumaBlurPixels = 2f, fade = 0.08f,
                ),
                display = false,
            ),
            LookPreset(
                "MOONLIGHT REEL", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.NIGHT_BLUE, frameRate = 16f, flicker = 0.25f, scratches = 0.4f, dust = 0.5f,
                    weave = 0.004f, gate = 0.8f, contrast = 1.3f, grain = 0.16f, vignette = 0.65f, lumaBlurPixels = 1.4f,
                ),
                display = false,
            ),
            LookPreset(
                "TWO-COLOR '29", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.TWO_COLOR, frameRate = 24f, flicker = 0.12f, scratches = 0.25f, dust = 0.3f,
                    weave = 0.0025f, gate = 0.6f, contrast = 1.15f, grain = 0.1f, vignette = 0.4f, lumaBlurPixels = 1.6f,
                    saturation = 1.15f,
                ),
                display = false,
            ),
            LookPreset(
                "NEWSREEL", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.BLACK_AND_WHITE, frameRate = 24f, flicker = 0.1f, scratches = 0.3f, dust = 0.35f,
                    weave = 0.003f, gate = 0.4f, contrast = 1.4f, grain = 0.18f, vignette = 0.35f, lumaBlurPixels = 1f,
                ),
                display = false,
            ),
            LookPreset(
                "FILM NOIR", PresetGroup.FILM,
                NO_TAPE.copy(
                    tone = Tone.BLACK_AND_WHITE, frameRate = 24f, contrast = 1.6f, grain = 0.09f, vignette = 0.55f,
                    flicker = 0.04f, dust = 0.08f, gate = 0.2f,
                ),
                display = false,
            ),
            // Super 8 ran at 18 pictures a second; regular 8mm at 16.
            LookPreset(
                "SUPER 8", PresetGroup.FILM,
                NO_TAPE.copy(
                    frameRate = 18f, saturation = 1.35f, warmth = 0.45f, contrast = 1.2f, grain = 0.15f,
                    vignette = 0.5f, flicker = 0.1f, dust = 0.3f, scratches = 0.12f, weave = 0.0045f, gate = 1f,
                    leak = 0.5f, lumaBlurPixels = 1.8f,
                ),
                display = false,
            ),
            LookPreset(
                "FADED 8MM", PresetGroup.FILM,
                NO_TAPE.copy(
                    frameRate = 16f, saturation = 0.7f, warmth = 0.8f, fade = 0.22f, contrast = 0.95f, grain = 0.18f,
                    vignette = 0.55f, flicker = 0.16f, dust = 0.5f, scratches = 0.3f, weave = 0.006f, gate = 1f,
                    leak = 0.25f, lumaBlurPixels = 2.2f,
                ),
                display = false,
            ),

            LookPreset(
                "TV RECORDING", PresetGroup.TV,
                VhsParameters(
                    scanlines = 0.35f, crtCurve = 0.3f, ghost = 0.3f, saturation = 1.2f, vignette = 0.45f,
                    chromaBleedPixels = 7f, glitchRate = 0.02f,
                ),
            ),
            // A 1950s broadcast filmed off a picture tube: soft, grey, few tones near black or white.
            LookPreset(
                "1950s TV", PresetGroup.TV,
                NO_TAPE.copy(
                    tone = Tone.BLACK_AND_WHITE, frameRate = 24f, scanlines = 0.4f, crtCurve = 0.35f,
                    lumaBlurPixels = 3f, fade = 0.14f, contrast = 1.25f, ghost = 0.2f, grain = 0.1f, vignette = 0.5f,
                    flicker = 0.06f,
                ),
                display = false,
            ),
            // Tube cameras smeared and trailed; ghosting stands in for the trails.
            LookPreset(
                "TUBE CAMERA '78", PresetGroup.TV,
                NO_TAPE.copy(
                    lumaBlurPixels = 2.8f, chromaBleedPixels = 9f, ghost = 0.45f, saturation = 0.85f, warmth = 0.2f,
                    fade = 0.1f, contrast = 0.95f, colorNoise = 0.03f, grain = 0.05f, scanlines = 0.15f, vignette = 0.35f,
                ),
            ),
            LookPreset(
                "SECURITY CAM", PresetGroup.TV,
                VhsParameters(
                    tone = Tone.BLACK_AND_WHITE, scanlines = 0.45f, grain = 0.14f, lumaBlurPixels = 2.2f,
                    vignette = 0.5f, fade = 0.1f, dropouts = 0.15f, chromaBleedPixels = 0f, colorNoise = 0f,
                ),
            ),
            LookPreset(
                "NIGHTSHOT", PresetGroup.TV,
                VhsParameters(
                    tone = Tone.NIGHTSHOT, grain = 0.2f, vignette = 0.65f, scanlines = 0.2f, lumaBlurPixels = 2f,
                    chromaBleedPixels = 0f, colorNoise = 0f, glitchRate = 0.02f,
                ),
            ),

            // Digital tape: sharp and clean, with colour stored at a quarter of the width.
            LookPreset(
                "MINI DV '02", PresetGroup.DIGITAL,
                NO_TAPE.copy(
                    lumaBlurPixels = 0.3f, chromaBleedPixels = 3f, grain = 0.02f, vignette = 0.08f,
                    saturation = 1.15f, contrast = 1.12f, pixelate = 0.02f,
                ),
            ),
            // 320 x 240 at about 15 pictures a second.
            LookPreset(
                "WEBCAM '99", PresetGroup.DIGITAL,
                NO_TAPE.copy(
                    pixelate = 0.588f, frameRate = 15f, saturation = 0.8f, warmth = -0.35f, colorNoise = 0.04f,
                    grain = 0.09f, contrast = 1.1f, vignette = 0.1f, posterize = 0.55f, chromaBleedPixels = 2f,
                ),
                display = false,
            ),
            // 176 x 144 phone video.
            LookPreset(
                "FLIP PHONE '04", PresetGroup.DIGITAL,
                NO_TAPE.copy(
                    pixelate = 0.8235f, frameRate = 12f, saturation = 0.85f, contrast = 1.2f, posterize = 0.6f,
                    grain = 0.06f, vignette = 0.15f, chromaBleedPixels = 4f, lumaBlurPixels = 1.2f,
                ),
                display = false,
            ),
            // A 1987 toy camcorder: 90 rows, 15 pictures a second, black borders, heavy trails.
            LookPreset(
                "TOY CAMCORDER '87", PresetGroup.DIGITAL,
                NO_TAPE.copy(
                    tone = Tone.BLACK_AND_WHITE, pixelate = 0.956f, frameRate = 15f, contrast = 1.5f, ghost = 0.5f,
                    grain = 0.14f, vignette = 0.45f, fade = 0.05f, gate = 0.5f,
                ),
                display = false,
            ),
            // A 1998 handheld-console camera: 112 rows in four dithered shades.
            LookPreset(
                "POCKET CAM '98", PresetGroup.DIGITAL,
                NO_TAPE.copy(
                    tone = Tone.POCKET_GREEN, pixelate = 0.902f, posterize = 0.9334f, frameRate = 12f,
                    contrast = 1.3f, grain = 0f, vignette = 0f,
                ),
                display = false,
            ),
        )
    }
}
