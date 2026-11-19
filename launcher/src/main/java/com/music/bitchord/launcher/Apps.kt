package com.music.bitchord.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.Drawable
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
    val launch: Intent,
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
    val banner = (loadBanner(pm) ?: applicationInfo.loadBanner(pm))?.render(BANNER_W, BANNER_H)
    val icon = loadIcon(pm).render(ICON_PX, ICON_PX)
    return TvApp(
        packageName = packageName,
        label = loadLabel(pm).toString(),
        banner = banner?.asImageBitmap(),
        icon = icon.asImageBitmap(),
        tint = Palette.from(banner ?: icon).generate().let { p ->
            Color(p.getVibrantColor(p.getDominantColor(0xFF3A3A44.toInt())))
        },
        launch = Intent(Intent.ACTION_MAIN)
            .addCategory(if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
            .setClassName(packageName, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
    )
}

/** At the drawable's own size where it has one, so a banner is never scaled up twice. */
private fun Drawable.render(fallbackW: Int, fallbackH: Int) =
    toBitmap(
        width = intrinsicWidth.takeIf { it > 0 } ?: fallbackW,
        height = intrinsicHeight.takeIf { it > 0 } ?: fallbackH,
    )

private const val BANNER_W = 320
private const val BANNER_H = 180
private const val ICON_PX = 192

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
