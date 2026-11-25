package com.myvu.client.core

import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.myvu.client.BuildConfig
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.Deque
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Supported device categories/sources for unified activity logging.
 */
enum class DeviceSource(val displayName: String, val tagKey: String) {
    ALL("Todos", "all"),
    GLASSES("Gafas MYVU", "glasses"),
    BLUETOOTH("Dispositivos BT", "bluetooth"),
    PHONE("Teléfono / Sistema", "phone"),
    AI("Asistente IA", "ai")
}

/**
 * Structured log record containing metadata for rich filtering and presentation.
 */
data class LogEntry(
    val id: Long,
    val timestamp: Long,
    val source: DeviceSource,
    val level: Int,
    val tag: String,
    val message: String,
    val throwable: Throwable? = null,
    val deviceName: String? = null,
    val formattedLine: String = ""
)

/**
 * A process-wide log ring buffer with listeners and SharedFlow support.
 *
 * The connection runs on background threads while the UI comes and goes, so
 * log lines are buffered here and replayed when a screen attaches. Listeners
 * are always invoked on the main thread.
 *
 * Every Android touchpoint is guarded: android.jar's classes are non-functional
 * stubs under JVM unit tests, and without these guards merely logging would
 * throw ExceptionInInitializerError and make every pure-logic class that logs
 * untestable off-device.
 */
object LogBus {
    const val TAG = "myvu"
    private const val CAPACITY = 2000

    fun interface Listener {
        fun onLine(line: String)
    }

    fun interface EntryListener {
        fun onEntry(entry: LogEntry)
    }

    data class LogMessage(
        val level: Int,
        val message: String,
        val throwable: Throwable? = null,
        val timestamp: Long = System.currentTimeMillis()
    )

    private val BUFFER: Deque<String> = ArrayDeque(CAPACITY)
    private val ENTRIES: Deque<LogEntry> = ArrayDeque(CAPACITY)
    private val LISTENERS = CopyOnWriteArrayList<Listener>()
    private val ENTRY_LISTENERS = CopyOnWriteArrayList<EntryListener>()
    private val STAMP = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
    private val LOCK = Any()
    private var sequenceCounter = 0L

    private val _logFlow = MutableSharedFlow<LogMessage>(extraBufferCapacity = 64)
    val logFlow: SharedFlow<LogMessage> = _logFlow.asSharedFlow()

    private val _entryFlow = MutableSharedFlow<LogEntry>(extraBufferCapacity = 128)
    val entryFlow: SharedFlow<LogEntry> = _entryFlow.asSharedFlow()

    /** Null when there is no Android runtime (i.e. under JVM unit tests). */
    private val MAIN: Handler? by lazy { createMainHandler() }

    private fun createMainHandler(): Handler? {
        return try {
            val looper = Looper.getMainLooper()
            if (looper != null) Handler(looper) else null
        } catch (ignored: Throwable) {
            null // no Android runtime
        }
    }

