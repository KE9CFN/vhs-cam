package cat.alysis.vhscam

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Process
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.system.exitProcess

class VhsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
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

    private companion object {
        const val CRASH_CHANNEL_ID = "vhscam-crashes"
        const val CRASH_NOTIFICATION_ID = 1_001
        const val CRASH_FILE_NAME = "crash.txt"
    }
}
