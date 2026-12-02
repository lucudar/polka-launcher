package dev.lucudar.polka

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * Замер скорости на самом стике, без компьютера.
 * Кадры: те же числа, что даёт adb shell dumpsys gfxinfo, время кадра окна от сигнала экрана
 * до готовой картинки. Запуск: от старта процесса до первых плиток.
 */
@Stable
class SpeedMeter(private val activity: Activity) {
    private val prefs = activity.applicationContext.getSharedPreferences("polka_speed", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val created = SystemClock.elapsedRealtime()
    private var worker: Handler? = null

    // Массивы и счётчик трогает только поток замера.
    private val total = LongArray(MAX_FRAMES)
    private val gpu = LongArray(MAX_FRAMES)
    private var count = 0

    var running by mutableStateOf(false)
        private set

    /** Последний и предыдущий замер кадров готовыми строками: удобно сравнить две настройки. */
    var frames by mutableStateOf<String?>(prefs.getString(K_FRAMES, null))
        private set
    var framesBefore by mutableStateOf<String?>(prefs.getString(K_FRAMES_BEFORE, null))
        private set

    /** Время запуска до первых плиток: с кешем плиток на диске и без него. */
    var startCached by mutableStateOf<String?>(prefs.getString(K_START_CACHED, null))
        private set
    var startFresh by mutableStateOf<String?>(prefs.getString(K_START_FRESH, null))
        private set

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        if (count < MAX_FRAMES && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
            total[count] = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            gpu[count] = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.GPU_DURATION) else 0L
            count++
        }
    }

    /** Считает кадры окна [millis] миллисекунд. Итог одной строкой или null, если кадров почти не было. */
    fun measure(millis: Long, mode: String, done: (String?) -> Unit) {
        if (running) return
        val handler = worker ?: run {
            val thread = HandlerThread("polka-frames")
            thread.start()
            Handler(thread.looper).also { worker = it }
        }
        val window = activity.window
        val hz = refreshRate()
        handler.post { count = 0 }
        if (runCatching { window.addOnFrameMetricsAvailableListener(listener, handler) }.isFailure) {
            done(null)
            return
        }
        running = true
        main.postDelayed({
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            handler.post {
                val text = summarize(mode, hz)
                main.post {
                    running = false
                    if (text != null) keep(text)
                    done(text)
                }
            }
        }, millis)
    }

    private fun summarize(mode: String, hz: Long): String? {
        val n = count
        if (n < MIN_FRAMES) return null
        val sorted = total.copyOf(n)
        sorted.sort()
        val median = sorted[n / 2] / 1_000_000f
        val p90 = sorted[n * 9 / 10] / 1_000_000f
        // Медленный кадр: не успел к следующему обновлению экрана.
        val budget = 1_000_000_000L / hz
        var slow = 0
        for (i in 0 until n) if (sorted[i] > budget) slow++
        val chip = gpu.copyOf(n)
        chip.sort()
        val chipMedian = chip[n / 2] / 1_000_000f
        return buildString {
            append("кадр ").append(median.roundToInt()).append(" мс, 9 из 10 до ").append(p90.roundToInt()).append(" мс")
            append(", медленных ").append(slow * 100 / n).append(" %")
            if (chipMedian > 0f) append(", видеочип ").append(chipMedian.roundToInt()).append(" мс")
            append(". ").append(n).append(" кадров, ").append(mode)
        }
    }

    private fun keep(text: String) {
        val before = frames
        framesBefore = before
        frames = text
        prefs.edit().putString(K_FRAMES, text).putString(K_FRAMES_BEFORE, before).apply()
    }

    /** Первые плитки на экране. [cached]: картинки взяты из кеша на диске, а не собраны из приложений. */
    fun noteStart(cached: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val born = Process.getStartElapsedRealtime()
        // Процесс мог подняться раньше экрана (заставка, установщик): тогда отсчёт от создания экрана.
        val from = if (created - born < 3_000L) born else created
        val text = "${now - from} мс"
        if (cached) {
            startCached = text
            prefs.edit().putString(K_START_CACHED, text).apply()
        } else {
            startFresh = text
            prefs.edit().putString(K_START_FRESH, text).apply()
        }
    }

    @Suppress("DEPRECATION")
    private fun refreshRate(): Long {
        val rate = runCatching { activity.windowManager.defaultDisplay.refreshRate }.getOrDefault(60f)
        return if (rate >= 24f) rate.roundToInt().toLong() else 60L
    }

    private companion object {
        const val MAX_FRAMES = 2400
        const val MIN_FRAMES = 30
        const val K_FRAMES = "frames"
        const val K_FRAMES_BEFORE = "frames_before"
        const val K_START_CACHED = "start_cached"
        const val K_START_FRESH = "start_fresh"
    }
}
