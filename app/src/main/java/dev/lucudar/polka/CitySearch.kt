package dev.lucudar.polka

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Найденный город и подпись к нему (область, страна): чтобы отличить Берлин от Берлина в Нью-Гэмпшире. */
class CityHit(val place: Place, val detail: String)

/** Поиск города по названию в Open-Meteo: без ключа, названия приходят на русском. */
suspend fun searchCities(query: String): List<CityHit> = withContext(Dispatchers.IO) {
    val url = URL(
        "https://geocoding-api.open-meteo.com/v1/search?name=" + URLEncoder.encode(query, "UTF-8") +
            "&count=6&language=ru&format=json",
    )
    val connection = url.openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 10_000
    connection.setRequestProperty("User-Agent", "Polka-Launcher")
    try {
        if (connection.responseCode != HttpURLConnection.HTTP_OK) error("HTTP ${connection.responseCode}")
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        // Ничего не нашлось: в ответе просто нет поля results.
        val found = JSONObject(body).optJSONArray("results")
        val hits = ArrayList<CityHit>()
        if (found != null) {
            for (i in 0 until found.length()) {
                val o = found.getJSONObject(i)
                val name = o.getString("name")
                val detail = listOf(o.optString("admin1"), o.optString("country"))
                    .filter { it.isNotEmpty() && it != name }
                    .distinct()
                    .joinToString(", ")
                hits.add(CityHit(Place(name, o.getDouble("latitude"), o.getDouble("longitude")), detail))
            }
        }
        hits
    } finally {
        connection.disconnect()
    }
}

/**
 * Окно поиска города. Обычные View и клавиатура стика: поле ввода, строка состояния и до шести
 * найденных городов. OK на городе выбирает его, «Назад» закрывает окно.
 */
class CityDialog(
    activity: Activity,
    private val accent: Int,
    private val onAccent: Int,
    private val scope: CoroutineScope,
    private val onPicked: (Place) -> Unit,
) : Dialog(activity) {
    private val input = EditText(activity)
    private val status = TextView(activity)
    private val results = LinearLayout(activity)
    private var job: Job? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val ctx: Context = activity
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        val pad = ctx.pxi(Space.xl)
        box.setPadding(pad, pad, pad, pad)
        box.background = GradientDrawable().apply {
            cornerRadius = ctx.px(Radius.panel)
            setColor(Palette.glassBase.copy(alpha = 0.96f).argb)
            setStroke(ctx.pxi(1f), Palette.hairline.argb)
        }

        val title = TextView(ctx)
        title.polkaText(22f, Fonts.semibold(ctx), Palette.text.argb)
        title.text = "Свой город"
        box.addView(title, LinearLayout.LayoutParams(match, wrap))

        // Поле ввода: в фокусе кромка цветом выделения, как у всего остального в Полке.
        val field = GradientDrawable().apply {
            cornerRadius = ctx.px(Radius.row)
            setColor(Palette.tile.argb)
            setStroke(ctx.pxi(2f), Palette.hairline.argb)
        }
        input.background = field
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        input.typeface = Fonts.medium(ctx)
        input.setTextColor(Palette.text.argb)
        input.setHintTextColor(Palette.textSecondary.copy(alpha = 0.7f).argb)
        input.hint = "Например, Белград"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        input.maxLines = 1
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        val side = ctx.pxi(Space.l)
        input.setPadding(side, 0, side, 0)
        input.setOnFocusChangeListener { _, focused ->
            field.setStroke(ctx.pxi(2f), if (focused) accent else Palette.hairline.argb)
        }
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                search()
                true
            } else {
                false
            }
        }
        box.addView(input, LinearLayout.LayoutParams(match, ctx.pxi(Layout.row)).apply { topMargin = ctx.pxi(Space.l) })

        status.polkaText(15f, Fonts.regular(ctx), Palette.textSecondary.argb, lines = 2)
        status.text = "Набери название и\u00A0нажми поиск на\u00A0клавиатуре"
        box.addView(status, LinearLayout.LayoutParams(match, wrap).apply { topMargin = ctx.pxi(Space.m) })

        results.orientation = LinearLayout.VERTICAL
        box.addView(results, LinearLayout.LayoutParams(match, wrap).apply { topMargin = ctx.pxi(Space.s) })

        setContentView(box, ViewGroup.LayoutParams(ctx.pxi(440f), wrap))
        window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(ctx.pxi(440f), wrap)
            // Окно у верха экрана: клавиатура стика занимает низ и не закрывает найденное.
            w.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            val params = w.attributes
            params.y = ctx.pxi(48f)
            w.attributes = params
            w.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN,
            )
        }
        input.requestFocus()
    }

    override fun onStop() {
        job?.cancel()
        super.onStop()
    }

    private fun search() {
        val query = input.text.toString().trim()
        if (query.length < 2) {
            status.text = "Набери хотя\u00A0бы две буквы"
            return
        }
        val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        keyboard?.hideSoftInputFromWindow(input.windowToken, 0)
        job?.cancel()
        results.removeAllViews()
        status.text = "Ищу «$query»"
        job = scope.launch {
            val hits = try {
                searchCities(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!isShowing) return@launch
            if (hits == null) {
                status.text = "Не\u00A0получилось найти. Проверь интернет"
            } else if (hits.isEmpty()) {
                status.text = "Ничего не\u00A0нашлось. Попробуй другое написание"
            } else {
                status.text = "OK выбирает город"
                hits.forEach { addHit(it) }
                results.getChildAt(0)?.requestFocus()
            }
        }
    }

    private fun addHit(hit: CityHit) {
        val ctx = context
        val row = TextView(ctx)
        row.polkaText(18f, Fonts.medium(ctx), Palette.text.argb)
        row.text = if (hit.detail.isEmpty()) hit.place.title else "${hit.place.title}, ${hit.detail}"
        row.gravity = Gravity.CENTER_VERTICAL
        val side = ctx.pxi(Space.l)
        row.setPadding(side, 0, side, 0)
        val fill = GradientDrawable().apply {
            cornerRadius = ctx.px(Radius.row)
            setColor(Color.TRANSPARENT)
        }
        row.background = fill
        row.isFocusable = true
        row.isClickable = true
        row.setOnFocusChangeListener { _, focused ->
            fill.setColor(if (focused) accent else Color.TRANSPARENT)
            row.setTextColor(if (focused) onAccent else Palette.text.argb)
        }
        row.setOnClickListener {
            onPicked(hit.place)
            dismiss()
        }
        results.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.pxi(Layout.row)))
    }
}
