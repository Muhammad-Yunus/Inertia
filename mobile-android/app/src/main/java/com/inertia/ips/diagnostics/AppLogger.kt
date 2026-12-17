package com.inertia.ips.diagnostics

import android.content.Context
import android.os.Build
import android.util.Log
import com.inertia.ips.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val timeLabel: String,
    val level: LogLevel,
    val category: String,
    val threadName: String,
    val message: String,
    val throwableSummary: String? = null,
)

object AppLogger {

    private const val MAX_ENTRIES = 400
    private const val CRASH_FILE_NAME = "inertia_last_crash.log"

    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)
    private val throttleMap = ConcurrentHashMap<String, Long>()
    private val initialized = AtomicBoolean(false)
    private var nextId = 1L
    private var crashFile: File? = null

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val timeFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val file = File(appCtx.filesDir, CRASH_FILE_NAME)
        crashFile = file

        if (file.exists()) {
            val crashText = runCatching { file.readText() }.getOrNull().orEmpty()
            runCatching { file.delete() }
            if (crashText.isNotBlank()) {
                log(
                    level = LogLevel.ERROR,
                    category = "Crash",
                    message = "Previous runtime crash recovered from disk",
                    throwableSummary = crashText.take(3000),
                )
            }
        }

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val report = buildString {
                    appendLine("Timestamp: ${Date()}")
                    appendLine("Device: ${Build.MANUFACTURER ?: "unknown"} ${Build.MODEL ?: "device"} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Thread: ${thread.name}")
                    appendLine(sw.toString())
                }
                crashFile?.writeText(report)
                Log.e("InertiaIPS.Crash", "Uncaught exception on thread ${thread.name}", throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        i(
            "Lifecycle",
            "AppLogger initialized (${Build.MANUFACTURER ?: "unknown"} ${Build.MODEL ?: "device"}, Android ${Build.VERSION.RELEASE ?: "?"} / SDK ${Build.VERSION.SDK_INT}, v${BuildConfig.VERSION_NAME})",
        )
    }

    fun d(category: String, message: String) = log(LogLevel.DEBUG, category, message)
    fun i(category: String, message: String) = log(LogLevel.INFO, category, message)
    fun w(category: String, message: String, error: Throwable? = null) =
        log(LogLevel.WARN, category, message, error?.formatCompact())

    fun e(category: String, message: String, error: Throwable? = null) =
        log(LogLevel.ERROR, category, message, error?.formatCompact())

    fun logThrottled(
        key: String,
        minIntervalMs: Long,
        level: LogLevel,
        category: String,
        message: String,
        error: Throwable? = null,
    ) {
        val now = System.currentTimeMillis()
        val prev = throttleMap[key] ?: 0L
        if (now - prev < minIntervalMs) return
        throttleMap[key] = now
        log(level, category, message, error?.formatCompact())
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
        i("Lifecycle", "Diagnostics log buffer cleared")
    }

    fun exportDiagnosticsText(
        activeBackendUrl: String,
        activeWsUrl: String,
        gmapsKeyConfigured: Boolean,
        arCoreSummary: String,
    ): String {
        val snapshot = _entries.value
        val abis = Build.SUPPORTED_ABIS?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "jvm-test"
        val header = buildString {
            appendLine("=== Inertia IPS Mobile Diagnostics ===")
            appendLine("App Version : ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device      : ${Build.MANUFACTURER ?: "unknown"} ${Build.MODEL ?: "device"} (Android ${Build.VERSION.RELEASE ?: "?"}, API ${Build.VERSION.SDK_INT})")
            appendLine("ABI         : $abis")
            appendLine("Backend URL : $activeBackendUrl")
            appendLine("WS URL      : $activeWsUrl")
            appendLine("GMaps Key   : ${if (gmapsKeyConfigured) "Configured" else "Not configured"}")
            appendLine("ARCore Info : $arCoreSummary")
            appendLine("Log Count   : ${snapshot.size}")
            appendLine("======================================")
        }
        val body = snapshot.joinToString(separator = "\n") { entry ->
            val errPart = entry.throwableSummary?.let { "\n    $it" } ?: ""
            "[${entry.timeLabel}] ${entry.level.name.padEnd(5)} [${entry.category}/${entry.threadName}] ${entry.message}$errPart"
        }
        return "$header\n$body"
    }

    private fun log(
        level: LogLevel,
        category: String,
        message: String,
        throwableSummary: String? = null,
    ) {
        val now = System.currentTimeMillis()
        val tag = "InertiaIPS.$category"
        val logText = if (throwableSummary.isNullOrBlank()) message else "$message | $throwableSummary"
        runCatching {
            when (level) {
                LogLevel.DEBUG -> Log.d(tag, logText)
                LogLevel.INFO -> Log.i(tag, logText)
                LogLevel.WARN -> Log.w(tag, logText)
                LogLevel.ERROR -> Log.e(tag, logText)
            }
        }

        val entry = LogEntry(
            id = synchronized(lock) { nextId++ },
            timestampMs = now,
            timeLabel = timeFormatter.get()?.format(Date(now)) ?: now.toString(),
            level = level,
            category = category,
            threadName = Thread.currentThread().name.take(18),
            message = message,
            throwableSummary = throwableSummary,
        )

        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
    }

    private fun Throwable.formatCompact(): String {
        val sw = StringWriter()
        printStackTrace(PrintWriter(sw))
        return sw.toString().lineSequence().take(12).joinToString(" | ")
    }
}
