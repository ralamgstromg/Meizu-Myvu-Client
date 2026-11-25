package com.myvu.client.app

import android.content.Context
import android.os.Looper
import com.myvu.client.core.LogBus
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Global uncaught exception handler and diagnostic reporter.
 * 1. Captures unexpected exceptions on both background threads and the main UI thread.
 * 2. Writes full diagnostic crash reports to internal storage (`filesDir/logs`) and [LogBus].
 * 3. Always delegates to the system default uncaught exception handler so crashes are never swallowed.
 */
object CrashReporter {

    fun install(context: Context) {
        val appCtx = try { context.applicationContext } catch (_: Throwable) { null }
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val isMain = try {
                    val mainLooper = Looper.getMainLooper()
                    mainLooper != null && thread == mainLooper.thread
                } catch (_: Throwable) {
                    false
                }

                val timeStamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())

                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stackTrace = sw.toString()

                val crashLog = """
                    ================ CRASH REPORT ================
                    Time: $timeStamp
                    Thread: ${thread.name} (ID: ${thread.id}, isMain: $isMain)
                    Exception: ${throwable.javaClass.name}
                    Message: ${throwable.message}
                    ---------------- STACK TRACE -----------------
                    $stackTrace
                    ==============================================
                """.trimIndent()

                LogBus.error(
                    "UNCAUGHT EXCEPTION [mainThread=$isMain, thread='${thread.name}']: " +
                        "${throwable.javaClass.name}: ${throwable.message}",
                    throwable
                )

                if (appCtx != null) {
                    saveCrashReportToFile(appCtx, crashLog)
                }
            } catch (_: Throwable) {
                // Ignore any internal crash reporter exception
            }

            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    const val MAX_LOG_BYTES = 1L * 1024 * 1024
    const val KEEP_LOG_FILES = 5

    /** Crash log files, newest first: crash_log.txt, crash_log.1.txt, ... */
    fun logFiles(context: Context): List<File> {
        val dir = logDir(context)
        return (listOf(File(dir, "crash_log.txt")) + (1 until KEEP_LOG_FILES).map { File(dir, "crash_log.$it.txt") })
            .filter { it.exists() }
    }

    internal fun logDir(context: Context): File =
        File(context.filesDir, "logs").apply { mkdirs() }

    /** Shifts crash_log.txt -> .1 -> .2 ... once it exceeds [maxBytes]; drops the oldest. */
    internal fun rotateIfNeeded(dir: File, maxBytes: Long = MAX_LOG_BYTES) {
        val current = File(dir, "crash_log.txt")
        if (!current.exists() || current.length() < maxBytes) return
        File(dir, "crash_log.${KEEP_LOG_FILES - 1}.txt").delete()
        for (i in KEEP_LOG_FILES - 2 downTo 1) {
            File(dir, "crash_log.$i.txt").takeIf { it.exists() }?.renameTo(File(dir, "crash_log.${i + 1}.txt"))
        }
        current.renameTo(File(dir, "crash_log.1.txt"))
    }

    private fun saveCrashReportToFile(context: Context, report: String) {
        try {
            val dir = logDir(context)
            rotateIfNeeded(dir)
            FileWriter(File(dir, "crash_log.txt"), true).use { writer ->
                writer.appendLine(report)
            }
        } catch (e: Exception) {
            runCatching { LogBus.warn("CrashReporter: Could not write crash log: ${e.message}") }
        }
    }
}
