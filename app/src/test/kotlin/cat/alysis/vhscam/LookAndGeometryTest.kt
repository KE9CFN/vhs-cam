package cat.alysis.vhscam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LookAndGeometryTest {
    @Test
    fun defaultLookIsTheOriginalLook() {
        val look = VhsParameters()
        assertEquals(1.6f, look.lumaBlurPixels)
        assertEquals(5.5f, look.chromaBleedPixels)
        assertEquals(0.035f, look.colorNoise)
        assertEquals(0.075f, look.headSwitchHeight)
        assertEquals(0.028f, look.headSwitchStrength)
        assertEquals(0.0025f, look.verticalJitter)
        assertEquals(0.018f, look.lineTearStrength)
        assertEquals(0.055f, look.grain)
        assertEquals(0.28f, look.vignette)
        // The original shader fired a glitch when its random number passed 0.965.
        assertEquals(0.035f, look.glitchRate)
        assertEquals(1f, look.saturation)
        assertEquals(Tone.COLOR, look.tone)
        for (off in listOf(look.warmth, look.fade, look.scanlines, look.trackingBar, look.dropouts, look.wobble, look.ghost, look.crtCurve)) {
            assertEquals(0f, off)
        }
        assertEquals(look, LookPreset.ALL.first().look)
    }

    @Test
    fun everyPresetSurvivesSavingAndStaysInRange() {
        for (preset in LookPreset.ALL) {
            assertEquals(preset.name, preset.look, VhsParameters.fromMap(preset.look.toMap()))
            for (control in LookControl.ALL) {
                val value = control.get(preset.look)
                assertTrue("${preset.name} ${control.key}=$value", value in control.min..control.max)
            }
        }
    }

    @Test
    fun newControlsDefaultToOffSoOlderSavedLooksLoadUnchanged() {
        val look = VhsParameters()
        for (off in listOf(look.flicker, look.scratches, look.dust, look.weave, look.gate, look.leak, look.pixelate, look.posterize)) {
            assertEquals(0f, off)
        }
        assertEquals(1f, look.contrast)
        assertEquals(30f, look.frameRate)
        assertEquals(0f, look.pixelRows)
        assertEquals(0f, look.posterizeLevels)
        // What 0.2.0 saved: none of the new keys, and no "enabled" for the on-screen display.
        val saved = mapOf("grain" to "0.1", "tone" to "SEPIA", "crtCurve" to "0.3")
        assertEquals(VhsParameters(grain = 0.1f, tone = Tone.SEPIA, crtCurve = 0.3f), VhsParameters.fromMap(saved))
        assertTrue(OverlaySettings.fromMap(mapOf("cornerLabel" to "REC")).enabled)
        assertTrue(!OverlaySettings.fromMap(OverlaySettings(enabled = false).toMap()).enabled)
    }

    @Test
    fun presetsMatchTheCamerasTheyAreNamedFor() {
        fun look(name: String) = LookPreset.ALL.single { it.name == name }
        // Regular 8mm and hand-cranked film ran at 16 pictures a second, Super 8 at 18.
        assertEquals(16f, look("SILENT FILM").look.frameRate)
        assertEquals(18f, look("SUPER 8").look.frameRate)
        // The toy camcorder drew 90 rows; the pocket camera 112 rows in four shades.
        assertEquals(90f, look("TOY CAMCORDER '87").look.pixelRows, 0.5f)
        assertEquals(112f, look("POCKET CAM '98").look.pixelRows, 0.5f)
        assertEquals(4f, look("POCKET CAM '98").look.posterizeLevels)
        assertEquals(144f, look("FLIP PHONE '04").look.pixelRows, 0.5f)
        assertEquals(240f, look("WEBCAM '99").look.pixelRows, 0.5f)
        // Only tape has a head-switch band; film and digital looks have none.
        for (preset in LookPreset.ALL.filter { it.group == PresetGroup.FILM || it.group == PresetGroup.DIGITAL }) {
            assertEquals(preset.name, 0f, preset.look.headSwitchHeight)
            assertEquals(preset.name, 0f, preset.look.glitchRate)
        }
        assertTrue(LookPreset.ALL.filter { it.group == PresetGroup.FILM }.none { it.display })
        assertEquals(LookPreset.ALL.size, LookPreset.ALL.map { it.name }.toSet().size)
    }

    @Test
    fun savedLookWithJunkFallsBackToDefaults() {
        val look = VhsParameters.fromMap(mapOf("grain" to "9", "lumaBlur" to "abc", "tone" to "PURPLE"))
        assertEquals(0.25f, look.grain)
        assertEquals(1.6f, look.lumaBlurPixels)
        assertEquals(Tone.COLOR, look.tone)
    }

    @Test
    fun overlaySettingsSurviveSaving() {
        val settings = OverlaySettings(
            CornerLabel.PAUSE, false, DateStyle.CAMCORDER, 1989, true, true, true, "BIRTHDAY '94", OverlayColor.CYAN,
        )
        assertEquals(settings, OverlaySettings.fromMap(settings.toMap()))
        assertEquals(OverlaySettings(), OverlaySettings.fromMap(emptyMap()))
    }

    @Test
    fun portraitPictureIsCroppedNotStretched() {
        // Upright 9:16 picture into the 3:4 frame: full width, the middle 75% of the height.
        val (x, y) = FrameGeometry.cropFractions(9f / 16f, 0, FrameGeometry.TALL_ASPECT)
        assertEquals(1f, x, 1e-5f)
        assertEquals(0.75f, y, 1e-5f)
        // Turned a quarter it is 16:9 into 4:3: full height, the middle 75% of the width.
        val (wideX, wideY) = FrameGeometry.cropFractions(9f / 16f, 1, FrameGeometry.WIDE_ASPECT)
        assertEquals(0.75f, wideX, 1e-5f)
        assertEquals(1f, wideY, 1e-5f)
    }

    @Test
    fun textureMatrixCropsAboutTheCentreThenTurns() {
        val straight = FrameGeometry.textureMatrix(0, 1f, 0.75f)
        assertPoint(0.5f, 0.5f, FrameGeometry.apply(straight, 0.5f, 0.5f))
        assertPoint(0f, 0.125f, FrameGeometry.apply(straight, 0f, 0f))
        assertPoint(1f, 0.875f, FrameGeometry.apply(straight, 1f, 1f))
        val quarter = FrameGeometry.textureMatrix(1, 0.75f, 1f)
        assertPoint(0.5f, 0.5f, FrameGeometry.apply(quarter, 0.5f, 0.5f))
        // Frame bottom-left lands on the picture's bottom-right, inset by the crop.
        assertPoint(1f, 0.125f, FrameGeometry.apply(quarter, 0f, 0f))
        assertPoint(0f, 0.875f, FrameGeometry.apply(quarter, 1f, 1f))
    }

    @Test
    fun quarterTurnsWrapAndAddTheUsersChoice() {
        assertEquals(0, FrameGeometry.quarterTurns(0, 0))
        assertEquals(2, FrameGeometry.quarterTurns(0, 180))
        assertEquals(FrameGeometry.quarterTurns(90, 0), FrameGeometry.quarterTurns(270, 180))
        assertEquals(0, FrameGeometry.quarterTurns(0, 360))
    }

    @Test
    fun frameShapeFollowsTheHoldOnlyInAuto() {
        assertTrue(FrameGeometry.isTall(FrameMode.AUTO, 1080, 2340))
        assertTrue(!FrameGeometry.isTall(FrameMode.AUTO, 2340, 1080))
        assertTrue(!FrameGeometry.isTall(FrameMode.WIDE, 1080, 2340))
        assertTrue(FrameGeometry.isTall(FrameMode.TALL, 2340, 1080))
    }

    @Test
    fun dateStampStylesAndThrowbackYear() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 30, 15, 36, 26) }.time
        assertEquals(listOf("30 12 2026  15:36:26"), OverlayText.dateLines(now, DateStyle.CLASSIC, 0))
        assertEquals(listOf("PM 3:36", "DEC. 30 1989"), OverlayText.dateLines(now, DateStyle.CAMCORDER, 1989))
        assertEquals(listOf("12/30/2026  3:36 PM"), OverlayText.dateLines(now, DateStyle.US_SLASH, 0))
        assertEquals(listOf("DEC 30 1995"), OverlayText.dateLines(now, DateStyle.DATE_ONLY, 1995))
        assertEquals("SP 1:01:07", OverlayText.counter(3667))
    }

    private fun assertPoint(x: Float, y: Float, actual: Pair<Float, Float>) {
        assertEquals(x, actual.first, 1e-5f)
        assertEquals(y, actual.second, 1e-5f)
    }
}
