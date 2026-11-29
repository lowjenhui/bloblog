package app.bloblog

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.TypedValue

enum class AppTheme(val style: Int) {
    COLOURFUL(R.style.Theme_Bloblog_Colourful),
    CALM(R.style.Theme_Bloblog_Calm),
    DARK(R.style.Theme_Bloblog_Dark),
}

object ThemePrefs {
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun named(c: Context, key: String) = AppTheme.values().firstOrNull { it.name == prefs(c).getString(key, null) } ?: AppTheme.COLOURFUL
    fun matchPhone(c: Context) = prefs(c).getBoolean("match_phone", false)
    fun setMatchPhone(c: Context, on: Boolean) = prefs(c).edit().putBoolean("match_phone", on).apply()
    fun lightTheme(c: Context) = named(c, "light_theme").takeIf { it != AppTheme.DARK } ?: AppTheme.COLOURFUL
    fun setLightTheme(c: Context, t: AppTheme) = prefs(c).edit().putString("light_theme", t.name).apply()
    /** The theme to show now: with Match phone on, Dark when the phone is in night mode, else the chosen light theme. */
    fun get(context: Context): AppTheme {
        if (!matchPhone(context)) return named(context, "theme")
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return if (night) AppTheme.DARK else lightTheme(context)
    }
    /** Picks a fixed theme, which turns Match phone off. */
    fun set(context: Context, theme: AppTheme) = prefs(context).edit().putString("theme", theme.name).putBoolean("match_phone", false).apply()
}

/** Call before super.onCreate. On Android 13+ it also tells the system which theme to start with next time, so Dark has no white flash. */
fun Activity.applyAppTheme() {
    val style = ThemePrefs.get(this).style
    setTheme(style)
    // Match phone: a style that resolves by night qualifier, so the starting window follows the phone even if it changed while the app was closed.
    if (Build.VERSION.SDK_INT >= 33) splashScreen.setSplashScreenTheme(if (ThemePrefs.matchPhone(this)) R.style.Theme_Bloblog_Starting else style)
}

fun Context.token(attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}
