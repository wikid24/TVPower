package com.nic.lgpower

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Walkthrough that dims the whole screen except the control being explained, with a
 * card next to it. Runs on top of the activity's window so nothing underneath moves.
 * The remote's tour hands over to a second leg inside Settings.
 */
object Tour {
    const val PREF_MAIN = "tour_pending"
    const val PREF_SETTINGS = "tour_settings_pending"

    enum class DeviceKind { LG_TV, SAMSUNG_TV, ANDROID_TV, SHIELD, WIFI_PC, BLUETOOTH_PC, SMART_HOME }

    /** [parentOf] highlights the target's parent row instead of the view itself. */
    data class Step(val targetIds: List<Int>, val title: String, val body: String, val parentOf: Boolean = false) {
        constructor(targetId: Int, title: String, body: String, parentOf: Boolean = false) :
            this(listOf(targetId), title, body, parentOf)
    }

    // Ordered top to bottom on each screen so the ring only ever travels one way
    fun mainSteps(padInsteadOfDpad: Boolean, kind: DeviceKind = DeviceKind.LG_TV): List<Step> = when (kind) {
        DeviceKind.LG_TV -> listOf(
            Step(R.id.tv_main_title, "Your devices",
                "The active LG TV. Tap it to switch to another saved TV, Shield, or PC, or to add one."),
            Step(R.id.btn_app_settings, "Settings",
                "Shortcuts, volume & brightness toggles, themes, and the rest live behind the gear. The tour ends in there."),
            Step(R.id.shortcuts_row, "App shortcuts",
                "Launch apps on the TV in one tap. Pick up to eight in Settings."),
            Step(listOf(R.id.btn_power, R.id.status_dot), "Power",
                "Turns the TV on from standby over the network, or with the phone's IR blaster if it has one. The dot shows whether the TV is on."),
            if (padInsteadOfDpad)
                Step(R.id.btn_dpad, "D-pad",
                    "The touchpad stands in for the d-pad here. Tap this button anytime to toggle between the arrows and the touchpad.")
            else
                Step(R.id.btn_touchpad, "Touchpad",
                    "Tap to toggle the in-place touchpad right inside the d-pad slot for the TV's cursor. Tap D-pad anytime to switch back."),
            Step(R.id.btn_keyboard, "Keyboard",
                "Type on the phone, send to the TV. Works in the TV's search and browser; YouTube and Netflix only accept their own on-screen keyboard."),
            Step(R.id.volume_pill, "Volume",
                "Tap the ends to step, or drag anywhere on the pill to slide. You can hide this or turn off swipe in Settings."),
            Step(R.id.brightness_pill, "Brightness / Channel",
                "Adjusts backlight brightness (or switches channels if toggled in Settings). Can also be hidden in Settings."),
            Step(R.id.btn_media, "Media keys",
                "Rewind, play, pause and forward slide in at the bottom. Colors next to the numpad does the same for the colour keys."),
            Step(R.id.btn_numpad, "Numpad and more keys",
                "Channel numbers, Guide, Info, subtitles and an OK key. Next opens Settings."),
        )

        DeviceKind.SAMSUNG_TV -> listOf(
            Step(R.id.tv_main_title, "Your devices",
                "The active Samsung Smart TV. Tap it to switch between your saved TVs, Shield, or PCs, or to add another."),
            Step(R.id.btn_app_settings, "Settings",
                "Pick Samsung TV app shortcuts, toggle volume buttons, choose themes, and check for updates behind the gear."),
            Step(R.id.shortcuts_row, "App shortcuts",
                "Launch apps on your Samsung TV in one tap. Pick up to eight in Settings."),
            Step(listOf(R.id.btn_power, R.id.status_dot), "Power & Frame TV hold",
                "Tap to wake via Wake-on-LAN or toggle standby. Long-press to fully power off Samsung Frame TVs (or use the IR blaster)."),
            Step(R.id.btn_keyboard, "Keyboard",
                "Type on your phone and send text directly to search fields on your Samsung TV."),
            Step(R.id.volume_pill, "Volume",
                "Tap the ends to step volume up or down, or drag anywhere on the pill to slide."),
            Step(R.id.brightness_pill, "Channels",
                "Tap or hold the top and bottom of the right pill to flip through channels."),
            Step(R.id.btn_picture, "Ambient / Art Mode",
                "Toggles Samsung Ambient Mode (or Art Mode on The Frame). Next to it are Numpad, Color keys, and TV Guide."),
            Step(R.id.btn_media, "Media keys",
                "Rewind, play, pause, and fast-forward slide in at the bottom. Next opens Settings."),
        )

        DeviceKind.ANDROID_TV -> listOf(
            Step(R.id.tv_main_title, "Your devices",
                "The active Android TV / Google TV device. Tap it to switch between your saved TVs, streaming boxes, or PCs, or to add another."),
            Step(R.id.btn_app_settings, "Settings",
                "Pick Android TV app shortcuts, toggle volume buttons, choose themes, and check for updates behind the gear."),
            Step(R.id.shortcuts_row, "App shortcuts",
                "Launch popular streaming apps on your Android TV or Google TV in one tap. Pick up to eight in Settings."),
            Step(listOf(R.id.btn_power, R.id.status_dot), "Power",
                "Wakes or puts your Android TV / Google TV device to sleep over Wi-Fi. The dot shows the connection status."),
            Step(R.id.btn_keyboard, "Keyboard",
                "Type directly into search fields on your Android TV or Google TV."),
            Step(R.id.volume_pill, "Volume",
                "Tap the ends to step volume up or down, or drag anywhere on the pill to slide."),
            Step(R.id.brightness_pill, "Channels",
                "Tap or hold the right pill to switch live TV channels on supported TVs and apps."),
            Step(R.id.media_buttons_row, "Playback controls",
                "Rewind, Play/Pause, and Fast-Forward are always one tap away. Next opens Settings."),
        )

        DeviceKind.SHIELD -> listOf(
            Step(R.id.tv_main_title, "Your devices",
                "The active NVIDIA Shield. Tap it to switch between your Shield, LG TV, or PCs, or to add a new device."),
            Step(R.id.btn_app_settings, "Settings",
                "Pick Shield app shortcuts, toggle volume buttons, choose themes, and check for updates behind the gear."),
            Step(R.id.shortcuts_row, "Shield app shortcuts",
                "Launch apps installed on your NVIDIA Shield in one tap. Pick up to eight in Settings."),
            Step(listOf(R.id.btn_power, R.id.status_dot), "Power",
                "Wakes or puts your NVIDIA Shield to sleep over Wi-Fi. The dot shows the connection status."),
            if (padInsteadOfDpad)
                Step(R.id.btn_dpad, "D-pad",
                    "The touchpad stands in for the d-pad here. Tap this button anytime to toggle between the arrows and the touchpad.")
            else
                Step(R.id.btn_touchpad, "Touchpad & mouse cursor",
                    "Tap to swap the d-pad for an in-place touchpad with Left/Right mouse buttons to drive the Shield's on-screen cursor. Tap D-pad to switch back."),
            Step(R.id.btn_keyboard, "Keyboard",
                "Type on your phone and send text straight to search bars and text fields on your NVIDIA Shield."),
            Step(R.id.volume_pill, "Volume",
                "Tap the ends to step, or drag along the pill. Hardware volume keys work too, and you can hide this pill in Settings."),
            Step(R.id.media_buttons_row, "Playback controls",
                "Rewind, Play/Pause, and Fast-Forward are always one tap away. Next opens Settings."),
        )

        DeviceKind.WIFI_PC, DeviceKind.BLUETOOTH_PC -> {
            val transportNote = if (kind == DeviceKind.WIFI_PC) {
                "Connected over Wi-Fi via TV Power PC Server for sub-millisecond cursor latency, display presets, and Wake-on-LAN."
            } else {
                "Connected directly over Bluetooth HID — no PC companion software required."
            }
            listOf(
                Step(R.id.tv_main_title, if (kind == DeviceKind.WIFI_PC) "Wi-Fi PC remote" else "Bluetooth PC remote",
                    "Tap the title to switch between your PC, LG TV, or NVIDIA Shield, or to add another device. $transportNote"),
                Step(R.id.btn_app_settings, "Settings",
                    "Organize PC shortcuts, adjust button size, toggle per-device controls, and pick themes."),
                Step(R.id.pc_shortcuts_wrap, "Top Bar & More",
                    "Your Top Bar shortcuts stay one tap away. Tap More ▾ for Media, Miscellaneous, Display, Power, and custom categories — or tap ≡ Organize inside More to drag shortcuts between categories. Long-press any shortcut for quick actions."),
                Step(R.id.pc_touchpad_surface, "Multi-touch trackpad",
                    "1-finger drag moves the cursor, 1-finger tap left-clicks, 2-finger tap right-clicks, 2-finger drag scrolls, pinch zooms, long-press & drag moves windows, and your phone's volume buttons control PC volume."),
                Step(R.id.pc_keyboard_panel, "Keyboard & special keys",
                    "Tap the text box to type or swipe with your Android keyboard while keeping the trackpad active above it — or tap Ctrl/Shift/Alt/Win, arrows, and the Fn drawer anytime. Next opens Settings."),
            )
        }

        DeviceKind.SMART_HOME -> listOf(
            Step(R.id.tv_main_title, "Smart Lights",
                "Tap the title to switch between your Lights, TVs, Shield, or PCs, or long-press any device pill to hide it from the top bar."),
            Step(R.id.lights_quick_bar, "Instant All On / Off",
                "Turn every light on or off together in one tap, or refresh live bulb states."),
            Step(R.id.lights_groups_section, "Drag-and-drop light groups",
                "Tap + Group to create a group instantly, then drag ≡ from any light into it (or drag a chip out to remove it). Each group exposes brightness, color temperature, and editable presets — long-press any preset to customize it or tap + to save your own."),
            Step(R.id.lights_devices_section, "Collapsible individual lights",
                "Tap LIGHTS ▾ to collapse or expand individual bulbs once they are in groups. Tap a light to toggle it, drag ≡ to add to a group, or tap the sliders icon to rename inline and adjust color/warmth. Next opens Settings."),
        )
    }

