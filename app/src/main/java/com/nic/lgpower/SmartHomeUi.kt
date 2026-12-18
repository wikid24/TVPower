package com.nic.lgpower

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

/**
 * Fast, 1-tap Smart Home / Lights UI panel and reusable setup/control/preset dialogs.
 *
 * Built strictly against [SmartDevice], [SmartGroup], [SmartScene], and [SmartDriverRegistry]
 * so future drivers (WiZ, WLED, Govee, Hue, Shelly, Home Assistant) and device kinds
 * (switches, plugs, blinds) render seamlessly without UI rewrites.
 */
object SmartHomeUi {

    // Subtle muted OLED-friendly indicator tints (never blinding white or loud yellow)
    private val SOFT_BULB_WARM = 0xFFCFA968.toInt()
    private val SOFT_TEMP_TRACK = 0xFFC8A978.toInt()
    private val REMOVE_RED = 0xFFE05555.toInt()
    private val IPV4_REGEX = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")

    private fun mutedTrackColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.72f)
        else theme.switchTrackOn
    }

    private fun mutedThumbColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.85f)
        else ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.62f)
    }

    private fun mutedTempTrackColor(theme: ThemeConfig): Int =
        ColorUtil.mix(theme.surfaceBg, SOFT_TEMP_TRACK, 0.60f)

    private fun mutedActionColor(activity: Activity, theme: ThemeConfig): Int =
        ThemeManager.getActiveAccentColor(activity)
            ?: ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.45f)

    private fun stylePowerButton(btn: ImageButton, isOn: Boolean, activity: Activity, theme: ThemeConfig, d: Float) {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        btn.setImageResource(R.drawable.ic_power)
        btn.contentDescription = if (isOn) "Turn off" else "Turn on"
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

    private fun attachLeadingIcon(tv: TextView, @androidx.annotation.DrawableRes iconRes: Int, sizePx: Int, tint: Int, padPx: Int) {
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
                text = "All On"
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
                text = "All Off"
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
                contentDescription = "Refresh light states"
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
                    text = "Tap + Group to create a group, then drag lights straight into it."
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
                text = "Drop here to remove from group"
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
                text = "LIGHTS (${devices.size})  $chevronText"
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
                text = "+ Add Light"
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
                        dropOutBanner.text = "Drop here to pull ${payload.deviceName} out of ${payload.sourceGroupName ?: "group"}"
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
                text = "No Smart Lights Yet"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                gravity = Gravity.CENTER
            })
            card.addView(TextView(activity).apply {
                text = "Scan your Wi-Fi network for Yeelight bulbs, or add one by IP.\n\nTip: Enable LAN Control for each bulb in the Yeelight app first."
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
                text = "Scan for Lights"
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
                        Toast.makeText(activity, "Drag a light onto ${group.name} to add it", Toast.LENGTH_SHORT).show()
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
                contentDescription = "Edit & adjust ${group.name}"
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
                    text = "Bright"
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
                    text = "Temp"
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
                    contentDescription = "Create new light preset"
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
                    text = "Drag ≡ on any light below and drop it here"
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
                contentDescription = "Drag ${device.name} into a group"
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
                contentDescription = "Color & settings for ${device.name}"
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

        private fun updateLiveStates(devices: List<SmartDevice>) {
            val theme = ThemeManager.getActiveTheme(activity)
            val trackColor = mutedTrackColor(activity, theme)
            val thumbColor = mutedThumbColor(activity, theme)
            val tempTrackColor = mutedTempTrackColor(theme)
            val states = controller.statesSnapshot()
            val byId = devices.associateBy { it.id }

            val anyOn = devices.any { states[it.id]?.isOn == true }
            val onBorder = theme.btnGhostBorderPressed

            // Calm, clean All On / All Off styling (OLED-friendly, matching ic_power icon)
            val allOnTint = if (anyOn) theme.pillLabelText else theme.secondaryText
            allOnBtn?.apply {
                setTextColor(allOnTint)
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), allOnTint, dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1f), if (anyOn) onBorder else theme.btnGhostBorder)
                }
            }
            val allOffTint = if (!anyOn && devices.isNotEmpty()) theme.pillLabelText else theme.secondaryText
            allOffBtn?.apply {
                setTextColor(allOffTint)
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), ColorUtil.withAlpha(allOffTint, 0x99), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
            }

            // Update group cards in place with calm OLED-friendly contrast
            for (ref in groupCards) {
                val summary = SmartHomeStore.computeGroupSummary(ref.group, byId, states)
                val isOn = summary.anyOn
                ref.card.background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1f), if (isOn) onBorder else theme.btnGhostBorder)
                }
                ref.dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isOn) SOFT_BULB_WARM else ColorUtil.withAlpha(theme.secondaryText, 0x55))
                }
                ref.status.text = when {
                    summary.totalCount == 0 -> "Empty · drop lights here"
                    isOn && summary.onCount == summary.totalCount -> "All on · ${summary.avgBrightness}%"
                    isOn -> "${summary.onCount}/${summary.totalCount} on · ${summary.avgBrightness}%"
                    else -> "Off · ${summary.totalCount} ${if (summary.totalCount == 1) "light" else "lights"}"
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
                    mDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (mOn) SOFT_BULB_WARM else ColorUtil.withAlpha(theme.secondaryText, 0x55))
                    }
                }
            }

            // Update device cards in place with calm OLED-friendly contrast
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

                ref.card.background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1f), if (isOn) onBorder else theme.btnGhostBorder)
                }
                ref.iconBg.imageTintList = ColorStateList.valueOf(iconTint)
                ref.iconBg.background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(ColorUtil.withAlpha(iconTint, if (isOn) 0x20 else 0x12))
                }
                ref.status.text = when {
                    st == null -> "Checking · ${ref.device.host}"
                    !online -> "Offline · ${ref.device.host}"
                    isOn && ref.device.supports(SmartCapability.BRIGHTNESS) -> "On · ${st.brightness}%"
                    isOn -> "On"
                    else -> "Off"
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

    // ── Light Preset / Profile Editor Dialog (create, edit, live-preview, delete) ──

    @Suppress("DEPRECATION")
    fun showPresetEditorDialog(
        activity: Activity,
        prefs: SharedPreferences,
        profileId: String,
        existing: SmartScene?,
        initialBrightness: Int = 80,
        initialColorTemp: Int = 3500,
        previewController: SmartHomeController? = null,
        previewTargets: List<SmartDevice> = emptyList(),
        onSaved: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val accentFg = ColorUtil.contrastText(accent)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val defaultName = existing?.name ?: SmartHomeStore.nextDefaultSceneName(prefs, profileId)
        var chosenBright = (existing?.brightness ?: initialBrightness).coerceIn(1, 100)
        var chosenCt = (existing?.colorTemp ?: initialColorTemp).coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP)
        var chosenRgb: Int? = existing?.rgb
        var useRgbMode = chosenRgb != null

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(20f))
            isFocusableInTouchMode = true
        }
        scroll.addView(root)

        root.addView(TextView(activity).apply {
            text = if (existing == null) "New Light Preset" else "Edit Light Preset"
            textSize = 13f
            letterSpacing = 0.05f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }
        })

        val nameField = createImmediateKeyboardEditText(
            activity = activity,
            initialText = defaultName,
            hintText = "Preset name",
            theme = theme,
            d = d,
            titleStyle = true,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        root.addView(nameField)

        // Brightness slider
        val brightValue = TextView(activity).apply {
            text = "$chosenBright%"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        root.addView(labeledSliderHeader("BRIGHTNESS", brightValue, theme))
        root.addView(SeekBar(activity).apply {
            max = 99
            progress = chosenBright - 1
            progressTintList = ColorStateList.valueOf(mutedTrackColor(activity, theme))
            thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    chosenBright = (progress + 1).coerceIn(1, 100)
                    brightValue.text = "$chosenBright%"
                    if (fromUser && previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesBrightness(previewTargets, chosenBright, "preset_b", immediate = false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesBrightness(previewTargets, chosenBright, "preset_b", immediate = true)
                    }
                }
            })
        })

        // Mode switcher: White Temp vs Color (RGB)
        val modeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        }
        val btnWhiteMode = TextView(activity).apply {
            text = "White Temp"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                it.marginEnd = dp(8f)
            }
        }
        val btnColorMode = TextView(activity).apply {
            text = "Color (RGB)"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        modeRow.addView(btnWhiteMode)
        modeRow.addView(btnColorMode)
        root.addView(modeRow)

        // White Temp container
        val whiteContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        val ctValue = TextView(activity).apply {
            text = "${chosenCt}K"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        whiteContainer.addView(labeledSliderHeader("COLOR TEMPERATURE (WARM ↔ COOL)", ctValue, theme))
        whiteContainer.addView(SeekBar(activity).apply {
            val minCt = YeelightProto.MIN_COLOR_TEMP
            val maxCt = YeelightProto.MAX_COLOR_TEMP
            max = (maxCt - minCt) / 100
            progress = (chosenCt - minCt) / 100
            progressTintList = ColorStateList.valueOf(mutedTempTrackColor(theme))
            thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    chosenCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                    ctValue.text = "${chosenCt}K"
                    if (fromUser && previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesColorTemp(previewTargets, chosenCt, "preset_ct", immediate = false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesColorTemp(previewTargets, chosenCt, "preset_ct", immediate = true)
                    }
                }
            })
        })
        root.addView(whiteContainer)

        // RGB Swatches container
        val rgbContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        val swatchViews = ArrayList<Pair<Int, View>>()
        val wrap = WrapLayout(activity)
        for ((swatchName, rgb24) in SmartScene.COLOR_SWATCHES) {
            val sw = View(activity).apply {
                contentDescription = swatchName
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.MarginLayoutParams(dp(34f), dp(34f)).apply {
                    marginEnd = dp(8f)
                    bottomMargin = dp(8f)
                }
            }
            swatchViews.add(rgb24 to sw)
            wrap.addView(sw)
        }
        rgbContainer.addView(wrap)
        root.addView(rgbContainer)

        fun refreshSwatchSelection() {
            val selectedRgb = chosenRgb ?: SmartScene.COLOR_SWATCHES.first().second
            for ((rgb24, sw) in swatchViews) {
                val selected = rgb24 == selectedRgb
                sw.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF000000.toInt() or rgb24)
                    setStroke(
                        dp(if (selected) 3f else 1.5f),
                        if (selected) theme.primaryText else ColorUtil.withAlpha(theme.primaryText, 0x35),
                    )
                }
            }
        }
        for ((rgb24, sw) in swatchViews) {
            sw.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                chosenRgb = rgb24
                refreshSwatchSelection()
                if (previewController != null && previewTargets.isNotEmpty()) {
                    previewController.setDevicesRgb(previewTargets, rgb24)
                }
            }
        }

        fun refreshModeUi() {
            btnWhiteMode.setTextColor(if (!useRgbMode) accentFg else theme.secondaryText)
            btnWhiteMode.background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(if (!useRgbMode) accent else theme.windowBg)
                if (useRgbMode) setStroke(dp(1f), theme.btnGhostBorder)
            }
            btnColorMode.setTextColor(if (useRgbMode) accentFg else theme.secondaryText)
            btnColorMode.background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(if (useRgbMode) accent else theme.windowBg)
                if (!useRgbMode) setStroke(dp(1f), theme.btnGhostBorder)
            }
            whiteContainer.visibility = if (useRgbMode) View.GONE else View.VISIBLE
            rgbContainer.visibility = if (useRgbMode) View.VISIBLE else View.GONE
            if (useRgbMode) {
                if (chosenRgb == null) chosenRgb = SmartScene.COLOR_SWATCHES[2].second
                refreshSwatchSelection()
            }
        }
        btnWhiteMode.setOnClickListener { useRgbMode = false; refreshModeUi() }
        btnColorMode.setOnClickListener { useRgbMode = true; refreshModeUi() }
        refreshModeUi()

        val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        if (existing != null) {
            btnRow.addView(Button(activity).apply {
                text = "Delete"
                isAllCaps = false
                setTextColor(REMOVE_RED)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    SmartHomeStore.removeScene(prefs, profileId, existing.id)
                    onSaved()
                    dialog.dismiss()
                }
            })
        }
        btnRow.addView(Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(theme.secondaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener { dialog.dismiss() }
        })
        btnRow.addView(Button(activity).apply {
            text = "Save"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
            setOnClickListener {
                val cleanName = nameField.text.toString().trim().ifEmpty { defaultName }
                val updated = SmartScene(
                    id = existing?.id.orEmpty(),
                    name = cleanName,
                    powerOn = true,
                    brightness = chosenBright,
                    colorTemp = if (useRgbMode) null else chosenCt,
                    rgb = if (useRgbMode) (chosenRgb ?: SmartScene.COLOR_SWATCHES[2].second) else null,
                )
                SmartHomeStore.upsertScene(prefs, profileId, updated)
                onSaved()
                dialog.dismiss()
            }
        })
        root.addView(btnRow)

        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }

    // ── Manage All Light Presets Dialog (for Settings & Group Sheet) ─────────

    fun showManagePresetsDialog(
        activity: Activity,
        prefs: SharedPreferences,
        profileId: String,
        onChanged: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val accentFg = ColorUtil.contrastText(accent)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        }
        scroll.addView(root)

        root.addView(TextView(activity).apply {
            text = "Light Presets"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        })
        root.addView(TextView(activity).apply {
            text = "Tap any preset to edit its name, brightness, color temperature, or color."
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also {
                it.topMargin = dp(4f)
                it.bottomMargin = dp(14f)
            }
        })

        val listBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        root.addView(listBox)

        fun rebuildList() {
            listBox.removeAllViews()
            val scenes = SmartHomeStore.loadScenes(prefs, profileId)
            if (scenes.isEmpty()) {
                listBox.addView(TextView(activity).apply {
                    text = "No presets yet. Tap + New Preset below to create one."
                    textSize = 13f
                    setTextColor(theme.secondaryText)
                    setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
                })
                return
            }
            scenes.forEachIndexed { idx, scene ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                    background = GradientDrawable().apply {
                        cornerRadius = 12f * d
                        setColor(theme.windowBg)
                        setStroke(dp(1f), theme.divider)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.topMargin = dp(6f) }
                    setOnClickListener {
                        showPresetEditorDialog(activity, prefs, profileId, existing = scene) {
                            rebuildList()
                            onChanged()
                        }
                    }
                }
                if (scene.rgb != null) {
                    row.addView(View(activity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(0xFF000000.toInt() or (scene.rgb and 0xFFFFFF))
                        }
                        layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).also { it.marginEnd = dp(10f) }
                    })
                }
                val info = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                info.addView(TextView(activity).apply {
                    text = scene.name
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.primaryText)
                })
                val spec = buildString {
                    scene.brightness?.let { append("$it%") }
                    if (scene.rgb != null) {
                        if (isNotEmpty()) append(" · ")
                        append(String.format("#%06X", scene.rgb and 0xFFFFFF))
                    } else if (scene.colorTemp != null) {
                        if (isNotEmpty()) append(" · ")
                        append("${scene.colorTemp}K")
                    }
                }
                info.addView(TextView(activity).apply {
                    text = spec.ifEmpty { "Power on" }
                    textSize = 12f
                    setTextColor(theme.secondaryText)
                })
                row.addView(info)
                row.addView(TextView(activity).apply {
                    text = "Edit ›"
                    textSize = 12.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(accent)
                })
                listBox.addView(row)
            }
        }
        rebuildList()

        root.addView(Button(activity).apply {
            text = "+ New Preset"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44f),
            ).also { it.bottomMargin = dp(8f) }
            setOnClickListener {
                showPresetEditorDialog(activity, prefs, profileId, existing = null) {
                    rebuildList()
                    onChanged()
                }
            }
        })

        val bottomRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        bottomRow.addView(Button(activity).apply {
            text = "Reset Defaults"
            isAllCaps = false
            setTextColor(theme.secondaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener {
                SmartHomeStore.resetDefaultScenes(prefs, profileId)
                rebuildList()
                onChanged()
            }
        })
        bottomRow.addView(Button(activity).apply {
            text = "Done"
            isAllCaps = false
            setTextColor(theme.primaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(bottomRow)

        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    // ── Reusable Scan & Add Lights Dialog ────────────────────────────────────

    @Suppress("DEPRECATION")
    fun showScanAndAddDialog(
        activity: Activity,
        prefs: SharedPreferences,
        profileId: String,
        controller: SmartHomeController? = null,
        onSaved: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val accentFg = ColorUtil.contrastText(accent)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        }
        scroll.addView(root)

        root.addView(TextView(activity).apply {
            text = "Add Smart Lights"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        })
        root.addView(TextView(activity).apply {
            text = YeelightDriver.setupHint
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            setLineSpacing(dp(2f).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also {
                it.topMargin = dp(6f)
                it.bottomMargin = dp(14f)
            }
        })

        val statusRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(10f) }
        }
        val spinner = ProgressBar(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).also { it.marginEnd = dp(10f) }
        }
        val statusText = TextView(activity).apply {
            text = "Scanning Wi-Fi for smart lights…"
            textSize = 13f
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val rescanBtn = TextView(activity).apply {
            text = "Scan again"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
        }
        statusRow.addView(spinner)
        statusRow.addView(statusText)
        statusRow.addView(rescanBtn)
        root.addView(statusRow)

        val resultsBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        root.addView(resultsBox)

        root.addView(TextView(activity).apply {
            text = "OR ADD BY IP (YEELIGHT PORT 55443)"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(6f) }
        })

        val manualRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ipField = EditText(activity).apply {
            hint = "192.168.1.x"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.windowBg)
                setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
        }
        val addIpBtn = Button(activity).apply {
            text = "Add"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42f))
        }
        manualRow.addView(ipField)
        manualRow.addView(addIpBtn)
        root.addView(manualRow)

        root.addView(Button(activity).apply {
            text = "Done"
            isAllCaps = false
            setTextColor(theme.primaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44f),
            ).also { it.topMargin = dp(16f) }
            setOnClickListener { dialog.dismiss() }
        })

        fun runScan() {
            spinner.visibility = View.VISIBLE
            rescanBtn.visibility = View.GONE
            statusText.text = "Scanning Wi-Fi for smart lights…"
            resultsBox.removeAllViews()
            Thread {
                val found = SmartDriverRegistry.discoverAll(activity, timeoutMs = 2400L)
                activity.runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    spinner.visibility = View.GONE
                    rescanBtn.visibility = View.VISIBLE
                    if (found.isEmpty()) {
                        statusText.text = "No lights found automatically. Ensure LAN Control is enabled or enter IP below."
                        return@runOnUiThread
                    }
                    val existingIds = SmartHomeStore.loadDevices(prefs, profileId).map { it.id }.toSet()
                    statusText.text = "Found ${found.size} ${if (found.size == 1) "light" else "lights"}"

                    val unadded = found.filter { it.device.id !in existingIds }
                    if (unadded.size >= 2) {
                        resultsBox.addView(Button(activity).apply {
                            text = "Add All (${unadded.size} new)"
                            isAllCaps = false
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(accentFg)
                            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                dp(42f),
                            ).also { it.bottomMargin = dp(10f) }
                            setOnClickListener {
                                SmartHomeStore.upsertDevices(prefs, profileId, unadded.map { it.device })
                                unadded.forEach { dvc ->
                                    dvc.initialState?.let { controller?.seedState(dvc.device.id, it) }
                                }
                                onSaved()
                                Toast.makeText(activity, "Added ${unadded.size} lights", Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                            }
                        })
                    }

                    found.forEachIndexed { idx, item ->
                        val already = item.device.id in existingIds
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                            background = GradientDrawable().apply {
                                cornerRadius = 12f * d
                                setColor(theme.windowBg)
                                setStroke(dp(1f), theme.divider)
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).also { if (idx > 0) it.topMargin = dp(6f) }
                        }
                        val info = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        info.addView(TextView(activity).apply {
                            text = item.device.name
                            textSize = 14.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(theme.primaryText)
                        })
                        val driverLabel = SmartDriverRegistry.byId(item.device.driverId)?.displayName ?: item.device.driverId
                        info.addView(TextView(activity).apply {
                            text = "$driverLabel · ${item.device.host}"
                            textSize = 12f
                            setTextColor(theme.secondaryText)
                        })
                        val actionBtn = TextView(activity).apply {
                            text = if (already) "Added" else "Add"
                            textSize = 12.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(if (already) theme.secondaryText else accentFg)
                            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                            background = GradientDrawable().apply {
                                cornerRadius = 10f * d
                                setColor(if (already) ColorUtil.withAlpha(theme.secondaryText, 0x22) else accent)
                            }
                            isClickable = !already
                            isFocusable = !already
                            if (!already) {
                                setOnClickListener {
                                    SmartHomeStore.upsertDevice(prefs, profileId, item.device)
                                    item.initialState?.let { st -> controller?.seedState(item.device.id, st) }
                                    onSaved()
                                    text = "Added"
                                    setTextColor(theme.secondaryText)
                                    background = GradientDrawable().apply {
                                        cornerRadius = 10f * d
                                        setColor(ColorUtil.withAlpha(theme.secondaryText, 0x22))
                                    }
                                    isClickable = false
                                }
                            }
                        }
                        row.addView(info)
                        row.addView(actionBtn)
                        resultsBox.addView(row)
                    }
                }
            }.start()
        }

        rescanBtn.setOnClickListener { runScan() }
        addIpBtn.setOnClickListener {
            val ip = ipField.text.toString().trim()
            if (!IPV4_REGEX.matches(ip) || !YeelightProto.isPrivateIpv4(ip)) {
                ipField.error = "Enter a local IPv4 address"
                return@setOnClickListener
            }
            addIpBtn.isEnabled = false
            addIpBtn.text = "…"
            Thread {
                YeelightDriver.bindContext(activity)
                val probed = YeelightDriver.probeManual(ip)
                activity.runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    addIpBtn.isEnabled = true
                    addIpBtn.text = "Add"
                    if (probed != null) {
                        SmartHomeStore.upsertDevice(prefs, profileId, probed.device)
                        probed.initialState?.let { controller?.seedState(probed.device.id, it) }
                        onSaved()
                        Toast.makeText(activity, "Added ${probed.device.name}", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    } else {
                        ipField.error = "No Yeelight LAN response on $ip:55443"
                    }
                }
            }.start()
        }

        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        runScan()
    }

    // ── Reusable Create / Edit Group Dialog (used from Settings; pre-fills default name) ──

    @Suppress("DEPRECATION")
    fun showGroupEditorDialog(
        activity: Activity,
        prefs: SharedPreferences,
        profileId: String,
        existing: SmartGroup?,
        onSaved: () -> Unit,
    ) {
        val devices = SmartHomeStore.loadDevices(prefs, profileId)
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val accentFg = ColorUtil.contrastText(accent)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val defaultName = existing?.name ?: SmartHomeStore.nextDefaultGroupName(prefs, profileId)

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
            isFocusableInTouchMode = true
        }
        scroll.addView(root)

        root.addView(TextView(activity).apply {
            text = if (existing == null) "New Light Group" else "Edit Group"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        })

        val nameField = createImmediateKeyboardEditText(activity, defaultName, "Group name", theme, d).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46f),
            ).also { it.bottomMargin = dp(14f) }
        }
        root.addView(nameField)

        val selectedIds = LinkedHashSet<String>(existing?.deviceIds ?: emptyList())
        if (devices.isNotEmpty()) {
            root.addView(TextView(activity).apply {
                text = "LIGHTS IN GROUP (OR DRAG LATER)"
                textSize = 11f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(6f) }
            })
            devices.forEach { dev ->
                root.addView(CheckBox(activity).apply {
                    text = dev.name
                    textSize = 14.5f
                    setTextColor(theme.primaryText)
                    buttonTintList = ColorStateList.valueOf(accent)
                    isChecked = dev.id in selectedIds
                    setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selectedIds.add(dev.id) else selectedIds.remove(dev.id)
                    }
                })
            }
        }

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(16f) }
        }
        if (existing != null) {
            btnRow.addView(Button(activity).apply {
                text = "Delete"
                isAllCaps = false
                setTextColor(REMOVE_RED)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    SmartHomeStore.removeGroup(prefs, profileId, existing.id)
                    onSaved()
                    dialog.dismiss()
                }
            })
        }
        btnRow.addView(Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(theme.secondaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener { dialog.dismiss() }
        })
        btnRow.addView(Button(activity).apply {
            text = "Save"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f)
            setOnClickListener {
                val chosenName = nameField.text.toString().trim().ifEmpty { defaultName }
                val group = SmartGroup(
                    id = existing?.id.orEmpty(),
                    name = chosenName,
                    deviceIds = devices.map { it.id }.filter { it in selectedIds },
                )
                SmartHomeStore.upsertGroup(prefs, profileId, group)
                onSaved()
                dialog.dismiss()
            }
        })
        root.addView(btnRow)

        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }

    // ── 1-Tap Light / Group Settings & Control Sheet (inline editable name + instant keyboard) ──

    @Suppress("DEPRECATION")
    fun showControlSheet(
        activity: Activity,
        prefs: SharedPreferences,
        profileId: String,
        title: String,
        targets: List<SmartDevice>,
        group: SmartGroup?,
        controller: SmartHomeController,
        onStructureChanged: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val accentFg = ColorUtil.contrastText(accent)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val scroll = ScrollView(activity).apply { isFillViewport = true }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(20f))
            isFocusableInTouchMode = true
        }
        scroll.addView(root)

        val currentTargets = ArrayList(targets)
        val firstState = currentTargets.firstOrNull()?.let { controller.stateOf(it.id) }
        val key = group?.id ?: currentTargets.firstOrNull()?.id ?: "all"
        var structureDirty = false

        // Inline editable name textbox (keyboard opens immediately on tap; auto-saves)
        var lastSavedName = title
        val nameField = createImmediateKeyboardEditText(
            activity = activity,
            initialText = title,
            hintText = if (group != null) "Group name" else "Light name",
            theme = theme,
            d = d,
            titleStyle = true,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        fun persistNameNow() {
            val clean = nameField.text.toString().trim()
            if (clean.isEmpty() || clean == lastSavedName) return
            lastSavedName = clean
            if (group != null) {
                SmartHomeStore.renameGroup(prefs, profileId, group.id, clean)
            } else if (currentTargets.size == 1) {
                SmartHomeStore.renameDevice(prefs, profileId, currentTargets[0].id, clean)
            }
            structureDirty = true
        }

        nameField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { persistNameNow() }
        })
        nameField.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                persistNameNow()
                hideKeyboard(activity, v)
                v.clearFocus()
                true
            } else false
        }
        root.addView(nameField)

        val sub = if (group != null) {
            "Tap name above to rename · ${currentTargets.size} ${if (currentTargets.size == 1) "light" else "lights"}"
        } else {
            val dev = currentTargets.firstOrNull()
            val driverName = dev?.let { SmartDriverRegistry.byId(it.driverId)?.displayName } ?: "Smart Light"
            "Tap name above to rename · $driverName · ${dev?.host.orEmpty()}"
        }
        val subtitleView = TextView(activity).apply {
            text = sub
            textSize = 12f
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also {
                it.topMargin = dp(4f)
                it.bottomMargin = dp(14f)
            }
        }
        root.addView(subtitleView)

        // Power On / Off row
        if (currentTargets.isNotEmpty()) {
            val powerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(14f) }
            }
            powerRow.addView(TextView(activity).apply {
                text = "Turn On"
                textSize = 14f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.pillLabelText)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), theme.pillLabelText, dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.25f))
                    setStroke(dp(1f), ColorUtil.mix(theme.surfaceBg, accent, 0.55f))
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.setDevicesPower(currentTargets, true)
                }
            })
            powerRow.addView(TextView(activity).apply {
                text = "Turn Off"
                textSize = 14f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.secondaryText)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                attachLeadingIcon(this, R.drawable.ic_power, dp(16f), ColorUtil.withAlpha(theme.secondaryText, 0x99), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(theme.windowBg); setStroke(dp(1f), theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.setDevicesPower(currentTargets, false)
                }
            })
            root.addView(powerRow)
        }

        var liveBright = (firstState?.brightness ?: 100).coerceIn(1, 100)
        var liveCt = (firstState?.colorTemp ?: 4000).coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP)

        // Brightness slider
        if (currentTargets.any { it.supports(SmartCapability.BRIGHTNESS) }) {
            val brightValue = TextView(activity).apply {
                text = "$liveBright%"
                textSize = 12f
                setTextColor(theme.secondaryText)
            }
            root.addView(labeledSliderHeader("BRIGHTNESS", brightValue, theme))
            root.addView(SeekBar(activity).apply {
                max = 99
                progress = liveBright - 1
                progressTintList = ColorStateList.valueOf(mutedTrackColor(activity, theme))
                thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
                progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(14f) }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        liveBright = (progress + 1).coerceIn(1, 100)
                        brightValue.text = "$liveBright%"
                        if (fromUser) controller.setDevicesBrightness(currentTargets, liveBright, "sheet:$key", immediate = false)
                    }
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        liveBright = ((seekBar?.progress ?: 99) + 1).coerceIn(1, 100)
                        controller.setDevicesBrightness(currentTargets, liveBright, "sheet:$key", immediate = true)
                    }
                })
            })
        }

        // Color Temperature slider (Warm 1700K <-> Cool 6500K)
        if (currentTargets.any { it.supports(SmartCapability.COLOR_TEMP) }) {
            val minCt = currentTargets.minOf { it.minColorTemp }
            val maxCt = currentTargets.maxOf { it.maxColorTemp }.coerceAtLeast(minCt + 100)
            liveCt = liveCt.coerceIn(minCt, maxCt)
            val ctValue = TextView(activity).apply {
                text = "${liveCt}K"
                textSize = 12f
                setTextColor(theme.secondaryText)
            }
            root.addView(labeledSliderHeader("WHITE WARMTH (WARM ↔ COOL)", ctValue, theme))
            root.addView(SeekBar(activity).apply {
                max = (maxCt - minCt) / 100
                progress = (liveCt - minCt) / 100
                progressTintList = ColorStateList.valueOf(mutedTempTrackColor(theme))
                thumbTintList = ColorStateList.valueOf(mutedThumbColor(activity, theme))
                progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(14f) }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        liveCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                        ctValue.text = "${liveCt}K"
                        if (fromUser) controller.setDevicesColorTemp(currentTargets, liveCt, "sheet:$key", immediate = false)
                    }
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        liveCt = (minCt + (seekBar?.progress ?: 0) * 100).coerceIn(minCt, maxCt)
                        controller.setDevicesColorTemp(currentTargets, liveCt, "sheet:$key", immediate = true)
                    }
                })
            })
        }

        // Color Swatches (for RGB-capable bulbs)
        if (currentTargets.any { it.supports(SmartCapability.COLOR_RGB) }) {
            root.addView(TextView(activity).apply {
                text = "COLOR"
                textSize = 11f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(8f) }
            })
            val wrap = WrapLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(14f) }
            }
            for ((swatchName, rgb24) in SmartScene.COLOR_SWATCHES) {
                val fullColor = 0xFF000000.toInt() or rgb24
                wrap.addView(View(activity).apply {
                    contentDescription = swatchName
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(fullColor)
                        setStroke(dp(1.5f), ColorUtil.withAlpha(theme.primaryText, 0x35))
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = ViewGroup.MarginLayoutParams(dp(34f), dp(34f)).apply {
                        marginEnd = dp(8f)
                        bottomMargin = dp(8f)
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.setDevicesRgb(currentTargets, rgb24)
                    }
                })
            }
            root.addView(wrap)
        }

        // Editable presets strip inside the sheet (tap to apply, long-press to edit, '+ Save' to save current)
        if (currentTargets.isNotEmpty()) {
            val presetWrap = WrapLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(14f) }
            }
            lateinit var populateSheetPresets: () -> Unit

            val presetsHeader = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(6f) }
            }
            presetsHeader.addView(TextView(activity).apply {
                text = "PRESETS (LONG-PRESS TO EDIT)"
                textSize = 11f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            presetsHeader.addView(TextView(activity).apply {
                text = "Manage"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                setPadding(dp(8f), dp(2f), 0, dp(2f))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    showManagePresetsDialog(activity, prefs, profileId) {
                        structureDirty = true
                        populateSheetPresets()
                    }
                }
            })
            root.addView(presetsHeader)

            populateSheetPresets = {
                presetWrap.removeAllViews()
                val scenes = SmartHomeStore.loadScenes(prefs, profileId)
                for (scene in scenes) {
                    presetWrap.addView(TextView(activity).apply {
                        text = scene.name
                        textSize = 12f
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setTextColor(theme.primaryText)
                        setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * d
                            setColor(theme.windowBg)
                            setStroke(dp(1f), theme.btnGhostBorder)
                        }
                        isClickable = true
                        isFocusable = true
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            marginEnd = dp(6f)
                            bottomMargin = dp(6f)
                        }
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            controller.applyScene(scene, currentTargets)
                        }
                        setOnLongClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            showPresetEditorDialog(
                                activity = activity,
                                prefs = prefs,
                                profileId = profileId,
                                existing = scene,
                                previewController = controller,
                                previewTargets = currentTargets,
                                onSaved = {
                                    structureDirty = true
                                    populateSheetPresets()
                                },
                            )
                            true
                        }
                    })
                }
                presetWrap.addView(TextView(activity).apply {
                    text = "+ Save Preset"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(accent)
                    setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(ColorUtil.withAlpha(theme.windowBg, 0x80))
                        setStroke(dp(1f), theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(6f) }
                    setOnClickListener {
                        showPresetEditorDialog(
                            activity = activity,
                            prefs = prefs,
                            profileId = profileId,
                            existing = null,
                            initialBrightness = liveBright,
                            initialColorTemp = liveCt,
                            previewController = controller,
                            previewTargets = currentTargets,
                            onSaved = {
                                structureDirty = true
                                populateSheetPresets()
                            },
                        )
                    }
                })
            }
            populateSheetPresets()
            root.addView(presetWrap)
        }

        // For Groups: inline member checkboxes right in the same sheet
        if (group != null) {
            val allDevices = controller.devices()
            if (allDevices.isNotEmpty()) {
                root.addView(TextView(activity).apply {
                    text = "LIGHTS IN GROUP"
                    textSize = 11f
                    letterSpacing = 0.06f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.sectionLabel)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.bottomMargin = dp(4f) }
                })
                val selectedIds = LinkedHashSet<String>(group.deviceIds)
                allDevices.forEach { dev ->
                    root.addView(CheckBox(activity).apply {
                        text = dev.name
                        textSize = 14f
                        setTextColor(theme.primaryText)
                        buttonTintList = ColorStateList.valueOf(accent)
                        isChecked = dev.id in selectedIds
                        setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) {
                                selectedIds.add(dev.id)
                                SmartHomeStore.addDeviceToGroup(prefs, profileId, group.id, dev.id)
                            } else {
                                selectedIds.remove(dev.id)
                                SmartHomeStore.removeDeviceFromGroup(prefs, profileId, group.id, dev.id)
                            }
                            currentTargets.clear()
                            currentTargets.addAll(allDevices.filter { it.id in selectedIds })
                            subtitleView.text =
                                "Tap name above to rename · ${currentTargets.size} ${if (currentTargets.size == 1) "light" else "lights"}"
                            structureDirty = true
                        }
                    })
                }
            }
        }

        val manageRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(12f) }
        }
        if (group != null) {
            manageRow.addView(Button(activity).apply {
                text = "Delete Group"
                isAllCaps = false
                setTextColor(REMOVE_RED)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    SmartHomeStore.removeGroup(prefs, profileId, group.id)
                    structureDirty = true
                    dialog.dismiss()
                }
            })
        } else if (currentTargets.size == 1) {
            val dev = currentTargets[0]
            manageRow.addView(Button(activity).apply {
                text = "Remove Light"
                isAllCaps = false
                setTextColor(REMOVE_RED)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    SmartHomeStore.removeDevice(prefs, profileId, dev.id)
                    structureDirty = true
                    dialog.dismiss()
                }
            })
        }
        manageRow.addView(Button(activity).apply {
            text = "Done"
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
            setOnClickListener {
                persistNameNow()
                dialog.dismiss()
            }
        })
        root.addView(manageRow)

        dialog.setOnDismissListener {
            persistNameNow()
            if (structureDirty) onStructureChanged()
        }

        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }

    /** Creates an inline EditText that immediately shows the soft keyboard when tapped. */
    private fun createImmediateKeyboardEditText(
        activity: Activity,
        initialText: String,
        hintText: String,
        theme: ThemeConfig,
        d: Float,
        titleStyle: Boolean = false,
    ): EditText {
        fun dp(v: Float) = (v * d).toInt()
        return EditText(activity).apply {
            setText(initialText)
            hint = hintText
            textSize = if (titleStyle) 19f else 15f
            if (titleStyle) setTypeface(null, Typeface.BOLD)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine()
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.windowBg)
                setStroke(dp(1f), theme.btnGhostBorder)
            }
            val openKeyboard: () -> Unit = {
                requestFocus()
                setSelection(text?.length ?: 0)
                post {
                    val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            setOnClickListener { openKeyboard() }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    setSelection(text?.length ?: 0)
                    post {
                        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }
        }
    }

    private fun hideKeyboard(activity: Activity, view: View) {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun labeledSliderHeader(label: String, valueView: TextView, theme: ThemeConfig): LinearLayout =
        LinearLayout(valueView.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 11f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(valueView)
        }
}
