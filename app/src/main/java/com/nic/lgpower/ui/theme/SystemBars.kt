package com.nic.lgpower.ui.theme

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Android 15 draws every app edge to edge, so the status bar sits on top of whatever is at
 * the top of the layout (the gear and status dot on the remote). Padding the root by the
 * system-bar insets keeps the layout clear of the bars on every version, and painting the
 * root in the theme background keeps the bar areas the right colour.
 */
object SystemBars {
    private val basePaddings = java.util.WeakHashMap<View, IntArray>()

    fun applyTo(activity: Activity, root: View, background: Int, includeIme: Boolean = false) {
        // Below 35 the decor still keeps content clear of the bars itself; padding again
        // there would reserve the status bar height twice.
        if (Build.VERSION.SDK_INT < 35) return
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        root.setBackgroundColor(background)
        val base = basePaddings.getOrPut(root) {
            intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val imeBottom = if (includeIme) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            v.setPadding(
                base[0] + bars.left,
                base[1] + bars.top,
                base[2] + bars.right,
                base[3] + maxOf(bars.bottom, imeBottom),
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** Colors the status & navigation bars and sets light/dark bar icons for [theme]. */
    @Suppress("DEPRECATION")
    fun styleWindow(activity: Activity, theme: ThemeConfig) {
        val w = activity.window
        if (Build.VERSION.SDK_INT < 35) {
            w.statusBarColor = theme.windowBg
            // API 26 lacks LIGHT_NAVIGATION_BAR, so keep the nav bar dark on light themes to keep icons visible
            w.navigationBarColor = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1 && theme.statusBarLightIcons) {
                0xFF1A1A1A.toInt()
            } else {
                theme.windowBg
            }
        }
        val controller = WindowCompat.getInsetsController(w, w.decorView)
        controller.isAppearanceLightStatusBars = theme.statusBarLightIcons
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            controller.isAppearanceLightNavigationBars = theme.statusBarLightIcons
        }
    }
}
