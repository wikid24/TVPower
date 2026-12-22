package com.nic.lgpower.ui.smarthome

import com.nic.lgpower.devices.smarthome.*

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout

/**
 * Fast, 1-tap Smart Home / Lights UI panel and reusable setup/control/preset dialogs.
 *
 * Built strictly against [SmartDevice], [SmartGroup], [SmartScene], and [SmartDriverRegistry]
 * so future drivers (WiZ, WLED, Govee, Hue, Shelly, Home Assistant) and device kinds
 * (switches, plugs, blinds) render seamlessly without UI rewrites.
 */
object SmartHomeUi {

    // Subtle muted OLED-friendly indicator tints (never blinding white or loud yellow)
    internal val SOFT_BULB_WARM = 0xFFCFA968.toInt()
    internal val SOFT_TEMP_TRACK = 0xFFC8A978.toInt()
    internal val REMOVE_RED = 0xFFE05555.toInt()
    internal val IPV4_REGEX = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")

    internal fun mutedTrackColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.72f)
        else theme.switchTrackOn
    }

    internal fun mutedThumbColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.85f)
        else ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.62f)
    }

    internal fun mutedTempTrackColor(theme: ThemeConfig): Int =
        ColorUtil.mix(theme.surfaceBg, SOFT_TEMP_TRACK, 0.60f)

    internal fun mutedActionColor(activity: Activity, theme: ThemeConfig): Int =
        ThemeManager.getActiveAccentColor(activity)
            ?: ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.45f)

    internal fun stylePowerButton(btn: ImageButton, isOn: Boolean, activity: Activity, theme: ThemeConfig, d: Float) {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        btn.setImageResource(R.drawable.ic_power)
        btn.contentDescription = btn.context.getString(if (isOn) R.string.lights_turn_off_desc else R.string.lights_turn_on_desc)
        if (isOn) {
            val bg = if (devAccent != null) {
                ColorUtil.mix(theme.surfaceBg, devAccent, 0.30f)
            } else {
                ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.16f)
            }
            val border = if (devAccent != null) {
                ColorUtil.mix(theme.surfaceBg, devAccent, 0.62f)
            } else {
                theme.btnGhostBorderPressed
            }
            val iconTint = if (devAccent != null) {
                ColorUtil.mix(devAccent, theme.primaryText, 0.25f)
            } else {
                ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.78f)
            }
            btn.imageTintList = ColorStateList.valueOf(iconTint)
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bg)
                setStroke((1f * d).toInt(), border)
            }
        } else {
            btn.imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtil.withAlpha(theme.secondaryText, 0x12))
                setStroke((1f * d).toInt(), theme.divider)
            }
        }
    }

    internal fun attachLeadingIcon(tv: TextView, @androidx.annotation.DrawableRes iconRes: Int, sizePx: Int, tint: Int, padPx: Int) {
        val drawable = androidx.core.content.ContextCompat.getDrawable(tv.context, iconRes)?.mutate() ?: return
        drawable.setBounds(0, 0, sizePx, sizePx)
        androidx.core.graphics.drawable.DrawableCompat.setTint(drawable, tint)
        tv.setCompoundDrawablesRelative(drawable, null, null, null)
        tv.compoundDrawablePadding = padPx
    }

    /** Local drag state passed through Android's drag-and-drop framework. */
    private data class DragPayload(
        val deviceId: String,
        val deviceName: String,
        val sourceGroupId: String?, // null when dragged from the main Lights list
        val sourceGroupName: String?,
    )

    /**
     * Manages the live Lights screen inside [root] (`lights_remote_body`).
     * Rebuilds cards only when the device/group/preset structure changes, and patches live
     * power/brightness/color-temp visuals in place so dragging sliders never jitters.
     */
    class Panel(
        private val activity: Activity,
        private val root: LinearLayout,
        private val prefs: SharedPreferences,
        private val profileId: String,
        private val controller: SmartHomeController,
        private val onStatusChange: (onlineCount: Int, totalCount: Int) -> Unit,
    ) {
        private val d = activity.resources.displayMetrics.density
        private fun dp(v: Float) = (v * d).toInt()
        private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop

        private var lastStructureSig: String = ""
        private var activeDragKey: String? = null

        private data class GroupCardRefs(
            val group: SmartGroup,
            val card: LinearLayout,
            val dot: View,
            val status: TextView,
            val powerBtn: ImageButton,
            val brightBar: SeekBar?,
            val brightLabel: TextView?,
            val tempBar: SeekBar?,
            val tempLabel: TextView?,
            val minCt: Int,
            val maxCt: Int,
            val memberDots: Map<String, View>,
        )

        private data class DeviceCardRefs(
            val device: SmartDevice,
            val card: LinearLayout,
            val iconBg: ImageView,
            val status: TextView,
            val powerBtn: ImageButton,
            val brightBar: SeekBar?,
            val brightLabel: TextView?,
        )

        private val groupCards = ArrayList<GroupCardRefs>()
        private val deviceCards = ArrayList<DeviceCardRefs>()
        private var allOnBtn: TextView? = null
        private var allOffBtn: TextView? = null

        fun render(forceRebuild: Boolean = false) {
            val devices = controller.devices()
            val groups = controller.groups()
            val scenes = SmartHomeStore.loadScenes(prefs, profileId)
            val collapsed = SmartHomeStore.isLightsListCollapsed(prefs, profileId)
            val sig = buildStructureSignature(devices, groups, scenes, collapsed)
            if (forceRebuild || sig != lastStructureSig) {
                lastStructureSig = sig
                rebuildLayout(devices, groups, scenes, collapsed)
            }
            updateLiveStates(devices)
        }

        private fun buildStructureSignature(
            devices: List<SmartDevice>,
            groups: List<SmartGroup>,
            scenes: List<SmartScene>,
            collapsed: Boolean,
        ): String {
            val sb = StringBuilder()
            sb.append("C:").append(collapsed).append(';')
            for (g in groups) {
                sb.append("G:").append(g.id).append(':').append(g.name)
                    .append(':').append(g.deviceIds.joinToString(",")).append(';')
            }
            for (s in scenes) {
                sb.append("S:").append(s.id).append(':').append(s.name)
                    .append(':').append(s.brightness).append(':').append(s.colorTemp).append(':').append(s.rgb).append(';')
            }
            for (dev in devices) {
                sb.append("D:").append(dev.id).append(':').append(dev.name)
                    .append(':').append(dev.capabilities.size).append(';')
            }
            return sb.toString()
        }

        /** Muted action/link accent suited for dark OLED screens (honors per-device accent if enabled). */
        private fun uiAccent(theme: ThemeConfig): Int = mutedActionColor(activity, theme)

        private fun rebuildLayout(
            devices: List<SmartDevice>,
            groups: List<SmartGroup>,
            scenes: List<SmartScene>,
            lightsCollapsed: Boolean,
        ) {
            val theme = ThemeManager.getActiveTheme(activity)
            val accent = uiAccent(theme)
            root.removeAllViews()
            groupCards.clear()
            deviceCards.clear()
            allOnBtn = null
            allOffBtn = null

            if (devices.isEmpty()) {
                buildEmptyState(theme, accent)
                return
            }

            val devicesById = devices.associateBy { it.id }

            // ── 1. Master Quick Bar: All On / All Off / Refresh ──────────────
            val quickBar = LinearLayout(activity).apply {
                id = R.id.lights_quick_bar
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(16f) }
            }
            val btnAllOn = TextView(activity).apply {
                text = activity.getString(R.string.lights_all_on)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                    it.marginEnd = dp(8f)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.setAllPower(true)
                }
            }
            val btnAllOff = TextView(activity).apply {
                text = activity.getString(R.string.lights_all_off)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                    it.marginEnd = dp(8f)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.setAllPower(false)
                }
            }
            val btnRefresh = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_refresh)
                imageTintList = ColorStateList.valueOf(theme.secondaryText)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = activity.getString(R.string.lights_refresh_desc)
                setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(dp(42f), dp(42f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    it.animate().rotationBy(360f).setDuration(420).start()
                    controller.refreshAll { online, total -> onStatusChange(online, total) }
                }
            }
            allOnBtn = btnAllOn
            allOffBtn = btnAllOff
            quickBar.addView(btnAllOn)
            quickBar.addView(btnAllOff)
            quickBar.addView(btnRefresh)
            root.addView(quickBar)

            // ── 2. Groups Section (instant default creation, drag-drop, exposed Bright + Temp + editable presets) ──
            val groupsSection = LinearLayout(activity).apply {
                id = R.id.lights_groups_section
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(18f) }
            }
            groupsSection.addView(buildSectionHeader("GROUPS", "+ Group", theme, accent) {
                SmartHomeStore.createDefaultGroup(prefs, profileId)
                render(forceRebuild = true)
            })

            if (groups.isEmpty()) {
                val hint = TextView(activity).apply {
                    text = activity.getString(R.string.lights_group_tip)
                    textSize = 12.5f
                    setTextColor(theme.secondaryText)
                    setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                    background = GradientDrawable().apply {
                        cornerRadius = 12f * d
                        setColor(theme.surfaceBg)
                        setStroke(dp(1f), theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        SmartHomeStore.createDefaultGroup(prefs, profileId)
                        render(forceRebuild = true)
                    }
                }
                groupsSection.addView(hint)
            } else {
                groups.forEachIndexed { idx, group ->
                    val members = group.deviceIds.mapNotNull { devicesById[it] }
                    val cardRef = buildGroupCard(group, members, scenes, theme, accent)
                    groupCards.add(cardRef)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (idx > 0) topMargin = dp(10f) }
                    groupsSection.addView(cardRef.card, lp)
                }
            }
            root.addView(groupsSection)

            // ── 3. Pull-out Drop Zone Banner (appears while dragging a light out of a group) ──
            val dropOutBanner = TextView(activity).apply {
                text = activity.getString(R.string.lights_drop_remove_group)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(REMOVE_RED)
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(ColorUtil.withAlpha(REMOVE_RED, 0x1E))
                    setStroke(dp(1.5f), REMOVE_RED, dp(6f).toFloat(), dp(4f).toFloat())
                }
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(10f) }
            }
            root.addView(dropOutBanner)

            // ── 4. Collapsible Individual Lights Section ─────────────────────
            val devicesSection = LinearLayout(activity).apply {
                id = R.id.lights_devices_section
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }

            // Collapsible header: "LIGHTS (N)  ▾/▸" on left + "+ Add Light" on right
            val lightsHeader = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(8f) }
            }
            val collapseToggle = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4f), dp(12f), dp(4f))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val chevronText = if (lightsCollapsed) "▸" else "▾"
            collapseToggle.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_header_count_fmt, devices.size, chevronText)
                textSize = 11.5f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
            })
            collapseToggle.addView(ImageView(activity).apply {
                setImageResource(if (lightsCollapsed) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
                imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).also { it.marginStart = dp(6f) }
            })
            collapseToggle.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SmartHomeStore.setLightsListCollapsed(prefs, profileId, !lightsCollapsed)
                render(forceRebuild = true)
            }
            lightsHeader.addView(collapseToggle)
            lightsHeader.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_add_light_btn)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    showScanAndAddDialog(activity, prefs, profileId, controller) {
                        render(forceRebuild = true)
                        controller.refreshAll { online, total -> onStatusChange(online, total) }
                    }
                }
            })
            devicesSection.addView(lightsHeader)

            if (!lightsCollapsed) {
                devices.forEachIndexed { idx, dev ->
                    val ref = buildDeviceCard(dev, theme, accent)
                    deviceCards.add(ref)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (idx > 0) topMargin = dp(8f) }
                    devicesSection.addView(ref.card, lp)
                }
            }

            // Pull-out drop target works whether the Lights list is expanded OR collapsed!
            val removeDropListener = View.OnDragListener { v, event ->
                val payload = event.localState as? DragPayload ?: return@OnDragListener false
                val srcGroup = payload.sourceGroupId ?: return@OnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> {
                        dropOutBanner.text = activity.getString(R.string.lights_drop_pull_out_fmt, payload.deviceName, payload.sourceGroupName ?: "group")
                        dropOutBanner.visibility = View.VISIBLE
                        true
                    }
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        dropOutBanner.background = GradientDrawable().apply {
                            cornerRadius = 12f * d
                            setColor(ColorUtil.withAlpha(REMOVE_RED, 0x38))
                            setStroke(dp(2f), REMOVE_RED)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        dropOutBanner.background = GradientDrawable().apply {
                            cornerRadius = 12f * d
                            setColor(ColorUtil.withAlpha(REMOVE_RED, 0x1E))
                            setStroke(dp(1.5f), REMOVE_RED, dp(6f).toFloat(), dp(4f).toFloat())
                        }
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        dropOutBanner.visibility = View.GONE
                        if (SmartHomeStore.removeDeviceFromGroup(prefs, profileId, srcGroup, payload.deviceId)) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            render(forceRebuild = true)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        dropOutBanner.visibility = View.GONE
                        true
                    }
                    else -> true
                }
            }
            dropOutBanner.setOnDragListener(removeDropListener)
            devicesSection.setOnDragListener(removeDropListener)

            root.addView(devicesSection)
        }

        private fun buildEmptyState(theme: ThemeConfig, accent: Int) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22f), dp(28f), dp(22f), dp(24f))
                background = GradientDrawable().apply {
                    cornerRadius = 16f * d
                    setColor(theme.surfaceBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.topMargin = dp(20f) }
            }
            card.addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_lightbulb)
                imageTintList = ColorStateList.valueOf(SOFT_BULB_WARM)
                setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtil.withAlpha(SOFT_BULB_WARM, 0x20))
                }
                layoutParams = LinearLayout.LayoutParams(dp(54f), dp(54f)).also {
                    it.bottomMargin = dp(14f)
                }
            })
            card.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_empty_title)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                gravity = Gravity.CENTER
            })
            card.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_empty_body)
                textSize = 13f
                setTextColor(theme.secondaryText)
                gravity = Gravity.CENTER
                setLineSpacing(dp(2f).toFloat(), 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    it.topMargin = dp(8f)
                    it.bottomMargin = dp(20f)
                }
            })
            card.addView(Button(activity).apply {
                text = activity.getString(R.string.lights_scan_btn)
                isAllCaps = false
                setTypeface(null, Typeface.BOLD)
                setTextColor(ColorUtil.contrastText(accent))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(accent)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(46f),
                )
                setOnClickListener {
                    showScanAndAddDialog(activity, prefs, profileId, controller) {
                        render(forceRebuild = true)
                        controller.refreshAll { online, total -> onStatusChange(online, total) }
                    }
                }
            })
            root.addView(card)
        }

        private fun buildSectionHeader(
            title: String,
            actionLabel: String,
            theme: ThemeConfig,
            accent: Int,
            onAction: () -> Unit,
        ): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }

            addView(TextView(activity).apply {
                text = title
                textSize = 11.5f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(activity).apply {
                text = actionLabel
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onAction()
                }
            })
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun buildGroupCard(
            group: SmartGroup,
            members: List<SmartDevice>,
            scenes: List<SmartScene>,
            theme: ThemeConfig,
            accent: Int,
        ): GroupCardRefs {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            }

            // Top row: subtle status dot + name/status + tune button + ON/OFF pill
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (members.isNotEmpty()) {
                        controller.toggleGroup(group)
                    } else {
                        Toast.makeText(activity, activity.getString(R.string.lights_drag_to_group_toast_fmt, group.name), Toast.LENGTH_SHORT).show()
                    }
                }
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    openGroupSheet(group)
                    true
                }
            }

            val dot = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(9f), dp(9f)).also {
                    it.marginEnd = dp(9f)
                }
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(activity).apply {
                text = group.name
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val status = TextView(activity).apply {
                textSize = 12f
                setTextColor(theme.secondaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(status)

            val tuneBtn = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_tune)
                imageTintList = ColorStateList.valueOf(theme.secondaryText)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = null
                contentDescription = activity.getString(R.string.lights_edit_group_desc_fmt, group.name)
                setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).also {
                    it.marginEnd = dp(6f)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    openGroupSheet(group)
                }
            }
            val powerBtn = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_power)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (members.isNotEmpty()) controller.toggleGroup(group)
                    else openGroupSheet(group)
                }
            }
            topRow.addView(dot)
            topRow.addView(titleCol)
            topRow.addView(tuneBtn)
            topRow.addView(powerBtn)
            card.addView(topRow)

            // Exposed Brightness Slider directly on the Group card
            var brightBar: SeekBar? = null
            var brightLabel: TextView? = null
            val brightDragKey = "grp_b:${group.id}"
            if (members.any { it.supports(SmartCapability.BRIGHTNESS) }) {
                val sliderRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(8f) }
                }
                sliderRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_bright_short)
                    textSize = 11f
                    setTextColor(theme.secondaryText)
                    layoutParams = LinearLayout.LayoutParams(dp(40f), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                val sb = SeekBar(activity).apply {
                    max = 99
                    progress = 99
                    progressTintList = ColorStateList.valueOf(mutedTrackColor(activity, theme))
                    thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
                    progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val pctTv = TextView(activity).apply {
                    text = "100%"
                    textSize = 11.5f
                    setTextColor(theme.secondaryText)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(dp(44f), LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {
                        activeDragKey = brightDragKey
                    }

                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val pct = (progress + 1).coerceIn(1, 100)
                        pctTv.text = "$pct%"
                        if (fromUser) {
                            controller.setDevicesBrightness(members, pct, brightDragKey, immediate = false)
                        }
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        val pct = ((seekBar?.progress ?: 99) + 1).coerceIn(1, 100)
                        activeDragKey = null
                        controller.setDevicesBrightness(members, pct, brightDragKey, immediate = true)
                    }
                })
                sliderRow.addView(sb)
                sliderRow.addView(pctTv)
                card.addView(sliderRow)
                brightBar = sb
                brightLabel = pctTv
            }

            // Exposed Color Temperature Slider directly on the Group card (Warm <-> Cool)
            var tempBar: SeekBar? = null
            var tempLabel: TextView? = null
            val ctCapable = members.filter { it.supports(SmartCapability.COLOR_TEMP) }
            val minCt = if (ctCapable.isNotEmpty()) ctCapable.minOf { it.minColorTemp } else YeelightProto.MIN_COLOR_TEMP
            val maxCt = if (ctCapable.isNotEmpty()) ctCapable.maxOf { it.maxColorTemp }.coerceAtLeast(minCt + 100) else YeelightProto.MAX_COLOR_TEMP
            val tempDragKey = "grp_ct:${group.id}"
            if (ctCapable.isNotEmpty()) {
                val tempRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(4f) }
                }
                tempRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_temp_short)
                    textSize = 11f
                    setTextColor(theme.secondaryText)
                    layoutParams = LinearLayout.LayoutParams(dp(40f), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                val sb = SeekBar(activity).apply {
                    max = (maxCt - minCt) / 100
                    progress = (4000 - minCt).coerceIn(0, maxCt - minCt) / 100
                    progressTintList = ColorStateList.valueOf(mutedTempTrackColor(theme))
                    thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
                    progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val kTv = TextView(activity).apply {
                    text = "4000K"
                    textSize = 11.5f
                    setTextColor(theme.secondaryText)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(dp(44f), LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {
                        activeDragKey = tempDragKey
                    }

                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val k = (minCt + progress * 100).coerceIn(minCt, maxCt)
                        kTv.text = "${k}K"
                        if (fromUser) {
                            controller.setDevicesColorTemp(ctCapable, k, tempDragKey, immediate = false)
                        }
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        val k = (minCt + (seekBar?.progress ?: 0) * 100).coerceIn(minCt, maxCt)
                        activeDragKey = null
                        controller.setDevicesColorTemp(ctCapable, k, tempDragKey, immediate = true)
                    }
                })
                tempRow.addView(sb)
                tempRow.addView(kTv)
                card.addView(tempRow)
                tempBar = sb
                tempLabel = kTv
            }

            // Per-Group Editable Presets strip (tap to apply to this group, long-press to edit, '+' to create)
            if (members.isNotEmpty()) {
                val presetScroll = HorizontalScrollView(activity).apply {
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(8f) }
                }
                val presetsRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                scenes.forEachIndexed { idx, scene ->
                    val pill = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * d
                            setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
                            setStroke(dp(1f), theme.btnGhostBorder)
                        }
                        isClickable = true
                        isFocusable = true
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { if (idx > 0) it.marginStart = dp(6f) }
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            controller.applyScene(scene, members)
                        }
                        setOnLongClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            showPresetEditorDialog(
                                activity = activity,
                                prefs = prefs,
                                profileId = profileId,
                                existing = scene,
                                previewController = controller,
                                previewTargets = members,
                                onSaved = { render(forceRebuild = true) },
                            )
                            true
                        }
                    }
                    // Tiny subtle color/warmth dot preview on preset chip
                    if (scene.rgb != null) {
                        pill.addView(View(activity).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(0xFF000000.toInt() or (scene.rgb and 0xFFFFFF))
                            }
                            layoutParams = LinearLayout.LayoutParams(dp(7f), dp(7f)).also { it.marginEnd = dp(6f) }
                        })
                    }
                    pill.addView(TextView(activity).apply {
                        text = scene.name
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(theme.primaryText)
                        maxLines = 1
                    })
                    presetsRow.addView(pill)
                }

                // Inline '+ Preset' button: opens preset creator pre-filled with this group's current brightness & temp!
                presetsRow.addView(TextView(activity).apply {
                    text = "+"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(accent)
                    contentDescription = activity.getString(R.string.lights_create_preset_desc)
                    setPadding(dp(11f), dp(5f), dp(11f), dp(5f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(ColorUtil.withAlpha(theme.windowBg, 0x80))
                        setStroke(dp(1f), theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (scenes.isNotEmpty()) it.marginStart = dp(6f) }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        val summary = SmartHomeStore.computeGroupSummary(
                            group,
                            controller.devices().associateBy { dvc -> dvc.id },
                            controller.statesSnapshot(),
                        )
                        showPresetEditorDialog(
                            activity = activity,
                            prefs = prefs,
                            profileId = profileId,
                            existing = null,
                            initialBrightness = summary.avgBrightness.coerceIn(1, 100),
                            initialColorTemp = summary.avgColorTemp.coerceIn(minCt, maxCt),
                            previewController = controller,
                            previewTargets = members,
                            onSaved = { render(forceRebuild = true) },
                        )
                    }
                })

                presetScroll.addView(presetsRow)
                card.addView(presetScroll)
            }

            // Draggable Member Chips (drag any chip out onto Lights to remove, or onto another group to move)
            val memberDots = HashMap<String, View>()
            if (members.isNotEmpty()) {
                val chipsWrap = WrapLayout(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(8f) }
                }
                for (m in members) {
                    val chip = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8f), dp(4f), dp(9f), dp(4f))
                        background = GradientDrawable().apply {
                            cornerRadius = 12f * d
                            setColor(ColorUtil.withAlpha(theme.windowBg, 0xB8))
                            setStroke(dp(1f), theme.divider)
                        }
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            marginEnd = dp(6f)
                            bottomMargin = dp(4f)
                        }
                    }
                    chip.addView(TextView(activity).apply {
                        text = "≡"
                        textSize = 12f
                        setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { it.marginEnd = dp(5f) }
                    })
                    val mDot = View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(6f), dp(6f)).also {
                            it.marginEnd = dp(5f)
                        }
                    }
                    memberDots[m.id] = mDot
                    chip.addView(mDot)
                    chip.addView(TextView(activity).apply {
                        text = m.name
                        textSize = 11.5f
                        setTextColor(theme.secondaryText)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        maxWidth = dp(130f)
                    })

                    var downX = 0f
                    var downY = 0f
                    var dragStarted = false
                    chip.setOnTouchListener { v, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downX = ev.x
                                downY = ev.y
                                dragStarted = false
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (!dragStarted && hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop * 0.6f) {
                                    dragStarted = true
                                    startLightDrag(
                                        view = v,
                                        payload = DragPayload(m.id, m.name, group.id, group.name),
                                    )
                                }
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                if (!dragStarted) {
                                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    controller.toggleDevice(m)
                                }
                                true
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                true
                            }
                            else -> false
                        }
                    }
                    chipsWrap.addView(chip)
                }
                card.addView(chipsWrap)
            } else {
                card.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_drag_drop_here)
                    textSize = 12f
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xCC))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(6f) }
                })
            }

            // Drop listener: accept lights dragged from the Lights list OR moved from another group
            card.setOnDragListener { v, event ->
                val payload = event.localState as? DragPayload ?: return@setOnDragListener false
                if (payload.sourceGroupId == group.id) return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> {
                        card.background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(theme.surfaceBg)
                            setStroke(dp(1.5f), accent, dp(6f).toFloat(), dp(4f).toFloat())
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        card.background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(ColorUtil.withAlpha(accent, 0x22))
                            setStroke(dp(2f), accent)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        card.background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(theme.surfaceBg)
                            setStroke(dp(1.5f), accent, dp(6f).toFloat(), dp(4f).toFloat())
                        }
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        val changed = if (payload.sourceGroupId != null) {
                            SmartHomeStore.moveDeviceBetweenGroups(
                                prefs, profileId, payload.sourceGroupId, group.id, payload.deviceId
                            )
                        } else {
                            SmartHomeStore.addDeviceToGroup(prefs, profileId, group.id, payload.deviceId)
                        }
                        if (changed) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            render(forceRebuild = true)
                        } else {
                            updateLiveStates(controller.devices())
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        updateLiveStates(controller.devices())
                        true
                    }
                    else -> true
                }
            }

            return GroupCardRefs(
                group = group,
                card = card,
                dot = dot,
                status = status,
                powerBtn = powerBtn,
                brightBar = brightBar,
                brightLabel = brightLabel,
                tempBar = tempBar,
                tempLabel = tempLabel,
                minCt = minCt,
                maxCt = maxCt,
                memberDots = memberDots,
            )
        }

        private fun openGroupSheet(group: SmartGroup) {
            val latestGroup = SmartHomeStore.loadGroups(prefs, profileId).firstOrNull { it.id == group.id } ?: group
            val byId = controller.devices().associateBy { it.id }
            val members = latestGroup.deviceIds.mapNotNull { byId[it] }
            showControlSheet(
                activity = activity,
                prefs = prefs,
                profileId = profileId,
                title = latestGroup.name,
                targets = members,
                group = latestGroup,
                controller = controller,
                onStructureChanged = { render(forceRebuild = true) },
            )
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun buildDeviceCard(device: SmartDevice, theme: ThemeConfig, accent: Int): DeviceCardRefs {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(10f), dp(12f), dp(10f))
            }

            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.toggleDevice(device)
                }
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    startLightDrag(
                        view = card,
                        payload = DragPayload(device.id, device.name, null, null),
                    )
                    true
                }
            }

            val dragHandle = TextView(activity).apply {
                text = "≡"
                textSize = 19f
                gravity = Gravity.CENTER
                setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                contentDescription = activity.getString(R.string.lights_drag_into_group_desc_fmt, device.name)
                layoutParams = LinearLayout.LayoutParams(dp(28f), dp(36f)).also {
                    it.marginEnd = dp(4f)
                }
                setOnTouchListener { _, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        card.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        startLightDrag(
                            view = card,
                            payload = DragPayload(device.id, device.name, null, null),
                        )
                        true
                    } else false
                }
            }

            val icon = ImageView(activity).apply {
                setImageResource(R.drawable.ic_lightbulb)
                val pad = dp(7f)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).also {
                    it.marginEnd = dp(10f)
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(activity).apply {
                text = device.name
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val status = TextView(activity).apply {
                textSize = 12f
                setTextColor(theme.secondaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(status)

            val tuneBtn = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_tune)
                imageTintList = ColorStateList.valueOf(theme.secondaryText)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = null
                contentDescription = activity.getString(R.string.lights_color_settings_desc_fmt, device.name)
                setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).also {
                    it.marginEnd = dp(6f)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val latest = controller.devices().firstOrNull { dvc -> dvc.id == device.id } ?: device
                    showControlSheet(
                        activity = activity,
                        prefs = prefs,
                        profileId = profileId,
                        title = latest.name,
                        targets = listOf(latest),
                        group = null,
                        controller = controller,
                        onStructureChanged = { render(forceRebuild = true) },
                    )
                }
            }

            val powerBtn = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_power)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.toggleDevice(device)
                }
            }

            topRow.addView(dragHandle)
            topRow.addView(icon)
            topRow.addView(textCol)
            topRow.addView(tuneBtn)
            topRow.addView(powerBtn)
            card.addView(topRow)

            var brightBar: SeekBar? = null
            var brightLabel: TextView? = null
            if (device.supports(SmartCapability.BRIGHTNESS)) {
                val sliderRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also {
                        it.topMargin = dp(6f)
                        it.marginStart = dp(4f)
                    }
                }
                val sb = SeekBar(activity).apply {
                    max = 99
                    progress = 99
                    progressTintList = ColorStateList.valueOf(mutedTrackColor(activity, theme))
                    thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
                    progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val pctTv = TextView(activity).apply {
                    text = "100%"
                    textSize = 11.5f
                    setTextColor(theme.secondaryText)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(dp(40f), LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {
                        activeDragKey = device.id
                    }

                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val pct = (progress + 1).coerceIn(1, 100)
                        pctTv.text = "$pct%"
                        if (fromUser) {
                            controller.setDevicesBrightness(listOf(device), pct, device.id, immediate = false)
                        }
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        val pct = ((seekBar?.progress ?: 99) + 1).coerceIn(1, 100)
                        activeDragKey = null
                        controller.setDevicesBrightness(listOf(device), pct, device.id, immediate = true)
                    }
                })
                sliderRow.addView(sb)
                sliderRow.addView(pctTv)
                card.addView(sliderRow)
                brightBar = sb
                brightLabel = pctTv
            }

            return DeviceCardRefs(device, card, icon, status, powerBtn, brightBar, brightLabel)
        }

        private fun startLightDrag(view: View, payload: DragPayload) {
            val clip = ClipData.newPlainText("smart_light", payload.deviceId)
            val shadow = View.DragShadowBuilder(view)
            view.startDragAndDrop(clip, shadow, payload, 0)
        }

        private fun updateRoundedBg(
            view: View,
            radiusPx: Float,
            fillColor: Int,
            strokeWidthPx: Int = 0,
            strokeColor: Int = 0,
        ) {
            val gd = (view.background as? GradientDrawable)?.mutate() as? GradientDrawable
                ?: GradientDrawable().also { view.background = it }
            gd.cornerRadius = radiusPx
            gd.setColor(fillColor)
            if (strokeWidthPx > 0) gd.setStroke(strokeWidthPx, strokeColor)
        }

        private fun updateOvalBg(view: View, fillColor: Int) {
            val gd = (view.background as? GradientDrawable)?.mutate() as? GradientDrawable
                ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { view.background = it }
            gd.shape = GradientDrawable.OVAL
            gd.setColor(fillColor)
        }

        private fun updateLiveStates(devices: List<SmartDevice>) {
            val theme = ThemeManager.getActiveTheme(activity)
            val trackColor = mutedTrackColor(activity, theme)
            val thumbColor = mutedThumbColor(activity, theme)
            val tempTrackColor = mutedTempTrackColor(theme)
            val states = controller.statesSnapshot()
            val byId = devices.associateBy { it.id }

            val anyOn = devices.any { states[it.id]?.isOn == true }
            val onBorder = theme.btnGhostBorderPressed
            val stroke1 = dp(1f)

            // Calm, clean All On / All Off styling (OLED-friendly, matching ic_power icon)
            val allOnTint = if (anyOn) theme.pillLabelText else theme.secondaryText
            allOnBtn?.apply {
                setTextColor(allOnTint)
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), allOnTint, dp(6f))
                updateRoundedBg(this, 12f * d, theme.surfaceBg, stroke1, if (anyOn) onBorder else theme.btnGhostBorder)
            }
            val allOffTint = if (!anyOn && devices.isNotEmpty()) theme.pillLabelText else theme.secondaryText
            allOffBtn?.apply {
                setTextColor(allOffTint)
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), ColorUtil.withAlpha(allOffTint, 0x99), dp(6f))
                updateRoundedBg(this, 12f * d, theme.surfaceBg, stroke1, theme.btnGhostBorder)
            }

            // Update group cards in place without allocating fresh drawables per poll tick
            for (ref in groupCards) {
                val summary = SmartHomeStore.computeGroupSummary(ref.group, byId, states)
                val isOn = summary.anyOn
                updateRoundedBg(ref.card, 14f * d, theme.surfaceBg, stroke1, if (isOn) onBorder else theme.btnGhostBorder)
                updateOvalBg(ref.dot, if (isOn) SOFT_BULB_WARM else ColorUtil.withAlpha(theme.secondaryText, 0x55))
                ref.status.text = when {
                    summary.totalCount == 0 -> activity.getString(R.string.lights_group_empty)
                    isOn && summary.onCount == summary.totalCount -> activity.getString(R.string.lights_group_all_on_fmt, summary.avgBrightness)
                    isOn -> activity.getString(R.string.lights_group_some_on_fmt, summary.onCount, summary.totalCount, summary.avgBrightness)
                    else -> activity.resources.getQuantityString(R.plurals.lights_group_off_count, summary.totalCount, summary.totalCount)
                }
                stylePowerButton(ref.powerBtn, isOn, activity, theme, d)

                val brightKey = "grp_b:${ref.group.id}"
                if (ref.brightBar != null && activeDragKey != brightKey) {
                    val pct = summary.avgBrightness.coerceIn(1, 100)
                    ref.brightBar.progress = pct - 1
                    ref.brightBar.alpha = if (isOn) 1f else 0.45f
                    ref.brightBar.progressTintList = ColorStateList.valueOf(trackColor)
                    ref.brightBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                    ref.brightBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    ref.brightLabel?.text = "$pct%"
                    ref.brightLabel?.alpha = if (isOn) 1f else 0.45f
                }

                val tempKey = "grp_ct:${ref.group.id}"
                if (ref.tempBar != null && activeDragKey != tempKey) {
                    val ct = summary.avgColorTemp.coerceIn(ref.minCt, ref.maxCt)
                    ref.tempBar.progress = (ct - ref.minCt) / 100
                    ref.tempBar.alpha = if (isOn) 1f else 0.45f
                    ref.tempBar.progressTintList = ColorStateList.valueOf(tempTrackColor)
                    ref.tempBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                    ref.tempBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    ref.tempLabel?.text = "${ct}K"
                    ref.tempLabel?.alpha = if (isOn) 1f else 0.45f
                }

                for ((devId, mDot) in ref.memberDots) {
                    val mOn = states[devId]?.isOn == true
                    updateOvalBg(mDot, if (mOn) SOFT_BULB_WARM else ColorUtil.withAlpha(theme.secondaryText, 0x55))
                }
            }

            // Update device cards in place without allocating fresh drawables per poll tick
            for (ref in deviceCards) {
                val st = states[ref.device.id]
                val isOn = st?.isOn == true
                val online = st?.online == true
                val iconTint = when {
                    !isOn -> theme.secondaryText
                    st.colorMode == SmartDeviceState.COLOR_MODE_RGB -> (0xFF000000.toInt() or (st.rgb and 0xFFFFFF))
                    else -> SOFT_BULB_WARM
                }
                val devTrack = when {
                    isOn && st.colorMode == SmartDeviceState.COLOR_MODE_RGB ->
                        ColorUtil.mix(theme.surfaceBg, 0xFF000000.toInt() or (st.rgb and 0xFFFFFF), 0.65f)
                    else -> trackColor
                }
                val devThumb = when {
                    isOn && st.colorMode == SmartDeviceState.COLOR_MODE_RGB ->
                        ColorUtil.mix(theme.surfaceBg, 0xFF000000.toInt() or (st.rgb and 0xFFFFFF), 0.80f)
                    else -> thumbColor
                }

                updateRoundedBg(ref.card, 14f * d, theme.surfaceBg, stroke1, if (isOn) onBorder else theme.btnGhostBorder)
                ref.iconBg.imageTintList = ColorStateList.valueOf(iconTint)
                updateRoundedBg(ref.iconBg, 10f * d, ColorUtil.withAlpha(iconTint, if (isOn) 0x20 else 0x12))
                ref.status.text = when {
                    st == null -> activity.getString(R.string.lights_status_checking_fmt, ref.device.host)
                    !online -> activity.getString(R.string.lights_status_offline_fmt, ref.device.host)
                    isOn && ref.device.supports(SmartCapability.BRIGHTNESS) -> activity.getString(R.string.lights_status_on_bright_fmt, st.brightness)
                    isOn -> activity.getString(R.string.common_on)
                    else -> activity.getString(R.string.common_off)
                }
                stylePowerButton(ref.powerBtn, isOn, activity, theme, d)

                if (ref.brightBar != null && activeDragKey != ref.device.id) {
                    val pct = (st?.brightness ?: 100).coerceIn(1, 100)
                    ref.brightBar.progress = pct - 1
                    ref.brightBar.alpha = if (isOn) 1f else 0.45f
                    ref.brightBar.progressTintList = ColorStateList.valueOf(devTrack)
                    ref.brightBar.thumbTintList = ColorStateList.valueOf(devThumb)
                    ref.brightBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                    ref.brightLabel?.text = "$pct%"
                    ref.brightLabel?.alpha = if (isOn) 1f else 0.45f
                }
            }
        }
    }
}
