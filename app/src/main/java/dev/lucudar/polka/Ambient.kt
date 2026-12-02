package dev.lucudar.polka

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.random.Random

/**
 * Фоновый экран. Полкой не пользуются: ряды и шапка гаснут, остаются крупные часы, дата и погода
 * поверх приглушённых обоев. Картинка стоит и перерисовывается раз в минуту, видеочип отдыхает.
 * Блок раз в минуту чуть смещается, чтобы на экране ничего не выгорало.
 */
@SuppressLint("ViewConstructor")
class AmbientView(context: Context) : FrameLayout(context) {
    private val block = LinearLayout(context)
    private val clock = TextView(context)
    private val date = TextView(context)
    private val weatherRow = LinearLayout(context)
    private val temp = TextView(context)
    private val word = TextView(context)

    init {
        // Затемнение поверх обоев. Ряды под ним в это время не рисуются вовсе, см. HomeController.
        setBackgroundColor(0xA6000000.toInt())
        val wrap = LayoutParams.WRAP_CONTENT
        block.orientation = LinearLayout.VERTICAL
        block.gravity = Gravity.CENTER_HORIZONTAL
        clock.polkaText(128f, Fonts.semibold(context), Palette.text.argb)
        clock.fontFeatureSettings = "tnum"
        block.addView(clock, LinearLayout.LayoutParams(wrap, wrap))
        date.polkaText(28f, Fonts.regular(context), Palette.textSecondary.argb)
        block.addView(date, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = context.pxi(Space.xs) })
        temp.polkaText(36f, Fonts.medium(context), Palette.text.argb)
        word.polkaText(24f, Fonts.regular(context), Palette.textSecondary.argb)
        weatherRow.orientation = LinearLayout.HORIZONTAL
        weatherRow.addView(temp, LinearLayout.LayoutParams(wrap, wrap))
        weatherRow.addView(word, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = context.pxi(Space.m) })
        block.addView(weatherRow, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = context.pxi(Space.xl) })
        addView(block, LayoutParams(wrap, wrap, Gravity.CENTER))
    }

    /** Что на экране: время, дата (если включена) и погода с названием места (если есть свежая). */
    fun show(time: String, day: String?, weather: WeatherNow?) {
        if (clock.text.toString() != time) clock.text = time
        date.visibleIf(day != null)
        if (day != null) date.text = day
        weatherRow.visibleIf(weather != null)
        if (weather != null) {
            temp.text = weather.tempText
            word.text = listOf(weather.word, weather.place.title).filter { it.isNotEmpty() }.joinToString(", ")
        }
    }

    /** Смещение до 48 dp от центра: заметно для пикселей, незаметно для глаза. */
    fun drift(animate: Boolean) {
        val x = Random.nextInt(-context.pxi(48f), context.pxi(48f) + 1).toFloat()
        val y = Random.nextInt(-context.pxi(32f), context.pxi(32f) + 1).toFloat()
        block.animate().cancel()
        if (animate) {
            block.animate().translationX(x).translationY(y).setDuration(2_000L).setInterpolator(DecelerateInterpolator()).start()
        } else {
            block.translationX = x
            block.translationY = y
        }
    }

    fun center() {
        block.animate().cancel()
        block.translationX = 0f
        block.translationY = 0f
    }
}
