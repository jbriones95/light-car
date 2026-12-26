package dev.jbrio.lightcar

import android.util.Log
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarLogLine
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide connection and diagnostics log.
 *
 * Session lines and non-session failures reported with [report] share one
 * bounded in-memory ring for the UI and one background writer for
 * `connection.log` (capped at 512 KB). Routine Android Auto traffic never
 * reaches this object; see `AaSession`.
 */
object CarLog {
    private const val TAG = "LightCar"
    private const val CAPACITY = 200
    private const val MAX_LOG_BYTES = 512 * 1024L

    private val lock = Any()
    private val ring = CarLogRing(CAPACITY)
    private val _lines = MutableStateFlow<List<CarLogLine>>(emptyList())
    val lines: StateFlow<List<CarLogLine>> = _lines

    @Volatile
    private var file: File? = null
    private val timeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        LightCarThreads.thread("lightcar-log", runnable)
    }

    fun setFile(target: File?) {
        file = target
    }

    /** Appends a line to the live log, logcat, and (when set) `connection.log`. */
    fun append(line: CarLogLine) {
        synchronized(lock) {
            ring.add(line)
            _lines.value = ring.snapshot()
            val target = file
            if (target != null) {
                writer.execute { runCatching { write(target, line) } }
            }
        }
        when (line.level) {
            CarLogLevel.Warn -> Log.w(TAG, line.text)
            CarLogLevel.Error -> Log.e(TAG, line.text)
            CarLogLevel.Info -> Log.i(TAG, line.text)
        }
    }

    /** Reports a non-session failure the user should be able to find in the connection log. */
    fun report(level: CarLogLevel, text: String) {
        append(CarLogLine(System.currentTimeMillis(), level, text))
    }

    fun persisted(): List<String> =
        file?.takeIf { it.isFile }?.readLines().orEmpty()

    fun clear() {
        val target = file
        synchronized(lock) {
            ring.clear()
            _lines.value = emptyList()
            if (target != null) {
                writer.execute { runCatching { target.delete() } }
            }
        }
    }

    /** Waits for queued writes to finish; used by tests. */
    internal fun awaitWrites() {
        val done = CountDownLatch(1)
        writer.execute { done.countDown() }
        check(done.await(5, TimeUnit.SECONDS)) { "log writer did not finish" }
    }

    private fun write(target: File, line: CarLogLine) {
        target.parentFile?.mkdirs()
        if (target.length() > MAX_LOG_BYTES) target.writeText("")
        val stamp = Instant.ofEpochMilli(line.timeMs)
            .atZone(ZoneId.systemDefault())
            .format(timeFormat)
        target.appendText("$stamp ${line.level} ${line.text}\n")
    }
}
