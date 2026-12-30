package cat.alysis.vhscam

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject

data class VhsAudioParameters(
    val lowPassHz: Float = 6_000f,
    val wobbleDepth: Float = 0.0015f,
    val wobbleRateHz: Float = 0.7f,
    val hissLevel: Float = 0.004f,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema", 1)
        .put("lowPassHz", lowPassHz)
        .put("wobbleDepth", wobbleDepth)
        .put("wobbleRateHz", wobbleRateHz)
        .put("hissLevel", hissLevel)

    companion object {
        fun fromJson(json: JSONObject) = VhsAudioParameters(
            lowPassHz = json.getDouble("lowPassHz").toFloat(),
            wobbleDepth = json.getDouble("wobbleDepth").toFloat(),
            wobbleRateHz = json.getDouble("wobbleRateHz").toFloat(),
            hissLevel = json.getDouble("hissLevel").toFloat(),
        )
    }
}

object MediaSidecar {
    fun write(context: Context, baseName: String, parameters: VhsAudioParameters): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$baseName.vhs.json")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            // Android 11+ only lets non-media files into Documents or Download through MediaStore.
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOCUMENTS}/VHSCam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(collection, values))
        resolver.openOutputStream(uri, "w")!!.bufferedWriter().use { it.write(parameters.toJson().toString(2)) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }
}