    fun settingsSteps(kind: DeviceKind = DeviceKind.LG_TV): List<Step> = listOf(
        Step(R.id.group_connection, "Saved devices",
            "Every TV, Shield, PC, and Lights profile you have saved. Drag ≡ to reorder, or tap the eye icon to show/hide a device on the top pill bar."),
        when (kind) {
            DeviceKind.SMART_HOME ->
                Step(R.id.group_smart_home, "Smart Lights & Groups",
                    "Scan for Yeelight Wi-Fi bulbs on your network, add a light by IP, or create room groups for 1-tap switching.")
            DeviceKind.WIFI_PC, DeviceKind.BLUETOOTH_PC ->
                Step(R.id.group_shortcuts, "PC shortcuts",
                    "Tap Organize Shortcuts to drag shortcuts between the Top Bar and More menu, add shortcuts or custom categories, or change button size.")
            DeviceKind.SHIELD ->
                Step(R.id.group_shortcuts, "Shield app shortcuts",
                    "Load installed apps from your NVIDIA Shield and tap up to eight to pin them. Long-press and drag to reorder.")
            DeviceKind.ANDROID_TV ->
                Step(R.id.group_shortcuts, "Android TV app shortcuts",
                    "Browse popular Android TV & Google TV apps or add custom deep-link shortcuts, then tap up to eight to pin them.")
            DeviceKind.SAMSUNG_TV ->
                Step(R.id.group_shortcuts, "Samsung app shortcuts",
                    "Load apps from your Samsung TV and tap up to eight to pin them. Long-press and drag to reorder.")
            DeviceKind.LG_TV ->
                Step(R.id.group_shortcuts, "Pick your shortcuts",
                    "Load the app list from the TV, then tap apps to add them, up to eight. Tap a numbered one to remove it, long-press and drag to reorder.")
        },
        Step(R.id.group_appearance, "Themes",
            "Pick a global or per-device theme and accent color, or create your own custom theme."),
    )
}

