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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.hypot
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.isAlive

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
class SmartHomePanel(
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
        val tempSwatch: View?,
        val minCt: Int,
        val maxCt: Int,
        val blindCloseBtn: TextView?,
        val blindOpenBtn: TextView?,
        val blindPosBar: SeekBar?,
        val blindPosLabel: TextView?,
        val fanSpeedBar: SeekBar?,
        val fanSpeedLabel: TextView?,
        val presetPills: List<View>,
        val memberDots: Map<String, View>,
    )

    private data class DeviceCardRefs(
        val device: SmartDevice,
        val card: LinearLayout,
        val iconBg: ImageView,
        val status: TextView,
        val powerBtn: ImageButton?,
        val runBtn: TextView?,
        val badgeView: TextView?,
        val brightBar: SeekBar?,
        val brightLabel: TextView?,
        val positionBar: SeekBar?,
        val positionLabel: TextView?,
        val blindCloseBtn: TextView?,
        val blindOpenBtn: TextView?,
        val climateTargetView: TextView?,
        val climateModeChips: Map<String, TextView>,
    )

    private val groupCards = ArrayList<GroupCardRefs>()
    private val deviceCards = ArrayList<DeviceCardRefs>()
    private var allOnBtn: TextView? = null
    private var allOffBtn: TextView? = null
    private var floatingDropDock: View? = null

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
                .append(':').append(dev.kind.id)
                .append(':').append(dev.capabilities.size)
            if (dev.kind == SmartDeviceKind.CLIMATE) {
                val modes = controller.stateOf(dev.id)?.hvacModes.orEmpty()
                if (modes.isNotEmpty()) sb.append(':').append(modes.joinToString(","))
            }
            sb.append(';')
        }
        return sb.toString()
    }

    /** Muted action/link accent suited for dark OLED screens (honors per-device accent if enabled). */
    private fun uiAccent(theme: ThemeConfig): Int = SmartHomeUi.mutedActionColor(activity, theme)

    private fun rebuildLayout(
        devices: List<SmartDevice>,
        groups: List<SmartGroup>,
        scenes: List<SmartScene>,
        lightsCollapsed: Boolean,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = uiAccent(theme)
        activeDragKey = null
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
        val hasLights = devices.any { it.kind == SmartDeviceKind.LIGHT }
        val hasNonLights = devices.any { it.kind != SmartDeviceKind.LIGHT }
        val mixedProfile = hasLights && hasNonLights

        val btnAllOn = TextView(activity).apply {
            text = activity.getString(if (mixedProfile) R.string.ha_lights_all_on else R.string.lights_all_on)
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
            text = activity.getString(if (mixedProfile) R.string.ha_lights_all_off else R.string.lights_all_off)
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
        groupsSection.addView(buildSectionHeader(activity.getString(R.string.lights_section_groups), activity.getString(R.string.lights_add_group_btn), theme, accent) {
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

        // ── 3. Collapsible Individual Devices Section ────────────────────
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
            text = activity.getString(
                if (hasNonLights) R.string.ha_devices_header_count_fmt else R.string.lights_header_count_fmt,
                devices.size,
                chevronText,
            )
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
            text = activity.getString(if (hasNonLights) R.string.ha_add_device_btn else R.string.lights_add_light_btn)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SmartHomeUi.showScanAndAddDialog(activity, prefs, profileId, controller) {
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
            imageTintList = ColorStateList.valueOf(SmartHomeUi.SOFT_BULB_WARM)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtil.withAlpha(SmartHomeUi.SOFT_BULB_WARM, 0x20))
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
                SmartHomeUi.showScanAndAddDialog(activity, prefs, profileId, controller) {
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
            isAllCaps = true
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

        // Top row: status dot + name/status (tap toggles group) + settings (ic_tune) button + Power button
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10f), dp(10f)).also {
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
            contentDescription = activity.getString(R.string.lights_group_edit_title)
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
            layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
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

        val sliderLabelWidth = dp(44f)
        val brightCapable = members.filter { it.supports(SmartCapability.BRIGHTNESS) }
        val lightMembers = members.filter { it.kind == SmartDeviceKind.LIGHT }
        val blindMembers = members.filter { it.kind == SmartDeviceKind.BLIND }
        val posBlinds = blindMembers.filter { it.supports(SmartCapability.POSITION) }
        val speedFans = members.filter { it.kind == SmartDeviceKind.FAN && it.supports(SmartCapability.FAN_SPEED) }

        // Exposed Brightness Slider directly on the Group card (only when group has dimmable lights)
        var brightBar: SeekBar? = null
        var brightLabel: TextView? = null
        val brightDragKey = "grp_b:${group.id}"
        if (brightCapable.isNotEmpty()) {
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
                layoutParams = LinearLayout.LayoutParams(sliderLabelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val sb = SeekBar(activity).apply {
                max = 99
                progress = 99
                progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
                thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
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
            var activeBrightTargets: List<SmartDevice> = emptyList()
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    activeDragKey = brightDragKey
                    activeBrightTargets = brightCapable.filter { controller.stateOf(it.id)?.isOn == true }
                }

                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = (progress + 1).coerceIn(1, 100)
                    pctTv.text = "$pct%"
                    if (fromUser) {
                        val targets = activeBrightTargets.ifEmpty {
                            brightCapable.filter { controller.stateOf(it.id)?.isOn == true }
                        }
                        if (targets.isNotEmpty()) {
                            controller.setDevicesBrightness(targets, pct, brightDragKey, immediate = false)
                        }
                    }
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val pct = ((seekBar?.progress ?: 99) + 1).coerceIn(1, 100)
                    val targets = activeBrightTargets
                    activeBrightTargets = emptyList()
                    activeDragKey = null
                    if (targets.isNotEmpty()) {
                        controller.setDevicesBrightness(targets, pct, brightDragKey, immediate = true)
                    }
                }
            })
            sliderRow.addView(sb)
            sliderRow.addView(pctTv)
            card.addView(sliderRow)
            brightBar = sb
            brightLabel = pctTv
        }

        // Exposed Color Temperature Slider with true Warm -> Cool spectrum track & live swatch dot
        var tempBar: SeekBar? = null
        var tempLabel: TextView? = null
        var tempSwatch: View? = null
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
                layoutParams = LinearLayout.LayoutParams(sliderLabelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val initCt = 4000.coerceIn(minCt, maxCt)
            val sb = SeekBar(activity).apply {
                max = (maxCt - minCt) / 100
                progress = (initCt - minCt) / 100
                SmartHomeUi.styleColorTempSeekBar(this, minCt, maxCt, initCt, d, theme)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val swatchDot = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(9f), dp(9f)).also { it.marginStart = dp(4f); it.marginEnd = dp(4f) }
            }
            SmartHomeUi.updateKelvinSwatch(swatchDot, initCt, d, theme)
            val kTv = TextView(activity).apply {
                text = "${initCt}K"
                textSize = 11.5f
                setTextColor(theme.secondaryText)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(dp(40f), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            var activeCtTargets: List<SmartDevice> = emptyList()
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    activeDragKey = tempDragKey
                    activeCtTargets = ctCapable.filter { controller.stateOf(it.id)?.isOn == true }
                }

                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val k = (minCt + progress * 100).coerceIn(minCt, maxCt)
                    kTv.text = "${k}K"
                    SmartHomeUi.updateColorTempThumb(sb, k, d, theme)
                    SmartHomeUi.updateKelvinSwatch(swatchDot, k, d, theme)
                    if (fromUser) {
                        val targets = activeCtTargets.ifEmpty {
                            ctCapable.filter { controller.stateOf(it.id)?.isOn == true }
                        }
                        if (targets.isNotEmpty()) {
                            controller.setDevicesColorTemp(targets, k, tempDragKey, immediate = false)
                        }
                    }
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val k = (minCt + (seekBar?.progress ?: 0) * 100).coerceIn(minCt, maxCt)
                    val targets = activeCtTargets
                    activeCtTargets = emptyList()
                    activeDragKey = null
                    if (targets.isNotEmpty()) {
                        controller.setDevicesColorTemp(targets, k, tempDragKey, immediate = true)
                    }
                }
            })
            tempRow.addView(sb)
            tempRow.addView(swatchDot)
            tempRow.addView(kTv)
            card.addView(tempRow)
            tempBar = sb
            tempLabel = kTv
            tempSwatch = swatchDot
        }

        // Per-Group Lighting Presets strip grouped right under Light controls (only affects ON lights)
        val presetPills = ArrayList<View>()
        if (lightMembers.isNotEmpty()) {
            val presetScroll = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.topMargin = dp(7f) }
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
                        val activeLights = lightMembers.filter { l -> controller.stateOf(l.id)?.isOn == true }
                        if (activeLights.isEmpty()) return@setOnClickListener
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.applyScene(scene, activeLights)
                    }
                }
                val previewColor = when {
                    scene.rgb != null -> 0xFF000000.toInt() or (scene.rgb and 0xFFFFFF)
                    scene.colorTemp != null -> SmartHomeUi.kelvinToColor(scene.colorTemp)
                    else -> null
                }
                if (previewColor != null) {
                    pill.addView(View(activity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(previewColor)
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
                presetPills.add(pill)
                presetsRow.addView(pill)
            }

            // Single 'Edit' entry point to the unified inline Lighting Presets sheet (with live preview on ON lights)
            presetsRow.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_presets_edit_btn)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(accent)
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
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
                    val activeLights = lightMembers.filter { l -> controller.stateOf(l.id)?.isOn == true }
                    SmartHomeUi.showManagePresetsDialog(
                        activity = activity,
                        prefs = prefs,
                        profileId = profileId,
                        initialBrightness = summary.avgBrightness.coerceIn(1, 100),
                        initialColorTemp = summary.avgColorTemp.coerceIn(minCt, maxCt),
                        previewController = controller,
                        previewTargets = activeLights,
                    ) {
                        render(forceRebuild = true)
                    }
                }
            })

            presetScroll.addView(presetsRow)
            card.addView(presetScroll)
        }

        // Dynamic Blinds Controls (only when at least one BLIND is in the group)
        var blindCloseBtn: TextView? = null
        var blindOpenBtn: TextView? = null
        var blindPosBar: SeekBar? = null
        var blindPosLabel: TextView? = null
        if (blindMembers.isNotEmpty()) {
            val blindRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.topMargin = dp(8f) }
            }
            fun groupBlindPill(resId: Int, marginEndDp: Float, onTap: () -> Unit) = TextView(activity).apply {
                text = activity.getString(resId)
                textSize = 12f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.secondaryText)
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 9f * d
                    setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                    if (marginEndDp > 0f) it.marginEnd = dp(marginEndDp)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                }
            }
            blindCloseBtn = groupBlindPill(R.string.ha_blind_close, 6f) { controller.setDevicesPower(blindMembers, false) }
            val stopBtn = groupBlindPill(R.string.ha_blind_stop, 6f) { controller.stopCovers(blindMembers) }
            blindOpenBtn = groupBlindPill(R.string.ha_blind_open, 0f) { controller.setDevicesPower(blindMembers, true) }
            blindRow.addView(blindCloseBtn)
            blindRow.addView(stopBtn)
            blindRow.addView(blindOpenBtn)
            card.addView(blindRow)

            if (posBlinds.isNotEmpty()) {
                val blindDragKey = "grp_blind:${group.id}"
                val posRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = dp(5f) }
                }
                posRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.ha_blinds_short)
                    textSize = 11f
                    setTextColor(theme.secondaryText)
                    layoutParams = LinearLayout.LayoutParams(sliderLabelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                val sb = SeekBar(activity).apply {
                    max = 100
                    progress = 100
                    progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
                    thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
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
                        activeDragKey = blindDragKey
                    }

                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val pct = progress.coerceIn(0, 100)
                        pctTv.text = "$pct%"
                        if (fromUser) {
                            controller.setDevicesPosition(posBlinds, pct, blindDragKey, immediate = false)
                        }
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        val pct = (seekBar?.progress ?: 0).coerceIn(0, 100)
                        activeDragKey = null
                        controller.setDevicesPosition(posBlinds, pct, blindDragKey, immediate = true)
                    }
                })
                posRow.addView(sb)
                posRow.addView(pctTv)
                card.addView(posRow)
                blindPosBar = sb
                blindPosLabel = pctTv
            }
        }

        // Dynamic Ceiling Fan Speed Slider (only when at least one speed-capable FAN is in the group)
        var fanSpeedBar: SeekBar? = null
        var fanSpeedLabel: TextView? = null
        if (speedFans.isNotEmpty()) {
            val fanDragKey = "grp_fan:${group.id}"
            val fanRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.topMargin = dp(6f) }
            }
            fanRow.addView(TextView(activity).apply {
                text = activity.getString(R.string.ha_fan_short)
                textSize = 11f
                setTextColor(theme.secondaryText)
                layoutParams = LinearLayout.LayoutParams(sliderLabelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val sb = SeekBar(activity).apply {
                max = 100
                progress = 50
                progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
                thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
                progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pctTv = TextView(activity).apply {
                text = "50%"
                textSize = 11.5f
                setTextColor(theme.secondaryText)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(dp(44f), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            var activeFanTargets: List<SmartDevice> = emptyList()
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    activeDragKey = fanDragKey
                    activeFanTargets = speedFans.filter { controller.stateOf(it.id)?.isOn == true }
                }

                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = progress.coerceIn(0, 100)
                    pctTv.text = "$pct%"
                    if (fromUser) {
                        val targets = activeFanTargets.ifEmpty {
                            speedFans.filter { controller.stateOf(it.id)?.isOn == true }
                        }
                        if (targets.isNotEmpty()) {
                            controller.setDevicesPosition(targets, pct, fanDragKey, immediate = false)
                        }
                    }
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val pct = (seekBar?.progress ?: 0).coerceIn(0, 100)
                    val targets = activeFanTargets
                    activeFanTargets = emptyList()
                    activeDragKey = null
                    if (targets.isNotEmpty()) {
                        controller.setDevicesPosition(targets, pct, fanDragKey, immediate = true)
                    }
                }
            })
            fanRow.addView(sb)
            fanRow.addView(pctTv)
            card.addView(fanRow)
            fanSpeedBar = sb
            fanSpeedLabel = pctTv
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
            tempSwatch = tempSwatch,
            minCt = minCt,
            maxCt = maxCt,
            blindCloseBtn = blindCloseBtn,
            blindOpenBtn = blindOpenBtn,
            blindPosBar = blindPosBar,
            blindPosLabel = blindPosLabel,
            fanSpeedBar = fanSpeedBar,
            fanSpeedLabel = fanSpeedLabel,
            presetPills = presetPills,
            memberDots = memberDots,
        )
    }

    private fun openGroupSheet(group: SmartGroup) {
        val latestGroup = SmartHomeStore.loadGroups(prefs, profileId).firstOrNull { it.id == group.id } ?: group
        val byId = controller.devices().associateBy { it.id }
        val members = latestGroup.deviceIds.mapNotNull { byId[it] }
        SmartHomeUi.showControlSheet(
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

        val canGroup = device.kind.supportsGroupToggle
        fun openDeviceSheet() {
            val latest = controller.devices().firstOrNull { dvc -> dvc.id == device.id } ?: device
            SmartHomeUi.showControlSheet(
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

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragHandle = if (canGroup) {
            TextView(activity).apply {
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
        } else {
            // Keep consistent left alignment without advertising drag-into-group for Thermostats & Scenes
            View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(4f), dp(36f))
            }
        }

        val icon = ImageView(activity).apply {
            setImageResource(SmartHomeUi.iconResForKind(device.kind))
            val pad = dp(7f)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f)).also {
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
            contentDescription = device.name
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).also {
                it.marginEnd = dp(6f)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                openDeviceSheet()
            }
        }

        topRow.addView(dragHandle)
        topRow.addView(icon)
        topRow.addView(textCol)
        topRow.addView(tuneBtn)

        var powerBtn: ImageButton? = null
        var runBtn: TextView? = null
        var badgeView: TextView? = null
        when (device.kind) {
            SmartDeviceKind.SCENE -> {
                runBtn = TextView(activity).apply {
                    text = activity.getString(R.string.ha_run_btn)
                    textSize = 12.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ColorUtil.contrastText(accent))
                    setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(accent)
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.triggerScene(device)
                        Toast.makeText(activity, activity.getString(R.string.ha_triggered_toast_fmt, device.name), Toast.LENGTH_SHORT).show()
                    }
                }
                topRow.addView(runBtn)
            }
            SmartDeviceKind.CLIMATE, SmartDeviceKind.BLIND -> {
                badgeView = TextView(activity).apply {
                    text = "—"
                    textSize = 12.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.primaryText)
                    setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                }
                topRow.addView(badgeView)
            }
            else -> {
                powerBtn = ImageButton(activity).apply {
                    setImageResource(R.drawable.ic_power)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                    layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.toggleDevice(device)
                    }
                }
                topRow.addView(powerBtn)
            }
        }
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
                progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
                thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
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

        // Blinds: Close / Stop / Open quick row (aligned with 0% Closed -> 100% Open slider below)
        var blindCloseBtn: TextView? = null
        var blindOpenBtn: TextView? = null
        if (device.kind == SmartDeviceKind.BLIND) {
            val blindRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    it.topMargin = dp(8f)
                    it.marginStart = dp(4f)
                }
            }
            fun blindPill(resId: Int, marginEndDp: Float, onTap: () -> Unit) = TextView(activity).apply {
                text = activity.getString(resId)
                textSize = 12f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = 9f * d
                    setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                    if (marginEndDp > 0f) it.marginEnd = dp(marginEndDp)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                }
            }
            blindCloseBtn = blindPill(R.string.ha_blind_close, 6f) { controller.setDevicePower(device, false) }
            val stopBtn = blindPill(R.string.ha_blind_stop, 6f) { controller.stopCover(device) }
            blindOpenBtn = blindPill(R.string.ha_blind_open, 0f) { controller.setDevicePower(device, true) }
            blindRow.addView(blindCloseBtn)
            blindRow.addView(stopBtn)
            blindRow.addView(blindOpenBtn)
            card.addView(blindRow)
        }

        // Cover Position or Fan Speed inline slider
        var positionBar: SeekBar? = null
        var positionLabel: TextView? = null
        if (device.supports(SmartCapability.POSITION) || device.supports(SmartCapability.FAN_SPEED)) {
            val posDragKey = "pos:${device.id}"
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
                max = 100
                progress = 100
                progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
                thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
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
                    activeDragKey = posDragKey
                }

                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = progress.coerceIn(0, 100)
                    pctTv.text = "$pct%"
                    if (fromUser) {
                        controller.setDevicePosition(device, pct, device.id, immediate = false)
                    }
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val pct = (seekBar?.progress ?: 0).coerceIn(0, 100)
                    activeDragKey = null
                    controller.setDevicePosition(device, pct, device.id, immediate = true)
                }
            })
            sliderRow.addView(sb)
            sliderRow.addView(pctTv)
            card.addView(sliderRow)
            positionBar = sb
            positionLabel = pctTv
        }

        // Climate Thermostat inline controls (− / Target Temp / + and quick HVAC modes)
        var climateTargetView: TextView? = null
        val climateModeChips = LinkedHashMap<String, TextView>()
        if (device.supports(SmartCapability.CLIMATE)) {
            val stepRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    it.topMargin = dp(8f)
                    it.marginStart = dp(4f)
                }
            }
            val targetTv = TextView(activity).apply {
                text = "—"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            fun tempStepBtn(label: String, dir: Float) = TextView(activity).apply {
                text = label
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(theme.primaryText)
                background = GradientDrawable().apply {
                    cornerRadius = 9f * d
                    setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(dp(44f), dp(32f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val cur = controller.stateOf(device.id) ?: SmartDeviceState(online = true)
                    val base = cur.targetTemp ?: cur.currentTemp ?: ((cur.minTemp + cur.maxTemp) / 2f)
                    controller.setClimateTargetTemp(device, base + dir * cur.tempStep)
                }
            }
            stepRow.addView(tempStepBtn("−", -1f))
            stepRow.addView(targetTv)
            stepRow.addView(tempStepBtn("+", 1f))
            card.addView(stepRow)
            climateTargetView = targetTv

            val initialModes = controller.stateOf(device.id)?.hvacModes
                ?.takeIf { it.isNotEmpty() }
                ?: listOf("off", "heat", "cool", "auto")
            val modesScroll = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    it.topMargin = dp(7f)
                    it.marginStart = dp(4f)
                }
            }
            val modesRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            initialModes.forEachIndexed { idx, mode ->
                val chip = TextView(activity).apply {
                    text = SmartHomeUi.hvacModeLabel(activity, mode)
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.marginStart = dp(6f) }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.setClimateHvacMode(device, mode)
                    }
                }
                climateModeChips[mode] = chip
                modesRow.addView(chip)
            }
            modesScroll.addView(modesRow)
            card.addView(modesScroll)
        }

        return DeviceCardRefs(
            device = device,
            card = card,
            iconBg = icon,
            status = status,
            powerBtn = powerBtn,
            runBtn = runBtn,
            badgeView = badgeView,
            brightBar = brightBar,
            brightLabel = brightLabel,
            positionBar = positionBar,
            positionLabel = positionLabel,
            blindCloseBtn = blindCloseBtn,
            blindOpenBtn = blindOpenBtn,
            climateTargetView = climateTargetView,
            climateModeChips = climateModeChips,
        )
    }

    fun dismissFloatingDropDock(target: View? = null) {
        val dock = target ?: floatingDropDock ?: return
        if (target == null || floatingDropDock === target) {
            floatingDropDock = null
        }
        dock.animate().cancel()
        (dock.parent as? ViewGroup)?.removeView(dock)
    }

    private fun showFloatingDropDock(payload: DragPayload) {
        dismissFloatingDropDock()
        if (!activity.isAlive()) return
        val mainRoot = activity.findViewById<FrameLayout>(R.id.main_root) ?: return
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = uiAccent(theme)
        val accentFg = ColorUtil.contrastText(accent)
        val removeRed = ColorUtil.dangerText(theme.surfaceBg)
        val groups = SmartHomeStore.loadGroups(prefs, profileId)

        // On Android 15+ (API 35+), SystemBars.applyTo() already pads mainRoot for system bars and
        // display cutouts; only add raw window insets when mainRoot isn't already padded.
        val sysInsets = ViewCompat.getRootWindowInsets(mainRoot)
            ?.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
        val topInset = if (mainRoot.paddingTop > 0) 0 else (sysInsets?.top?.takeIf { it > 0 } ?: dp(28f))
        val leftInset = if (mainRoot.paddingLeft > 0) 0 else (sysInsets?.left ?: 0)
        val rightInset = if (mainRoot.paddingRight > 0) 0 else (sysInsets?.right ?: 0)

        val dock = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 16f * d
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = 16f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1.5f), accent)
            }
        }

        dock.addView(TextView(activity).apply {
            text = activity.getString(
                if (payload.sourceGroupId != null) R.string.lights_drop_dock_move_fmt else R.string.lights_drop_dock_title_fmt,
                payload.deviceName,
            )
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.secondaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }
        })

        val pillsWrap = WrapLayout(activity).apply {
            hGapPx = dp(8f)
            vGapPx = dp(8f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        // If dragged from a group chip, offer a direct "Remove from <Group>" pill
        if (payload.sourceGroupId != null) {
            val srcName = payload.sourceGroupName ?: activity.getString(R.string.lights_group_fallback)
            val removePill = TextView(activity).apply {
                text = activity.getString(R.string.lights_drop_dock_remove_fmt, srcName)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(removeRed)
                setPadding(dp(13f), dp(9f), dp(13f), dp(9f))
                background = GradientDrawable().apply {
                    cornerRadius = 11f * d
                    setColor(ColorUtil.withAlpha(removeRed, 0x18))
                    setStroke(dp(1.5f), removeRed)
                }
            }
            removePill.setOnDragListener { v, event ->
                val p = event.localState as? DragPayload ?: return@setOnDragListener false
                val srcId = p.sourceGroupId ?: return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        removePill.setTextColor(ColorUtil.contrastText(removeRed))
                        updateRoundedBg(removePill, 11f * d, removeRed, dp(1.5f), removeRed)
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        removePill.setTextColor(removeRed)
                        updateRoundedBg(removePill, 11f * d, ColorUtil.withAlpha(removeRed, 0x18), dp(1.5f), removeRed)
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        if (SmartHomeStore.removeDeviceFromGroup(prefs, profileId, srcId, p.deviceId)) {
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.lights_removed_from_group_fmt, p.deviceName, srcName),
                                Toast.LENGTH_SHORT,
                            ).show()
                            root.post { if (activity.isAlive()) render(forceRebuild = true) }
                        }
                        true
                    }
                    else -> false
                }
            }
            pillsWrap.addView(removePill)
        }

        // One pill per target group (groups the device is already in are shown muted with ✓)
        for (g in groups) {
            if (g.id == payload.sourceGroupId) continue
            val alreadyIn = payload.deviceId in g.deviceIds
            val pill = TextView(activity).apply {
                text = if (alreadyIn) "✓  ${g.name}" else g.name
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (alreadyIn) ColorUtil.withAlpha(theme.secondaryText, 0xAA) else theme.primaryText)
                setPadding(dp(13f), dp(9f), dp(13f), dp(9f))
                background = GradientDrawable().apply {
                    cornerRadius = 11f * d
                    setColor(if (alreadyIn) ColorUtil.withAlpha(theme.windowBg, 0x70) else theme.windowBg)
                    setStroke(dp(1f), if (alreadyIn) theme.divider else theme.btnGhostBorder)
                }
            }
            if (!alreadyIn) {
                pill.setOnDragListener { v, event ->
                    val p = event.localState as? DragPayload ?: return@setOnDragListener false
                    when (event.action) {
                        DragEvent.ACTION_DRAG_STARTED -> true
                        DragEvent.ACTION_DRAG_ENTERED -> {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            pill.setTextColor(accentFg)
                            updateRoundedBg(pill, 11f * d, accent, dp(1.5f), accent)
                            true
                        }
                        DragEvent.ACTION_DRAG_EXITED -> {
                            pill.setTextColor(theme.primaryText)
                            updateRoundedBg(pill, 11f * d, theme.windowBg, dp(1f), theme.btnGhostBorder)
                            true
                        }
                        DragEvent.ACTION_DROP -> {
                            val changed = if (p.sourceGroupId != null) {
                                SmartHomeStore.moveDeviceBetweenGroups(prefs, profileId, p.sourceGroupId, g.id, p.deviceId)
                            } else {
                                SmartHomeStore.addDeviceToGroup(prefs, profileId, g.id, p.deviceId)
                            }
                            if (changed) {
                                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                val msgRes = if (p.sourceGroupId != null) {
                                    R.string.lights_moved_to_group_fmt
                                } else {
                                    R.string.lights_added_to_group_fmt
                                }
                                Toast.makeText(
                                    activity,
                                    activity.getString(msgRes, p.deviceName, g.name),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                root.post { if (activity.isAlive()) render(forceRebuild = true) }
                            }
                            true
                        }
                        else -> false
                    }
                }
            }
            pillsWrap.addView(pill)
        }

        // "+ New Group" drop pill — creates a group with the dragged device (moving out of source group if applicable)
        val newGroupPill = TextView(activity).apply {
            text = activity.getString(R.string.lights_new_group_btn)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding(dp(13f), dp(9f), dp(13f), dp(9f))
            background = GradientDrawable().apply {
                cornerRadius = 11f * d
                setColor(ColorUtil.withAlpha(theme.windowBg, 0x99))
                setStroke(dp(1f), accent, dp(5f).toFloat(), dp(3f).toFloat())
            }
        }
        newGroupPill.setOnDragListener { v, event ->
            val p = event.localState as? DragPayload ?: return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    newGroupPill.setTextColor(accentFg)
                    updateRoundedBg(newGroupPill, 11f * d, accent, dp(1.5f), accent)
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    newGroupPill.setTextColor(accent)
                    newGroupPill.background = GradientDrawable().apply {
                        cornerRadius = 11f * d
                        setColor(ColorUtil.withAlpha(theme.windowBg, 0x99))
                        setStroke(dp(1f), accent, dp(5f).toFloat(), dp(3f).toFloat())
                    }
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    root.post {
                        if (!activity.isAlive()) return@post
                        SmartHomeUi.showGroupEditorDialog(
                            activity = activity,
                            prefs = prefs,
                            profileId = profileId,
                            existing = null,
                            preselectedDeviceIds = listOf(p.deviceId),
                        ) {
                            if (p.sourceGroupId != null) {
                                SmartHomeStore.removeDeviceFromGroup(prefs, profileId, p.sourceGroupId, p.deviceId)
                            }
                            if (activity.isAlive()) render(forceRebuild = true)
                        }
                    }
                    true
                }
                else -> false
            }
        }
        pillsWrap.addView(newGroupPill)
        dock.addView(pillsWrap)

        // Ensure this specific dock cleans itself up AFTER ViewGroup.dispatchDragEvent finishes
        // iterating mChildrenInterestedInDrag (never clobbering a newer dock from a rapid second drag).
        dock.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENDED -> {
                    dock.alpha = 0f
                    root.post { dismissFloatingDropDock(dock) }
                    true
                }
                else -> false
            }
        }

        val dockLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP,
        ).apply {
            topMargin = topInset + dp(8f)
            leftMargin = leftInset + dp(12f)
            rightMargin = rightInset + dp(12f)
        }
        mainRoot.addView(dock, dockLp)
        floatingDropDock = dock

        // Synchronously measure & layout before startDragAndDrop so drop targets have live hit rects immediately
        if (mainRoot.width > 0) {
            val availW = (mainRoot.width - dockLp.leftMargin - dockLp.rightMargin).coerceAtLeast(0)
            val maxDockH = ((mainRoot.height - dockLp.topMargin) * 0.45f).toInt().coerceAtLeast(dp(120f))
            dock.measure(
                View.MeasureSpec.makeMeasureSpec(availW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxDockH, View.MeasureSpec.AT_MOST),
            )
            dock.layout(
                dockLp.leftMargin,
                dockLp.topMargin,
                dockLp.leftMargin + dock.measuredWidth,
                dockLp.topMargin + dock.measuredHeight,
            )
        }
        dock.alpha = 0f
        dock.translationY = -dp(12f).toFloat()
        dock.animate().alpha(1f).translationY(0f).setDuration(140L).start()
    }

    private fun buildDragShadow(payload: DragPayload): View.DragShadowBuilder {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = uiAccent(theme)
        val shadowPill = TextView(activity).apply {
            text = "≡  ${payload.deviceName}"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(220f)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            background = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1.5f), accent)
            }
        }
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        shadowPill.measure(spec, spec)
        shadowPill.layout(0, 0, shadowPill.measuredWidth, shadowPill.measuredHeight)
        return View.DragShadowBuilder(shadowPill)
    }

    private fun startLightDrag(view: View, payload: DragPayload) {
        showFloatingDropDock(payload)
        val clip = ClipData.newPlainText("smart_light", payload.deviceId)
        val shadow = buildDragShadow(payload)
        val started = view.startDragAndDrop(clip, shadow, payload, 0)
        if (!started) {
            dismissFloatingDropDock()
        }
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
        gd.setStroke(strokeWidthPx, strokeColor)
    }

    private fun updateOvalBg(view: View, fillColor: Int) {
        val gd = (view.background as? GradientDrawable)?.mutate() as? GradientDrawable
            ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { view.background = it }
        gd.shape = GradientDrawable.OVAL
        gd.setColor(fillColor)
    }

    private fun updateLiveStates(devices: List<SmartDevice>) {
        val theme = ThemeManager.getActiveTheme(activity)
        val trackColor = SmartHomeUi.mutedTrackColor(activity, theme)
        val thumbColor = SmartHomeUi.mutedThumbColor(activity, theme)
        val states = controller.statesSnapshot()
        val byId = devices.associateBy { it.id }

        val allTargets = controller.allPowerTargets(devices)
        val anyOn = allTargets.any { states[it.id]?.isOn == true }
        val onBorder = theme.btnGhostBorderPressed
        val stroke1 = dp(1f)
        val accent = uiAccent(theme)
        val masterColor = if (allTargets.any { it.kind == SmartDeviceKind.LIGHT }) SmartHomeUi.SOFT_BULB_WARM else accent

        // Neutral card surfaces on All On / All Off (only icon & border indicate active state)
        val allOnTint = if (anyOn) masterColor else theme.secondaryText
        allOnBtn?.apply {
            setTextColor(if (anyOn) theme.primaryText else theme.secondaryText)
            SmartHomeUi.attachLeadingIcon(this, R.drawable.ic_power, dp(16f), allOnTint, dp(6f))
            updateRoundedBg(this, 12f * d, theme.surfaceBg, stroke1, if (anyOn) onBorder else theme.btnGhostBorder)
        }
        val allOffActive = !anyOn && allTargets.isNotEmpty()
        allOffBtn?.apply {
            setTextColor(if (allOffActive) theme.primaryText else theme.secondaryText)
            SmartHomeUi.attachLeadingIcon(this, R.drawable.ic_power, dp(16f), ColorUtil.withAlpha(theme.secondaryText, if (allOffActive) 0xDD else 0x88), dp(6f))
            updateRoundedBg(this, 12f * d, theme.surfaceBg, stroke1, if (allOffActive) onBorder else theme.btnGhostBorder)
        }

        // Update group cards in place (keep neutral surfaceBg — high-contrast power button carries On/Off state)
        for (ref in groupCards) {
            val summary = SmartHomeStore.computeGroupSummary(ref.group, byId, states)
            val membersInGroup = ref.group.deviceIds.mapNotNull { byId[it] }
            val anyBrightOn = membersInGroup.any { it.supports(SmartCapability.BRIGHTNESS) && states[it.id]?.isOn == true }
            val anyCtOn = membersInGroup.any { it.supports(SmartCapability.COLOR_TEMP) && states[it.id]?.isOn == true }
            val isOn = summary.anyOn
            val hasBright = ref.brightBar != null
            val groupColor = if (hasBright) SmartHomeUi.SOFT_BULB_WARM else accent
            updateRoundedBg(ref.card, 14f * d, theme.surfaceBg, stroke1, if (isOn) onBorder else theme.btnGhostBorder)
            updateOvalBg(ref.dot, if (isOn) groupColor else ColorUtil.withAlpha(theme.secondaryText, 0x45))
            ref.status.setTextColor(theme.secondaryText)
            ref.status.text = when {
                summary.totalCount == 0 -> activity.getString(R.string.lights_group_empty)
                isOn && summary.onCount == summary.totalCount && anyBrightOn -> activity.getString(R.string.lights_group_all_on_fmt, summary.avgBrightness)
                isOn && summary.onCount == summary.totalCount -> activity.getString(R.string.lights_group_all_on_plain)
                isOn && anyBrightOn -> activity.getString(R.string.lights_group_some_on_fmt, summary.onCount, summary.totalCount, summary.avgBrightness)
                isOn -> activity.getString(R.string.lights_group_some_on_plain_fmt, summary.onCount, summary.totalCount)
                else -> activity.resources.getQuantityString(R.plurals.lights_group_off_count, summary.totalCount, summary.totalCount)
            }
            SmartHomeUi.stylePowerButton(ref.powerBtn, isOn, activity, theme, d, activeColor = groupColor)

            val brightKey = "grp_b:${ref.group.id}"
            if (ref.brightBar != null && activeDragKey != brightKey) {
                val pct = summary.avgBrightness.coerceIn(1, 100)
                ref.brightBar.isEnabled = anyBrightOn
                ref.brightBar.progress = pct - 1
                ref.brightBar.alpha = if (anyBrightOn) 1f else 0.45f
                ref.brightBar.progressTintList = ColorStateList.valueOf(trackColor)
                ref.brightBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                ref.brightBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                ref.brightLabel?.text = "$pct%"
                ref.brightLabel?.alpha = if (anyBrightOn) 1f else 0.45f
            }

            val tempKey = "grp_ct:${ref.group.id}"
            if (ref.tempBar != null && activeDragKey != tempKey) {
                val ct = summary.avgColorTemp.coerceIn(ref.minCt, ref.maxCt)
                ref.tempBar.isEnabled = anyCtOn
                ref.tempBar.progress = (ct - ref.minCt) / 100
                ref.tempBar.alpha = if (anyCtOn) 1f else 0.45f
                SmartHomeUi.updateColorTempThumb(ref.tempBar, ct, d, theme)
                ref.tempSwatch?.let { dotView ->
                    SmartHomeUi.updateKelvinSwatch(dotView, ct, d, theme)
                    dotView.alpha = if (anyCtOn) 1f else 0.45f
                }
                ref.tempLabel?.text = "${ct}K"
                ref.tempLabel?.alpha = if (anyCtOn) 1f else 0.45f
            }

            for (pill in ref.presetPills) {
                pill.isEnabled = summary.anyLightOn
                pill.alpha = if (summary.anyLightOn) 1f else 0.45f
            }

            if (ref.blindCloseBtn != null && ref.blindOpenBtn != null) {
                fun styleGroupBlindBtn(btn: TextView, active: Boolean) {
                    btn.setTextColor(if (active) theme.primaryText else theme.secondaryText)
                    updateRoundedBg(
                        btn,
                        9f * d,
                        if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.25f) else ColorUtil.withAlpha(theme.windowBg, 0xCC),
                        stroke1,
                        if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.60f) else theme.btnGhostBorder,
                    )
                }
                styleGroupBlindBtn(ref.blindCloseBtn, summary.allBlindsClosed)
                styleGroupBlindBtn(ref.blindOpenBtn, summary.allBlindsOpen)
            }

            val blindDragKey = "grp_blind:${ref.group.id}"
            if (ref.blindPosBar != null && activeDragKey != blindDragKey) {
                val pct = summary.avgBlindPosition.coerceIn(0, 100)
                ref.blindPosBar.progress = pct
                ref.blindPosBar.alpha = if (summary.anyBlindOpen) 1f else 0.45f
                ref.blindPosBar.progressTintList = ColorStateList.valueOf(trackColor)
                ref.blindPosBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                ref.blindPosBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                ref.blindPosLabel?.text = "$pct%"
                ref.blindPosLabel?.alpha = if (summary.anyBlindOpen) 1f else 0.45f
            }

            val fanDragKey = "grp_fan:${ref.group.id}"
            if (ref.fanSpeedBar != null && activeDragKey != fanDragKey) {
                val pct = summary.avgFanSpeed.coerceIn(0, 100)
                ref.fanSpeedBar.isEnabled = summary.anyFanOn
                ref.fanSpeedBar.progress = pct
                ref.fanSpeedBar.alpha = if (summary.anyFanOn) 1f else 0.45f
                ref.fanSpeedBar.progressTintList = ColorStateList.valueOf(trackColor)
                ref.fanSpeedBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                ref.fanSpeedBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                ref.fanSpeedLabel?.text = "$pct%"
                ref.fanSpeedLabel?.alpha = if (summary.anyFanOn) 1f else 0.45f
            }

            for ((devId, mDot) in ref.memberDots) {
                val mOn = states[devId]?.isOn == true
                updateOvalBg(mDot, if (mOn) groupColor else ColorUtil.withAlpha(theme.secondaryText, 0x45))
            }
        }

        // Update device cards in place (keep neutral surfaceBg — solid-vs-hollow power button & icon tint show state)
        for (ref in deviceCards) {
            val st = states[ref.device.id]
            val isOn = st?.isOn == true
            val online = st?.online == true
            val activeStateColor = when (ref.device.kind) {
                SmartDeviceKind.LIGHT -> when {
                    st?.colorMode == SmartDeviceState.COLOR_MODE_RGB -> (0xFF000000.toInt() or (st.rgb and 0xFFFFFF))
                    else -> SmartHomeUi.SOFT_BULB_WARM
                }
                SmartDeviceKind.CLIMATE -> when (st?.hvacMode?.lowercase()) {
                    "heat" -> SmartHomeUi.HEAT_ORANGE
                    "cool" -> SmartHomeUi.COOL_BLUE
                    else -> accent
                }
                else -> accent
            }
            val iconTint = when {
                ref.device.kind == SmartDeviceKind.SCENE -> accent
                isOn -> activeStateColor
                else -> ColorUtil.withAlpha(theme.secondaryText, 0x99)
            }
            val devTrack = when {
                ref.device.kind == SmartDeviceKind.LIGHT && isOn && st.colorMode == SmartDeviceState.COLOR_MODE_RGB ->
                    ColorUtil.mix(theme.surfaceBg, 0xFF000000.toInt() or (st.rgb and 0xFFFFFF), 0.65f)
                else -> trackColor
            }
            val devThumb = when {
                ref.device.kind == SmartDeviceKind.LIGHT && isOn && st.colorMode == SmartDeviceState.COLOR_MODE_RGB ->
                    ColorUtil.mix(theme.surfaceBg, 0xFF000000.toInt() or (st.rgb and 0xFFFFFF), 0.80f)
                else -> thumbColor
            }

            updateRoundedBg(ref.card, 14f * d, theme.surfaceBg, stroke1, if (isOn) onBorder else theme.btnGhostBorder)
            ref.iconBg.imageTintList = ColorStateList.valueOf(iconTint)
            updateRoundedBg(ref.iconBg, 10f * d, ColorUtil.withAlpha(iconTint, if (isOn || ref.device.kind == SmartDeviceKind.SCENE) 0x26 else 0x10))
            ref.status.setTextColor(theme.secondaryText)
            ref.status.text = when {
                st == null -> activity.getString(R.string.lights_status_checking_fmt, ref.device.host)
                !online -> activity.getString(R.string.lights_status_offline_fmt, ref.device.host)
                ref.device.kind == SmartDeviceKind.SCENE -> activity.getString(R.string.ha_scene_ready)
                ref.device.kind == SmartDeviceKind.BLIND -> when {
                    !isOn -> activity.getString(R.string.ha_blind_closed)
                    ref.device.supports(SmartCapability.POSITION) -> activity.getString(R.string.ha_blind_open_pct_fmt, st.position)
                    else -> activity.getString(R.string.ha_blind_open)
                }
                ref.device.kind == SmartDeviceKind.FAN -> when {
                    isOn && ref.device.supports(SmartCapability.FAN_SPEED) -> activity.getString(R.string.ha_fan_speed_fmt, st.position)
                    isOn -> activity.getString(R.string.common_on)
                    else -> activity.getString(R.string.common_off)
                }
                ref.device.kind == SmartDeviceKind.CLIMATE -> {
                    val modeLabel = SmartHomeUi.hvacModeLabel(activity, st.hvacMode.ifEmpty { "off" })
                    val curStr = st.currentTemp?.let { SmartHomeUi.formatTemp(it, st.tempUnit) }
                    val tgtStr = st.targetTemp?.let { SmartHomeUi.formatTemp(it, st.tempUnit) }
                    when {
                        curStr != null && tgtStr != null && st.hvacMode != "off" ->
                            activity.getString(R.string.ha_climate_status_fmt, modeLabel, curStr, tgtStr)
                        curStr != null -> activity.getString(R.string.ha_climate_status_cur_fmt, modeLabel, curStr)
                        tgtStr != null -> activity.getString(R.string.ha_climate_status_cur_fmt, modeLabel, tgtStr)
                        else -> modeLabel
                    }
                }
                isOn && ref.device.supports(SmartCapability.BRIGHTNESS) -> activity.getString(R.string.lights_status_on_bright_fmt, st.brightness)
                isOn -> activity.getString(R.string.common_on)
                else -> activity.getString(R.string.common_off)
            }
            ref.powerBtn?.let { SmartHomeUi.stylePowerButton(it, isOn, activity, theme, d, activeColor = activeStateColor) }

            if (ref.badgeView != null) {
                val badgeText = when (ref.device.kind) {
                    SmartDeviceKind.CLIMATE -> st?.currentTemp?.let { SmartHomeUi.formatTemp(it, st.tempUnit) }
                        ?: SmartHomeUi.hvacModeLabel(activity, st?.hvacMode?.ifEmpty { "off" } ?: "off")
                    SmartDeviceKind.BLIND -> when {
                        !isOn -> activity.getString(R.string.ha_blind_closed)
                        ref.device.supports(SmartCapability.POSITION) -> "${st.position}%"
                        else -> activity.getString(R.string.ha_blind_open)
                    }
                    else -> ""
                }
                ref.badgeView.text = badgeText
                ref.badgeView.setTextColor(if (isOn) ColorUtil.contrastText(activeStateColor) else theme.secondaryText)
                updateRoundedBg(
                    ref.badgeView,
                    9f * d,
                    if (isOn) activeStateColor else ColorUtil.withAlpha(theme.secondaryText, 0x16),
                    if (isOn) 0 else stroke1,
                    if (isOn) 0 else theme.btnGhostBorder,
                )
            }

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

            val posDragKey = "pos:${ref.device.id}"
            val currentPos = (st?.position ?: if (isOn) 100 else 0).coerceIn(0, 100)
            if (ref.positionBar != null && activeDragKey != posDragKey) {
                ref.positionBar.progress = currentPos
                ref.positionBar.alpha = if (isOn) 1f else 0.45f
                ref.positionBar.progressTintList = ColorStateList.valueOf(trackColor)
                ref.positionBar.thumbTintList = ColorStateList.valueOf(thumbColor)
                ref.positionBar.progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
                ref.positionLabel?.text = "$currentPos%"
                ref.positionLabel?.alpha = if (isOn) 1f else 0.45f
            }
            if (ref.blindCloseBtn != null && ref.blindOpenBtn != null) {
                val atClosed = !isOn || (ref.device.supports(SmartCapability.POSITION) && currentPos == 0)
                val atOpen = isOn && (!ref.device.supports(SmartCapability.POSITION) || currentPos >= 100)
                fun styleBlindBtn(btn: TextView, active: Boolean) {
                    btn.setTextColor(if (active) theme.primaryText else theme.secondaryText)
                    updateRoundedBg(
                        btn,
                        9f * d,
                        if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.25f) else ColorUtil.withAlpha(theme.windowBg, 0xCC),
                        stroke1,
                        if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.60f) else theme.btnGhostBorder,
                    )
                }
                styleBlindBtn(ref.blindCloseBtn, atClosed)
                styleBlindBtn(ref.blindOpenBtn, atOpen)
            }

            if (ref.climateTargetView != null) {
                val tgt = st?.targetTemp ?: st?.currentTemp
                val unit = st?.tempUnit ?: "°C"
                ref.climateTargetView.text = if (tgt != null) SmartHomeUi.formatTemp(tgt, unit) else "—"
                ref.climateTargetView.alpha = if (st?.hvacMode == "off") 0.55f else 1f
            }

            if (ref.climateModeChips.isNotEmpty()) {
                val activeMode = st?.hvacMode?.lowercase().orEmpty()
                for ((mode, chip) in ref.climateModeChips) {
                    val sel = mode == activeMode
                    val tint = when (mode) {
                        "heat" -> SmartHomeUi.HEAT_ORANGE
                        "cool" -> SmartHomeUi.COOL_BLUE
                        else -> accent
                    }
                    chip.setTextColor(if (sel) theme.primaryText else theme.secondaryText)
                    updateRoundedBg(
                        chip,
                        9f * d,
                        if (sel) ColorUtil.mix(theme.surfaceBg, tint, 0.28f) else ColorUtil.withAlpha(theme.windowBg, 0xCC),
                        stroke1,
                        if (sel) ColorUtil.mix(theme.surfaceBg, tint, 0.65f) else theme.btnGhostBorder,
                    )
                }
            }
        }
    }
}