    @Volatile
    @JvmStatic
    var isEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                clear()
            }
        }

    @JvmStatic
    @JvmOverloads
    fun log(
        msg: String,
        source: DeviceSource? = null,
        tag: String = TAG,
        deviceName: String? = null
    ) {
        if (!isEnabled) return
        val safe = redact(msg)
        androidLog(Log.INFO, tag, safe, null)
        val finalSource = source ?: inferDeviceSource(safe, tag)
        emit(Log.INFO, stamp() + "  " + safe, safe, null, finalSource, tag, deviceName)
    }

    @JvmStatic
    @JvmOverloads
    fun warn(
        msg: String,
        source: DeviceSource? = null,
        tag: String = TAG,
        deviceName: String? = null
    ) {
        if (!isEnabled) return
        val safe = redact(msg)
        androidLog(Log.WARN, tag, safe, null)
        val finalSource = source ?: inferDeviceSource(safe, tag)
        emit(Log.WARN, stamp() + "  !! " + safe, safe, null, finalSource, tag, deviceName)
    }

    @JvmStatic
    @JvmOverloads
    fun error(
        msg: String,
        t: Throwable? = null,
        source: DeviceSource? = null,
        tag: String = TAG,
        deviceName: String? = null
    ) {
        if (!isEnabled) return
        val safe = redact(msg)
        androidLog(Log.ERROR, tag, safe, t)
        val detail = if (t == null) safe else redact("$safe: ${t.javaClass.simpleName}: ${t.message}")
        val finalSource = source ?: inferDeviceSource(safe, tag)
        emit(Log.ERROR, stamp() + "  !! " + detail, safe, t, finalSource, tag, deviceName)
    }

    @JvmStatic
    fun glasses(msg: String, level: Int = Log.INFO) {
        when (level) {
            Log.WARN -> warn(msg, source = DeviceSource.GLASSES)
            Log.ERROR -> error(msg, null, source = DeviceSource.GLASSES)
            else -> log(msg, source = DeviceSource.GLASSES)
        }
    }

    @JvmStatic
    fun bluetooth(msg: String, deviceName: String? = null, level: Int = Log.INFO) {
        when (level) {
            Log.WARN -> warn(msg, source = DeviceSource.BLUETOOTH, deviceName = deviceName)
            Log.ERROR -> error(msg, null, source = DeviceSource.BLUETOOTH, deviceName = deviceName)
            else -> log(msg, source = DeviceSource.BLUETOOTH, deviceName = deviceName)
        }
    }

    @JvmStatic
    fun phone(msg: String, level: Int = Log.INFO) {
        when (level) {
            Log.WARN -> warn(msg, source = DeviceSource.PHONE)
            Log.ERROR -> error(msg, null, source = DeviceSource.PHONE)
            else -> log(msg, source = DeviceSource.PHONE)
        }
    }

    @JvmStatic
    fun ai(msg: String, level: Int = Log.INFO) {
        when (level) {
            Log.WARN -> warn(msg, source = DeviceSource.AI)
            Log.ERROR -> error(msg, null, source = DeviceSource.AI)
            else -> log(msg, source = DeviceSource.AI)
        }
    }

    /** Detalle a nivel de trama: solo logcat y solo en builds debug (nunca en release ni en el buffer de pantalla). */
    @JvmStatic
    fun trace(msg: String) {
        if (!isEnabled || !BuildConfig.DEBUG) return
        androidLog(Log.DEBUG, TAG, redact(msg), null)
    }

    // Whole-word patterns: substring matching made "ble" hit "available"/"unable" and the
    // app tag "myvu" (present on every line) classify everything as GLASSES.
    private val GLASSES_WORDS = Regex(
        "(?<![\\p{L}\\d])(glasses|gafas|lens|lente|temple|patilla|touchpad|hud|flyme|gestures?|rfcomm|relay|spp|" +
            "action_btn|action_button|glass_event|teleprompter|myvu fbc\\w*)(?![\\p{L}\\d])"
    )
    private val BLUETOOTH_WORDS = Regex(
        "(?<![\\p{L}\\d])(bluetooth|headphones?|headset|audífonos?|a2dp|hfp|ble|gatt|sco|bond(ed|ing)?|airpods|galaxy buds|bt device|audio device)(?![\\p{L}\\d])"
    )
    private val AI_WORDS = Regex(
        "(?<![\\p{L}\\d])(ai|ia|gemini|aura|assistant|agente|chat|llm|stt|tts|transcri\\w*|whisper|groq|openai|claude|speech|skill\\w*|prompt)(?![\\p{L}\\d])"
    )

    /** Classifies a line by its message only (the tag is the same for the whole app). */
    internal fun inferDeviceSource(msg: String, @Suppress("UNUSED_PARAMETER") tag: String): DeviceSource {
        val lower = msg.lowercase(Locale.ROOT)
        return when {
            GLASSES_WORDS.containsMatchIn(lower) -> DeviceSource.GLASSES
            BLUETOOTH_WORDS.containsMatchIn(lower) -> DeviceSource.BLUETOOTH
            AI_WORDS.containsMatchIn(lower) -> DeviceSource.AI
            else -> DeviceSource.PHONE
        }
    }

    private fun androidLog(level: Int, tag: String, msg: String, t: Throwable?) {
        try {
            when (level) {
                Log.WARN -> Log.w(tag, msg)
                Log.ERROR -> Log.e(tag, msg, t)
                Log.DEBUG -> Log.d(tag, msg)
                else -> Log.i(tag, msg)
            }
        } catch (ignored: Throwable) {
            // Stubbed android.util.Log under unit tests.
        }
    }

    private fun stamp(): String = STAMP.format(LocalTime.now())

    // Redacción: nunca dejar credenciales ni PII en el buffer (visible en UI/exportable) ni en logcat.
    private val SECRET_PATTERN = Regex(
        "(?i)(bearer\\s+|api[_-]?key[\"'=:\\s]+|token[\"'=:\\s]+|authorization[\"'=:\\s]+|sk-|gsk_|nvapi-)[A-Za-z0-9._\\-]{8,}"
    )
    private val EMAIL_PATTERN = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val MAC_PATTERN = Regex("(?i)\\b(?:[0-9a-f]{2}:){4}([0-9a-f]{2}:[0-9a-f]{2})\\b")

    /** Oculta secretos y emails siempre; la MAC completa solo se conserva en builds debug. */
    @JvmStatic
    internal fun redact(msg: String): String {
        var out = SECRET_PATTERN.replace(msg) { it.groupValues[1] + "***" }
        out = EMAIL_PATTERN.replace(out, "***@***")
        if (!BuildConfig.DEBUG) out = MAC_PATTERN.replace(out) { "**:**:**:**:" + it.groupValues[1] }
        return out
    }

    private fun emit(
        level: Int,
        line: String,
        rawMsg: String,
        t: Throwable?,
        source: DeviceSource,
        tag: String,
        deviceName: String?
    ) {
        val now = System.currentTimeMillis()
        val entry: LogEntry
        synchronized(LOCK) {
            sequenceCounter++
            entry = LogEntry(
                id = sequenceCounter,
                timestamp = now,
                source = source,
                level = level,
                tag = tag,
                message = rawMsg,
                throwable = t,
                deviceName = deviceName,
                formattedLine = line
            )
            if (BUFFER.size >= CAPACITY) BUFFER.removeFirst()
            BUFFER.addLast(line)

            if (ENTRIES.size >= CAPACITY) ENTRIES.removeFirst()
            ENTRIES.addLast(entry)
        }

        _logFlow.tryEmit(LogMessage(level, rawMsg, t, now))
        _entryFlow.tryEmit(entry)

        if (LISTENERS.isEmpty() && ENTRY_LISTENERS.isEmpty()) return

        val dispatch = Runnable {
            for (l in LISTENERS) {
                l.onLine(line)
            }
            for (el in ENTRY_LISTENERS) {
                el.onEntry(entry)
            }
        }
        val handler = MAIN
        if (handler != null) {
            handler.post(dispatch)
        } else {
            dispatch.run() // no looper: deliver inline
        }
    }

    /** Returns the buffered history formatted lines so a newly attached screen can catch up. */
    @JvmStatic
    fun history(): List<String> {
        synchronized(LOCK) {
            return ArrayList(BUFFER)
        }
    }

    /** Returns the structured history records. */
    @JvmStatic
    fun entries(): List<LogEntry> {
        synchronized(LOCK) {
            return ArrayList(ENTRIES)
        }
    }

    @JvmStatic
    fun addListener(l: Listener) {
        LISTENERS.addIfAbsent(l)
    }

    @JvmStatic
    fun removeListener(l: Listener) {
        LISTENERS.remove(l)
    }

    @JvmStatic
    fun addEntryListener(l: EntryListener) {
        ENTRY_LISTENERS.addIfAbsent(l)
    }

    @JvmStatic
    fun removeEntryListener(l: EntryListener) {
        ENTRY_LISTENERS.remove(l)
    }

    @JvmStatic
    fun clear() {
        synchronized(LOCK) {
            BUFFER.clear()
            ENTRIES.clear()
        }
    }
}

