package dev.lucudar.polka

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.concurrent.Executors

/**
 * Кеш плиток на диске. Подпись, баннер и иконку Android достаёт из APK каждого приложения:
 * на A35 это десятки миллисекунд на штуку, и так при каждом холодном запуске Полки
 * (на стике с 2 ГБ её выгружает из памяти почти любое тяжёлое приложение).
 * Здесь лежит готовое: PNG плитки и строка «время обновления|вид|тон|подпись».
 * Приложение обновилось или сменился язык системы: запись собирается заново.
 */
class TileCache(context: Context) {
    private val dir = File(context.cacheDir, "tiles")
    private val index = context.getSharedPreferences("polka_tiles", Context.MODE_PRIVATE)

    // Запись в один фоновый поток с низким приоритетом: сжатие PNG не должно мешать показу плиток.
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "polka-tiles").apply { priority = Thread.MIN_PRIORITY }
    }

    /** Подписи зависят от языка системы: сменился язык, кеш начинается заново. */
    fun open(locale: String) {
        if (index.getString(K_LOCALE, null) == locale) return
        index.edit().clear().putString(K_LOCALE, locale).apply()
    }

    /** Готовая плитка, если она есть и приложение с тех пор не обновлялось. */
    fun read(pkg: String, stamp: Long): Visual? {
        val line = index.getString(pkg, null) ?: return null
        val parts = line.split('|', limit = 4)
        if (parts.size < 4 || parts[0].toLongOrNull() != stamp) return null
        val kind = parts[1]
        val tone = parts[2].toIntOrNull() ?: 0
        val label = parts[3]
        if (kind == KIND_NONE) return Visual(stamp, label, null, null, tone)
        val bitmap = runCatching { BitmapFactory.decodeFile(file(pkg).path) }.getOrNull() ?: return null
        bitmap.prepareToDraw()
        val image = bitmap.asImageBitmap()
        return if (kind == KIND_BANNER) Visual(stamp, label, image, null, tone) else Visual(stamp, label, null, image, tone)
    }

    fun write(pkg: String, visual: Visual) {
        writer.execute {
            runCatching {
                val image = visual.banner ?: visual.icon
                val kind = when {
                    visual.banner != null -> KIND_BANNER
                    visual.icon != null -> KIND_ICON
                    else -> KIND_NONE
                }
                var saved = true
                if (image != null) {
                    dir.mkdirs()
                    // Сначала во временный файл: оборванная запись не оставит битую картинку.
                    val tmp = File(dir, "$pkg.tmp")
                    tmp.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
                    saved = tmp.renameTo(file(pkg))
                    if (!saved) tmp.delete()
                }
                if (saved) {
                    index.edit().putString(pkg, "${visual.stamp}|$kind|${visual.tone}|${visual.label}").apply()
                }
            }
        }
    }

    /** Приложения удалили: их записи и картинки больше не нужны. */
    fun prune(alive: Set<String>) {
        val gone = index.all.keys.filter { it != K_LOCALE && it !in alive }
        if (gone.isEmpty()) return
        writer.execute {
            runCatching {
                val editor = index.edit()
                gone.forEach {
                    editor.remove(it)
                    file(it).delete()
                }
                editor.apply()
            }
        }
    }

    private fun file(pkg: String) = File(dir, "$pkg.png")

    private companion object {
        const val K_LOCALE = "#locale"
        const val KIND_BANNER = "b"
        const val KIND_ICON = "i"
        const val KIND_NONE = "n"
    }
}
