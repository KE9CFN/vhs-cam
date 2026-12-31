package cat.alysis.vhscam

import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * Picks the one EGL config used for both the screen and the video encoder: plain 8-bit RGBA that the
 * encoder accepts. [RecordingEngine] reuses this config for its surface, so the two always match.
 */
class RecordableConfigChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig =
        choose(egl, display, recordable = true)
            ?: choose(egl, display, recordable = false)
            ?: error("No usable OpenGL ES 3 display config")

    private fun choose(egl: EGL10, display: EGLDisplay, recordable: Boolean): EGLConfig? {
        val wanted = mutableListOf(
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_ALPHA_SIZE, 8,
            EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        )
        if (recordable) wanted += listOf(EGL_RECORDABLE_ANDROID, 1)
        wanted += EGL10.EGL_NONE
        val attrs = wanted.toIntArray()
        val count = IntArray(1)
        if (!egl.eglChooseConfig(display, attrs, null, 0, count) || count[0] <= 0) return null
        val configs = arrayOfNulls<EGLConfig>(count[0])
        if (!egl.eglChooseConfig(display, attrs, configs, configs.size, count)) return null
        val found = configs.take(count[0]).filterNotNull()
        val value = IntArray(1)
        fun size(config: EGLConfig, attribute: Int): Int =
            if (egl.eglGetConfigAttrib(display, config, attribute, value)) value[0] else -1
        // The sizes asked for are minimums, and deeper (10-bit) configs sort first. Take exactly 8 bits.
        return found.firstOrNull {
            size(it, EGL10.EGL_RED_SIZE) == 8 && size(it, EGL10.EGL_GREEN_SIZE) == 8 &&
                size(it, EGL10.EGL_BLUE_SIZE) == 8 && size(it, EGL10.EGL_ALPHA_SIZE) == 8
        } ?: found.firstOrNull()
    }

    private companion object {
        const val EGL_OPENGL_ES3_BIT = 0x0040
        const val EGL_RECORDABLE_ANDROID = 0x3142
    }
}