fun Activity.showSpotlightTour(steps: List<Tour.Step>, lastLabel: String = "Done", onDone: (() -> Unit)? = null) {
    val decor = window.decorView as ViewGroup
    val view = SpotlightView(this, steps, lastLabel) { v, completed ->
        decor.removeView(v)
        if (completed) onDone?.invoke()
    }
    decor.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    view.requestFocus()
}

private class SpotlightView(
    context: Context,
    private val steps: List<Tour.Step>,
    private val lastLabel: String,
    private val onFinished: (SpotlightView, Boolean) -> Unit
) : FrameLayout(context) {

    private val theme = ThemeManager.getActiveTheme(context)
    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val scrimPaint = Paint().apply { color = 0xC4000000.toInt() }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = 0x66FFFFFF
    }
    private var holes: List<RectF> = emptyList()
    private var index = -1
    private var animator: ValueAnimator? = null

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(14))
        background = GradientDrawable().apply { cornerRadius = 16 * d; setColor(theme.surfaceBg) }
        elevation = 8 * d
        isClickable = true
    }
    private val title = TextView(context).apply {
        textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(theme.primaryText)
    }
    private val body = TextView(context).apply {
        textSize = 13f; setTextColor(theme.secondaryText); setPadding(0, dp(6), 0, dp(14))
    }
    private val dots = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val dotViews = steps.map {
        View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(5) }
            dots.addView(this)
        }
    }
    private fun ghostButton(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label; textSize = 13f; setTextColor(theme.secondaryText)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        setOnClickListener { onClick() }
    }
    private val back = ghostButton("Back") { go(index - 1) }
    private val skip = ghostButton("Skip") { finish(completed = false) }
    private val next = TextView(context).apply {
        textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(theme.btnAccentText)
        background = GradientDrawable().apply { cornerRadius = 99 * d; setColor(theme.btnAccentBg) }
        setPadding(dp(18), dp(8), dp(18), dp(8))
        setOnClickListener { go(index + 1) }
    }

    init {
        setWillNotDraw(false)
        // CLEAR only punches through on a layer, otherwise it erases the window itself
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isFocusableInTouchMode = true
        card.addView(title)
        card.addView(body)
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(dots, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(back)
            addView(skip)
            addView(next, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        }
        card.addView(footer)
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(20); rightMargin = dp(20)
        })
        alpha = 0f
        animate().alpha(1f).setDuration(220).start()
        post { go(0) }
    }

    private fun targetViews(step: Tour.Step): List<View> = step.targetIds.mapNotNull { id ->
        val v = (context as Activity).findViewById<View>(id) ?: return@mapNotNull null
        val t = if (step.parentOf) (v.parent as? View ?: v) else v
        t.takeIf { it.isShown && it.width > 0 && it.height > 0 }
    }

    private fun rectOf(target: View): RectF {
        val loc = IntArray(2); target.getLocationInWindow(loc)
        val mine = IntArray(2); getLocationInWindow(mine)
        val pad = 8 * d
        val r = RectF(
            loc[0] - mine[0] - pad, loc[1] - mine[1] - pad,
            loc[0] - mine[0] + target.width + pad, loc[1] - mine[1] + target.height + pad
        )
        // Tiny targets (the status dot) still need a hole a finger can find
        val min = 40 * d
        if (r.width() < min) r.inset((r.width() - min) / 2, 0f)
        if (r.height() < min) r.inset(0f, (r.height() - min) / 2)
        return r
    }

    private fun go(to: Int) {
        if (to < 0) return
        if (to >= steps.size) { finish(completed = true); return }
        val targets = targetViews(steps[to])
        if (targets.isEmpty()) { go(if (to > index) to + 1 else to - 1); return }
        // A target further down a scrolling screen has to be brought on screen first;
        // the scroll is immediate, the layout catches up on the next frame
        val bounds = Rect(0, 0, width, height)
        val offScreen = targets.any { t ->
            val loc = IntArray(2); t.getLocationInWindow(loc)
            loc[1] < dp(80) || loc[1] + t.height > height - dp(80)
        }
        if (offScreen) {
            targets.first().requestRectangleOnScreen(Rect(0, -dp(120), targets.first().width, targets.first().height + dp(220)), true)
            postDelayed({ show(to, targets) }, 60)
        } else show(to, targets)
    }

    private fun show(to: Int, targets: List<View>) {
        index = to
        val step = steps[index]
        title.text = step.title
        body.text = step.body
        next.text = if (index == steps.lastIndex) lastLabel else "Next"
        back.visibility = if (index == 0) View.GONE else View.VISIBLE
        skip.visibility = if (index == steps.lastIndex) View.GONE else View.VISIBLE
        dotViews.forEachIndexed { i, v ->
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (i == index) theme.btnAccentBg else theme.divider)
            }
        }
        val rects = targets.map { rectOf(it) }
        val union = RectF(rects.first()).also { u -> rects.forEach { u.union(it) } }
        placeCard(union)

        animator?.cancel()
        val from = holes
        if (from.isEmpty()) { holes = rects; invalidate(); return }
        // Every hole glides from the nearest previous one, so a single ring appears to travel
        val starts = rects.map { r -> from.minByOrNull { f -> (f.centerX() - r.centerX()) * (f.centerX() - r.centerX()) + (f.centerY() - r.centerY()) * (f.centerY() - r.centerY()) } ?: r }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                holes = rects.mapIndexed { i, r ->
                    val s = starts[i]
                    RectF(s.left + (r.left - s.left) * t, s.top + (r.top - s.top) * t,
                          s.right + (r.right - s.right) * t, s.bottom + (r.bottom - s.bottom) * t)
                }
                invalidate()
            }
            start()
        }
    }

    // Card goes under the highlighted control when that sits in the top half, above it otherwise
    private fun placeCard(rect: RectF) {
        card.measure(
            MeasureSpec.makeMeasureSpec(width - dp(40), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST)
        )
        val lp = card.layoutParams as LayoutParams
        val gap = dp(16)
        lp.gravity = Gravity.TOP
        val maxTop = (height - card.measuredHeight - dp(16)).coerceAtLeast(dp(8))
        val preferredTop = if (rect.centerY() < height / 2f) {
            (rect.bottom + gap).toInt()
        } else {
            (rect.top - gap - card.measuredHeight).toInt()
        }
        lp.topMargin = preferredTop.coerceIn(dp(8), maxTop)
        card.layoutParams = lp
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        val r = 18 * d
        holes.forEach { h ->
            canvas.drawRoundRect(h, r, r, clearPaint)
            canvas.drawRoundRect(h, r, r, ringPaint)
        }
    }

    // The dimmed area advances; the highlighted control is shown, not usable, so a tap
    // on it just nudges the ring instead of jumping ahead
    private var downInHole = false
    private fun inHole(x: Float, y: Float) = holes.any { it.contains(x, y) }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> downInHole = inHole(event.x, event.y)
            MotionEvent.ACTION_UP -> if (downInHole || inHole(event.x, event.y)) pulse() else go(index + 1)
        }
        return true
    }

    private fun pulse() {
        ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 260
            addUpdateListener { a ->
                ringPaint.strokeWidth = (1.5f + 2.5f * (a.animatedValue as Float)) * d
                ringPaint.alpha = (0x66 + (0x99 * (a.animatedValue as Float)).toInt()).coerceAtMost(255)
                invalidate()
            }
            start()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { finish(completed = false); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun finish(completed: Boolean) {
        animator?.cancel()
        animate().alpha(0f).setDuration(180).withEndAction { onFinished(this, completed) }.start()
    }
}
