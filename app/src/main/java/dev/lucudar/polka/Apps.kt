package dev.lucudar.polka

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class AppEntry(
    val pkg: String,
    val label: String,
    val banner: ImageBitmap?,
    val icon: ImageBitmap?,
    val isSystem: Boolean,
    val installedAt: Long,
    /** Тон плитки без ТВ-баннера, ARGB. 0: обычная тёмная плитка. */
    val tone: Int = 0,
)

/** Всё, что нужно плитке, кроме сведений о пакете. Лежит в памяти и в кеше на диске, см. TileCache. */
class Visual(val stamp: Long, val label: String, val banner: ImageBitmap?, val icon: ImageBitmap?, val tone: Int)

private const val HUE_BINS = 12

/**
 * Тон плитки для приложения без ТВ-баннера: самый заметный цвет иконки, приглушённый и тёмный,
 * чтобы светлая подпись читалась. Серая или чёрно-белая иконка: 0, плитка остаётся обычной.
 */
private fun iconTone(bitmap: Bitmap): Int {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return 0
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val hsl = FloatArray(3)
    val weight = FloatArray(HUE_BINS)
    val hueSum = FloatArray(HUE_BINS)
    val satSum = FloatArray(HUE_BINS)
    var opaque = 0
    var i = 0
    while (i < pixels.size) {
        val p = pixels[i]
        i += 7
        if ((p ushr 24) < 200) continue
        opaque++
        ColorUtils.colorToHSL(p, hsl)
        // Серое, почти чёрное и почти белое цвета не дают.
        if (hsl[1] < 0.25f || hsl[2] < 0.15f || hsl[2] > 0.9f) continue
        val bin = (hsl[0] / (360f / HUE_BINS)).toInt().coerceIn(0, HUE_BINS - 1)
        weight[bin] += 1f
        hueSum[bin] += hsl[0]
        satSum[bin] += hsl[1]
    }
    var best = 0
    for (k in 1 until HUE_BINS) if (weight[k] > weight[best]) best = k
    val count = weight[best]
    if (opaque < 24 || count < opaque * 0.08f) return 0
    hsl[0] = hueSum[best] / count
    hsl[1] = (satSum[best] / count).coerceIn(0.3f, 0.5f)
    hsl[2] = 0.25f
    return ColorUtils.HSLToColor(hsl)
}

/**
 * Список приложений: сначала ТВ-приложения (баннер 320 x 180), потом обычные.
 * Картинки кешируются по lastUpdateTime, поэтому возврат на главный экран почти бесплатный.
 */
class AppRepository(context: Context) {
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val cache: MutableMap<String, Visual> = ConcurrentHashMap()
    private val disk = TileCache(appContext)
    private val hits = AtomicInteger()
    private val mutex = Mutex()

    /** Сколько плиток последняя загрузка взяла из кеша на диске. Нужно замеру запуска. */
    val diskHits: Int
        get() = hits.get()

    suspend fun load(): List<AppEntry> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val found = LinkedHashMap<String, Pair<ResolveInfo, Boolean>>()
            query(Intent.CATEGORY_LEANBACK_LAUNCHER).forEach { found.putIfAbsent(it.activityInfo.packageName, it to true) }
            query(Intent.CATEGORY_LAUNCHER).forEach { found.putIfAbsent(it.activityInfo.packageName, it to false) }
            found.remove(appContext.packageName)
            cache.keys.retainAll(found.keys)
            disk.open(Locale.getDefault().toLanguageTag())
            hits.set(0)
            // Плитки собираются в три потока: чтение с диска и из чужих APK хорошо делится между ядрами.
            val items = found.entries.toList()
            val parts = items.chunked(((items.size + WORKERS - 1) / WORKERS).coerceAtLeast(1))
            val entries = coroutineScope {
                parts.map { part -> async { part.map { entry(it.key, it.value.first, it.value.second) } } }
                    .awaitAll()
                    .flatten()
            }
            disk.prune(HashSet(found.keys))
            val collator = Collator.getInstance(Locale.getDefault())
            entries.sortedWith(Comparator { a, b -> collator.compare(a.label, b.label) })
        }
    }

    @Suppress("DEPRECATION")
    private fun query(category: String): List<ResolveInfo> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)

    @Suppress("DEPRECATION")
    private fun entry(pkg: String, info: ResolveInfo, tv: Boolean): AppEntry {
        val activity = info.activityInfo
        val app = activity.applicationInfo
        val packageInfo = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
        val stamp = packageInfo?.lastUpdateTime ?: 0L
        val visual = cache[pkg]?.takeIf { it.stamp == stamp } ?: disk.read(pkg, stamp)?.also {
            cache[pkg] = it
            hits.incrementAndGet()
        } ?: run {
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            val bannerDrawable = if (tv) runCatching { activity.loadBanner(pm) ?: app.loadBanner(pm) }.getOrNull() else null
            val banner = bannerDrawable?.render(BANNER_W, BANNER_H)
            val icon = if (banner == null) runCatching { activity.loadIcon(pm) }.getOrNull()?.render(ICON_PX, ICON_PX) else null
            val tone = icon?.let { runCatching { iconTone(it.asAndroidBitmap()) }.getOrDefault(0) } ?: 0
            Visual(stamp, label, banner, icon, tone).also {
                cache[pkg] = it
                disk.write(pkg, it)
            }
        }
        return AppEntry(
            pkg = pkg,
            label = visual.label,
            banner = visual.banner,
            icon = visual.icon,
            isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            installedAt = packageInfo?.firstInstallTime ?: 0L,
            tone = visual.tone,
        )
    }

    private fun Drawable.render(w: Int, h: Int): ImageBitmap? =
        // prepareToDraw: текстура уходит в GPU заранее, а не в кадре, где плитка впервые въехала в экран.
        runCatching { toBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.prepareToDraw() }.asImageBitmap() }.getOrNull()

    private companion object {
        const val BANNER_W = 320
        const val BANNER_H = 180
        const val ICON_PX = 128
        const val WORKERS = 3
    }
}

/** Избранное: порядок пакетов в SharedPreferences. Без DataStore, чтобы не тащить зависимость. */
class Favorites(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("polka", Context.MODE_PRIVATE)

    fun read(): List<String> =
        prefs.getString(KEY, null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

    fun write(list: List<String>) {
        prefs.edit().putString(KEY, list.joinToString("\n")).apply()
    }

    fun clear() = write(emptyList())

    /** Первый запуск: кладём в избранное то, что почти точно нужно. Возвращает null, если уже сеяли. */
    fun seedOnce(installed: Set<String>): List<String>? {
        if (prefs.getBoolean(SEEDED, false)) return null
        val seed = SEED.filter { it in installed }.take(5)
        prefs.edit().putBoolean(SEEDED, true).putString(KEY, seed.joinToString("\n")).apply()
        return seed
    }

    private companion object {
        const val KEY = "favorites"
        const val SEEDED = "seeded"
        val SEED = listOf(
            "com.teamsmart.videomanager.tv",
            "com.liskovsoft.smarttubetv.beta",
            "com.google.android.youtube.tv",
        )
    }
}
