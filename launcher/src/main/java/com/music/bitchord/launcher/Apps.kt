package com.music.bitchord.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.math.abs
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette

/** One app the TV can launch, with what the home screen draws for it. */
class TvApp(
    val packageName: String,
    val label: String,
    /** The app's 16:9 TV banner; null when it ships only an icon. */
    val banner: ImageBitmap?,
    val icon: ImageBitmap,
    /** Picked from the banner (or icon) to tint the canvas while this app has focus. */
    val tint: Color,
    /** What a tile without a banner stands on. */
    val plate: Plate,
    val launch: Intent,
)

/** The tile for an app with no banner: a gradient, and its icon on it — or a glyph, where the icon is no good. */
class Plate(val top: Color, val bottom: Color, val glyph: ImageVector? = null)

/**
 * Apps whose own artwork lets them down on a 10-foot screen. Fire OS's
 * "Amazon Settings" ships with Android's placeholder robot; the Appstore's
 * square icon wants Amazon's orange behind it.
 */
private val PLATES = mapOf(
    "com.amazon.whasettings" to Plate(Color(0xFF4A5B78), Color(0xFF1E2636), Icons.Rounded.Settings),
    "com.amazon.venezia" to Plate(Color(0xFFFFB13B), Color(0xFFE47911)),
)

/** The TV's launchable apps, read from the package manager. Slow: call it off the main thread. */
fun loadApps(context: Context): List<TvApp> {
    val pm = context.packageManager
    val tv = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
        .map { it.activityInfo }
    // A few system apps a TV needs but that only register as phone apps — Fire
    // OS's Appstore is the one that matters. Only these: the phone-app list on
    // a Fire TV is mostly Amazon's placeholder "dummy" apps.
    val phoneOnly = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo }
        .filter { it.packageName in PHONE_ONLY_SYSTEM_APPS }
    return (tv + phoneOnly)
        .filter { it.packageName != context.packageName }
        .distinctBy { it.packageName }
        .map { info -> info.toTvApp(context, leanback = info in tv) }
        .sortedBy { it.label.lowercase() }
}

private val PHONE_ONLY_SYSTEM_APPS = setOf("com.amazon.venezia")

private fun ActivityInfo.toTvApp(context: Context, leanback: Boolean): TvApp {
    val pm = context.packageManager
    val banner = (loadBanner(pm) ?: applicationInfo.loadBanner(pm))?.toBitmap(BANNER_W, BANNER_H)?.zoomToContent()
    // Drawn at a fixed size, not the icon's own: an adaptive icon reports a small
    // intrinsic size and comes out soft on a tile.
    val icon = loadIcon(pm).toBitmap(ICON_PX, ICON_PX)
    val palette = Palette.from(banner ?: icon).generate()
    val vibrant = palette.getVibrantColor(palette.getDominantColor(0xFF3A3A44.toInt()))
    return TvApp(
        packageName = packageName,
        label = loadLabel(pm).toString(),
        banner = banner?.asImageBitmap(),
        icon = icon.asImageBitmap(),
        tint = Color(vibrant),
        plate = PLATES[packageName] ?: Plate(
            top = Color(palette.getLightVibrantColor(vibrant)),
            bottom = Color(palette.getDarkVibrantColor(palette.getDarkMutedColor(0xFF2A2A30.toInt()))),
        ),
        launch = Intent(Intent.ACTION_MAIN)
            .addCategory(if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
            .setClassName(packageName, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
    )
}


/**
 * A banner that is mostly empty background around a small logo — iPlayer's
 * and Channel 4's are — redrawn with the logo enlarged to fill the tile the
 * way other apps' banners do. Banners that already fill their space come back
 * as they are.
 */
private fun Bitmap.zoomToContent(): Bitmap {
    val background = getPixel(1, 1)
    fun differs(c: Int): Boolean {
        val d = abs(AndroidColor.red(c) - AndroidColor.red(background)) +
            abs(AndroidColor.green(c) - AndroidColor.green(background)) +
            abs(AndroidColor.blue(c) - AndroidColor.blue(background))
        return d > 60 && AndroidColor.alpha(c) > 40
    }
    var minX = width; var minY = height; var maxX = -1; var maxY = -1
    for (y in 0 until height step 2) for (x in 0 until width step 2) {
        if (differs(getPixel(x, y))) {
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
    }
    if (maxX < 0) return this
    val contentW = (maxX - minX + 2).toFloat()
    val contentH = (maxY - minY + 2).toFloat()
    // Already a full banner: leave it.
    if (contentW > width * 0.5f || contentH > height * 0.55f) return this
    val scale = minOf(width * 0.62f / contentW, height * 0.5f / contentH)
    val outW = contentW * scale
    val outH = contentH * scale
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(out).apply {
        drawColor(background)
        val left = (width - outW) / 2
        val top = (height - outH) / 2
        drawBitmap(
            this@zoomToContent,
            Rect(minX, minY, (minX + contentW).toInt().coerceAtMost(width), (minY + contentH).toInt().coerceAtMost(height)),
            RectF(left, top, left + outW, top + outH),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
    }
    return out
}

// Twice a tile's on-screen size, so an enlarged logo is still sharp.
private const val BANNER_W = 640
private const val BANNER_H = 360
private const val ICON_PX = 256

/**
 * The Favourites shelf, in the order it is shown, kept as package names. Until
 * someone edits it, it is whichever of the household's usual apps are installed.
 */
class Favourites(context: Context) {
    private val prefs = context.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun read(installed: List<TvApp>): List<String> {
        val have = installed.map { it.packageName }.toSet()
        val saved = prefs.getString(KEY, null)
            ?.split(',')
            ?.filter { it.isNotBlank() }
            ?: DEFAULTS
        return saved.filter { it in have }
    }

    fun write(packages: List<String>) = prefs.edit { putString(KEY, packages.joinToString(",")) }

    /** Where the hero's picks come from, once someone has chosen in the menu. */
    fun heroSource(): HeroSource? =
        prefs.getString(HERO_KEY, null)?.let { saved -> HeroSource.entries.firstOrNull { it.name == saved } }

    fun setHeroSource(source: HeroSource) = prefs.edit { putString(HERO_KEY, source.name) }

    private companion object {
        const val KEY = "favourites"
        const val HERO_KEY = "heroSource"
        val DEFAULTS = listOf(
            "com.plexapp.android",
            "org.jellyfin.androidtv",
            "com.music.bitchord.tv",
            "com.google.android.youtube.tv",
            // Fire TV's own builds of the same apps.
            "com.amazon.firetv.youtube",
            "com.netflix.ninja",
            "bbc.iplayer.android",
            "uk.co.bbc.iplayer",
            "com.amazon.avod",
            "com.disney.disneyplus",
            "com.amazon.amazonvideo.livingroom",
            "com.apple.atve.androidtv.appletv",
            "com.spotify.tv.android",
        )
    }
}
