package cat.alysis.vhscam

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class CornerLabel(val label: String, val text: String) {
    PLAY("PLAY", "PLAY \u25B6"),
    REC("REC", "REC \u25CF"),
    PAUSE("PAUSE", "PAUSE \u25AE\u25AE"),
    REWIND("REW", "\u25C0\u25C0 REW"),
    FAST_FORWARD("FF", "FF \u25B6\u25B6"),
    OFF("OFF", ""),
}

enum class DateStyle(val label: String) {
    CLASSIC("30 12 2026 15:36:26"),
    CAMCORDER("DEC. 30 2026 + PM 3:36"),
    US_SLASH("12/30/2026 3:36 PM"),
    DATE_ONLY("DEC 30 2026"),
    TIME_ONLY("15:36:26"),
}

enum class OverlayColor(val label: String, val rgb: Int) {
    ORANGE("ORANGE", 0xFF6A00),
    WHITE("WHITE", 0xF2F2F2),
    YELLOW("YELLOW", 0xFFE02A),
    GREEN("GREEN", 0x49F25A),
    CYAN("CYAN", 0x4FE6FF),
}

/** What is printed on top of the picture. The defaults are what the app has always shown. */
data class OverlaySettings(
    val cornerLabel: CornerLabel = CornerLabel.PLAY,
    val dateStamp: Boolean = true,
    val dateStyle: DateStyle = DateStyle.CLASSIC,
    /** 0 prints the real year; any other value is printed in its place. */
    val throwbackYear: Int = 0,
    val tapeCounter: Boolean = false,
    val battery: Boolean = false,
    val viewfinderMarks: Boolean = false,
    val caption: String = "",
    val color: OverlayColor = OverlayColor.ORANGE,
    /** False hides everything printed on the picture without losing the choices above. */
    val enabled: Boolean = true,
) {
    fun toMap(): Map<String, String> = mapOf(
        "cornerLabel" to cornerLabel.name,
        "dateStamp" to dateStamp.toString(),
        "dateStyle" to dateStyle.name,
        "throwbackYear" to throwbackYear.toString(),
        "tapeCounter" to tapeCounter.toString(),
        "battery" to battery.toString(),
        "viewfinderMarks" to viewfinderMarks.toString(),
        "caption" to caption,
        "color" to color.name,
        "enabled" to enabled.toString(),
    )

    companion object {
        val THROWBACK_YEARS = listOf(0, 1984, 1987, 1989, 1992, 1995, 1999)
        const val MAX_CAPTION = 24

        fun fromMap(values: Map<String, String>): OverlaySettings {
            val defaults = OverlaySettings()
            return OverlaySettings(
                cornerLabel = CornerLabel.entries.firstOrNull { it.name == values["cornerLabel"] } ?: defaults.cornerLabel,
                dateStamp = values["dateStamp"]?.toBooleanStrictOrNull() ?: defaults.dateStamp,
                dateStyle = DateStyle.entries.firstOrNull { it.name == values["dateStyle"] } ?: defaults.dateStyle,
                throwbackYear = values["throwbackYear"]?.toIntOrNull()?.takeIf { it in THROWBACK_YEARS } ?: 0,
                tapeCounter = values["tapeCounter"]?.toBooleanStrictOrNull() ?: defaults.tapeCounter,
                battery = values["battery"]?.toBooleanStrictOrNull() ?: defaults.battery,
                viewfinderMarks = values["viewfinderMarks"]?.toBooleanStrictOrNull() ?: defaults.viewfinderMarks,
                caption = (values["caption"] ?: "").take(MAX_CAPTION),
                color = OverlayColor.entries.firstOrNull { it.name == values["color"] } ?: defaults.color,
                enabled = values["enabled"]?.toBooleanStrictOrNull() ?: defaults.enabled,
            )
        }
    }
}

object OverlayText {
    /** The date-stamp lines, top to bottom, for [now] in the chosen style and (optional) throwback year. */
    fun dateLines(now: Date, style: DateStyle, throwbackYear: Int): List<String> {
        val shown = if (throwbackYear == 0) now else Calendar.getInstance().apply {
            time = now
            // Feb 29 in a non-leap throwback year rolls to Mar 1, which is fine for a date stamp.
            set(Calendar.YEAR, throwbackYear)
        }.time
        fun format(pattern: String) = SimpleDateFormat(pattern, Locale.US).format(shown)
        return when (style) {
            DateStyle.CLASSIC -> listOf(format("dd MM yyyy  HH:mm:ss"))
            DateStyle.CAMCORDER -> listOf(format("a h:mm"), format("MMM. d yyyy").uppercase(Locale.US))
            DateStyle.US_SLASH -> listOf(format("M/d/yyyy  h:mm a"))
            DateStyle.DATE_ONLY -> listOf(format("MMM d yyyy").uppercase(Locale.US))
            DateStyle.TIME_ONLY -> listOf(format("HH:mm:ss"))
        }
    }

    /** Tape counter text, e.g. "SP 0:01:07". */
    fun counter(elapsedSeconds: Long): String {
        val seconds = elapsedSeconds.coerceAtLeast(0)
        return "SP %d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}
