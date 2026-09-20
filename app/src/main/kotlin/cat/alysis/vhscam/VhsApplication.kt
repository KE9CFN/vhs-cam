package cat.alysis.vhscam

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.system.exitProcess

class VhsApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        installCrashHandler()
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CRASH_CHANNEL_ID,
                "VHS Cam crashes",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Makes startup failures available for diagnosis"
            },
        )
    }

    private fun installCrashHandler() {
        val platformHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { captureCrash(thread, error) }
            if (platformHandler != null) {
                platformHandler.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    private fun captureCrash(thread: Thread, error: Throwable) {
        val stackTrace = buildString {
            append("Thread: ")
            appendLine(thread.name)
            append(error.stackTraceToString())
        }
        val directory = getExternalFilesDir(null) ?: filesDir
        val crashFile = File(directory, CRASH_FILE_NAME)
        crashFile.writeText(stackTrace)
        runCatching { writePublicCrashReport(stackTrace) }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            val summary = error.message ?: error.javaClass.name
            val notification = Notification.Builder(this, CRASH_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("VHS Cam crashed")
                .setContentText(summary)
                .setStyle(
                    Notification.BigTextStyle().bigText(
                        "$summary\n\nCrash report: ${crashFile.absolutePath}\n\n${stackTrace.take(3_000)}",
                    ),
                )
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(CRASH_NOTIFICATION_ID, notification)
        }
    }

    private fun writePublicCrashReport(stackTrace: String) {
        val resolver = contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/"
        val existingUri = resolver.query(
            collection,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(PUBLIC_CRASH_FILE_NAME, relativePath),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(collection, cursor.getLong(0))
            } else {
                null
            }
        }
        val uri = existingUri ?: checkNotNull(
            resolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, PUBLIC_CRASH_FILE_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                },
            ),
        )
        checkNotNull(resolver.openOutputStream(uri, "wt")).writer(Charsets.UTF_8).use {
            it.write(stackTrace)
        }
    }

    private companion object {
        const val CRASH_CHANNEL_ID = "vhscam-crashes"
        const val CRASH_NOTIFICATION_ID = 1_001
        const val CRASH_FILE_NAME = "crash.txt"
        const val PUBLIC_CRASH_FILE_NAME = "vhs-cam-crash.txt"
    }
}
