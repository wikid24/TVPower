package com.nic.lgpower.ui.settings

import com.nic.lgpower.ui.display
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.nic.lgpower.R
import com.nic.lgpower.ui.gestures.AirMouseEngine
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.webos.WakeAction
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.gestures.AirMouseController
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.dpf
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import com.nic.lgpower.ui.views.showPickerSheet

/**
 * Single source of truth for binding and refreshing `R.layout.layout_settings_controls`
 * (Controls & Gestures), shared between [SettingsActivity] and post-pairing Quick Setup.
 */
internal class DeviceControlsBinder(
    private val activity: Activity,
    root: View,
    private val prefs: SharedPreferences,
    private val getDevice: () -> TvStore.Tv?,
    private val onWakeActionClick: ((TvStore.Tv) -> Unit)? = null,
    private val onChanged: () -> Unit = {},
    private val onNavPadChanged: (() -> Unit)? = null,
    private val onAirMouseChanged: ((Boolean) -> Unit)? = null,
) {
    private val tvSectionNav: TextView? = root.findViewById(R.id.tv_section_controls)
    private val groupControls: ViewGroup = root.findViewById(R.id.group_controls)
    private val tvSectionSliders: TextView? = root.findViewById(R.id.tv_section_controls_sliders)
    private val groupSliders: ViewGroup = root.findViewById(R.id.group_controls_sliders)
    private val tvSectionButtons: TextView? = root.findViewById(R.id.tv_section_controls_buttons)
    private val groupButtons: ViewGroup = root.findViewById(R.id.group_controls_buttons)
    private val tvSectionPower: TextView? = root.findViewById(R.id.tv_section_controls_power)
    private val groupPower: ViewGroup = root.findViewById(R.id.group_controls_power)
    private val rowChannelPill: View = root.findViewById(R.id.row_channel_pill)
    private val switchChannelPill: Switch = root.findViewById(R.id.switch_channel_pill)
    private val rowDefaultNavPad: View = root.findViewById(R.id.row_pad_instead_of_dpad)
    private val tvDefaultNavPad: TextView = root.findViewById(R.id.tv_default_nav_pad_value)
    private val rowFullscreenTouchpad: View = root.findViewById(R.id.row_fullscreen_touchpad)
    private val switchFullscreenTouchpad: Switch = root.findViewById(R.id.switch_fullscreen_touchpad)
    private val rowScrollWheel: View? = root.findViewById(R.id.row_scroll_wheel)
    private val tvScrollWheel: TextView? = root.findViewById(R.id.tv_scroll_wheel_value)
    private val rowTouchpadHaptic: View = root.findViewById(R.id.row_touchpad_haptic)
    private val switchTouchpadHaptic: Switch = root.findViewById(R.id.switch_touchpad_haptic)
    private val rowShowAirMouse: View = root.findViewById(R.id.row_show_air_mouse)
    private val switchShowAirMouse: Switch = root.findViewById(R.id.switch_show_air_mouse)
    private val rowAirMouseSens: View = root.findViewById(R.id.row_air_mouse_sensitivity)
    private val tvAirMouseSens: TextView = root.findViewById(R.id.tv_air_mouse_sensitivity_value)
    private val rowAirMouseClickSize: View? = root.findViewById(R.id.row_air_mouse_click_size)
    private val tvAirMouseClickSize: TextView? = root.findViewById(R.id.tv_air_mouse_click_size_value)
    private val rowSwipePadHaptic: View = root.findViewById(R.id.row_swipe_pad_haptic)
    private val switchSwipePadHaptic: Switch = root.findViewById(R.id.switch_swipe_pad_haptic)
    private val rowShowVolume: View = root.findViewById(R.id.row_show_volume_buttons)
    private val switchShowVolume: Switch = root.findViewById(R.id.switch_show_volume_buttons)
    private val rowVolumeSwipe: View = root.findViewById(R.id.row_volume_swipe)
    private val switchVolumeSwipe: Switch = root.findViewById(R.id.switch_volume_swipe)
    private val rowVolumeTarget: View? = root.findViewById(R.id.row_volume_target)
    private val tvVolumeTarget: TextView? = root.findViewById(R.id.tv_volume_target_value)
    private val rowShowChannel: View = root.findViewById(R.id.row_show_channel_buttons)
    private val switchShowChannel: Switch = root.findViewById(R.id.switch_show_channel_buttons)
    private val rowShowBrightness: View = root.findViewById(R.id.row_show_brightness_slider)
    private val switchShowBrightness: Switch = root.findViewById(R.id.switch_show_brightness_slider)
    private val rowBrightnessSwipe: View = root.findViewById(R.id.row_brightness_swipe)
    private val switchBrightnessSwipe: Switch = root.findViewById(R.id.switch_brightness_swipe)
    private val rowExtraButtons: View = root.findViewById(R.id.row_extra_buttons)
    private val tvExtraButtons: TextView = root.findViewById(R.id.tv_extra_buttons_value)
    private val rowWakeAction: View = root.findViewById(R.id.row_wake_action)
    private val tvWakeAction: TextView = root.findViewById(R.id.tv_wake_action)

    private var binding = false

    init {
        listOf(
            switchChannelPill,
            switchFullscreenTouchpad,
            switchTouchpadHaptic,
            switchShowAirMouse,
            switchSwipePadHaptic,
            switchShowVolume,
            switchVolumeSwipe,
            switchShowChannel,
            switchShowBrightness,
            switchBrightnessSwipe,
        ).forEach { activity.makeRowToggle(it) }

        switchChannelPill.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            RightPill.set(prefs, if (checked) RightPill.CHANNEL else RightPill.BRIGHTNESS, dev.id)
            refreshBrightnessRows(dev)
            onChanged()
        }

        rowDefaultNavPad.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            val caps = DeviceCapabilities.forDevice(dev)
            val isPcCouch = TvStore.isPc(dev) && PcModePrefs.isCouchMode(prefs, dev.id)
            val hasTouchpad = isPcCouch || (!TvStore.isPc(dev) && caps.supportsPointerTouchpad)
            val options = buildList {
                add(QuickAccessPrefs.PadStartMode.DPAD)
                if (hasTouchpad) add(QuickAccessPrefs.PadStartMode.TOUCHPAD)
                add(QuickAccessPrefs.PadStartMode.SWIPE)
            }
            val current = QuickAccessPrefs.getInAppPreferredPadMode(prefs, dev)
            val items = options.map { mode ->
                Triple(mode.id, QuickAccessPrefs.padModeFullLabel(activity, mode, caps), mode == current)
            }
            activity.showPickerSheet(activity.getString(R.string.settings_default_nav_pad), items) { id ->
                QuickAccessPrefs.setInAppPreferredPadMode(prefs, dev.id, QuickAccessPrefs.PadStartMode.fromId(id))
                refreshNavPadAndTouchpadRows(dev)
                onNavPadChanged?.invoke()
                onChanged()
            }
        }

        switchFullscreenTouchpad.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, checked)
            onChanged()
        }

        rowScrollWheel?.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            val cur = AirMouseEngine.getScrollWheelSide(prefs, dev.id, dev.type)
            val items = AirMouseEngine.ScrollWheelSide.entries.map { side ->
                Triple(side.key, activity.getString(side.shortLabelRes), side == cur)
            }
            activity.showPickerSheet(activity.getString(R.string.settings_scroll_wheel), items) { picked ->
                val chosen = AirMouseEngine.ScrollWheelSide.fromKey(picked)
                AirMouseEngine.setScrollWheelSide(prefs, dev.id, chosen)
                tvScrollWheel?.text = activity.getString(chosen.shortLabelRes)
                onChanged()
            }
        }

        switchTouchpadHaptic.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_TOUCHPAD_HAPTIC, checked)
            onChanged()
        }

        switchShowAirMouse.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            AirMouseEngine.setEnabled(prefs, dev.id, checked)
            refreshAirMouseRows(dev, checked)
            onAirMouseChanged?.invoke(checked)
            onChanged()
        }

        rowAirMouseSens.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            val cur = AirMouseEngine.getSensitivity(prefs, dev.id)
            val items = AirMouseEngine.SENSITIVITY_PRESETS.map { preset ->
                Triple(preset.multiplier.toString(), activity.getString(preset.labelRes), kotlin.math.abs(preset.multiplier - cur) < 0.05f)
            }
            activity.showPickerSheet(activity.getString(R.string.settings_air_mouse_sensitivity), items) { picked ->
                picked.toFloatOrNull()?.let { v ->
                    AirMouseEngine.setSensitivity(prefs, dev.id, v)
                    tvAirMouseSens.text = AirMouseEngine.sensitivityLabel(activity, v)
                    onChanged()
                }
            }
        }

        rowAirMouseClickSize?.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            val cur = AirMouseEngine.getClickButtonSize(prefs, dev.id)
            val items = AirMouseEngine.ClickButtonSize.entries.map { preset ->
                Triple(preset.key, activity.getString(preset.labelRes), preset == cur)
            }
            activity.showPickerSheet(activity.getString(R.string.settings_air_mouse_click_size), items) { picked ->
                val chosen = AirMouseEngine.ClickButtonSize.fromKey(picked)
                AirMouseEngine.setClickButtonSize(prefs, dev.id, chosen)
                tvAirMouseClickSize?.text = AirMouseEngine.clickButtonSizeLabel(activity, chosen)
                onChanged()
            }
        }

        switchSwipePadHaptic.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, checked)
            onChanged()
        }

        switchShowVolume.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, checked)
            rowVolumeSwipe.visibility = if (checked) View.VISIBLE else View.GONE
            syncSectionGroup(tvSectionSliders, groupSliders)
            onChanged()
        }

        switchVolumeSwipe.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_VOLUME_SWIPE, checked)
            onChanged()
        }

        rowVolumeTarget?.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            val targets = com.nic.lgpower.devices.common.VolumeTargetLink.eligibleTargets(prefs, dev.id)
            val currentId = com.nic.lgpower.devices.common.VolumeTargetLink.getTargetId(prefs, dev.id)
            val items = buildList {
                add(Triple("", activity.getString(R.string.settings_volume_target_default), currentId == null))
                targets.forEach { t -> add(Triple(t.id, t.name, t.id == currentId)) }
            }
            activity.showPickerSheet(activity.getString(R.string.settings_volume_target), items) { picked ->
                com.nic.lgpower.devices.common.VolumeTargetLink.setTargetId(prefs, dev.id, picked.ifBlank { null })
                refreshVolumeTargetRow(dev)
                onChanged()
            }
        }

        switchShowChannel.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, checked)
            onChanged()
        }

        switchShowBrightness.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, checked)
            refreshBrightnessRows(dev)
            onChanged()
        }

        switchBrightnessSwipe.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            val dev = getDevice() ?: return@setOnCheckedChangeListener
            TvStore.setDevBoolFor(prefs, dev.id, RemotePrefs.PREF_BRIGHTNESS_SWIPE, checked)
            onChanged()
        }

        rowWakeAction.setOnClickListener {
            val dev = getDevice() ?: return@setOnClickListener
            onWakeActionClick?.invoke(dev)
        }
    }

    fun refreshWakeActionLabel() {
        val dev = getDevice()
        tvWakeAction.text = WakeAction.get(prefs, dev?.id).display(activity)
    }

    fun refreshAirMouseFromExternal(enabled: Boolean) {
        val dev = getDevice() ?: return
        binding = true
        try {
            if (switchShowAirMouse.isChecked != enabled) switchShowAirMouse.isChecked = enabled
            tvAirMouseSens.text = AirMouseEngine.sensitivityLabel(activity, AirMouseEngine.getSensitivity(prefs, dev.id))
            tvAirMouseClickSize?.text = AirMouseEngine.clickButtonSizeLabel(activity, AirMouseEngine.getClickButtonSize(prefs, dev.id))
            refreshAirMouseRows(dev, enabled)
        } finally {
            binding = false
        }
    }

    fun refresh() {
        val dev = getDevice() ?: return
        val caps = DeviceCapabilities.forDevice(dev)
        val isPc = TvStore.isPc(dev)
        val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, dev.id)
        val isLgTv = TvStore.isLgTv(dev)
        val isSmartHome = TvStore.isSmartHome(dev)
        val hasTvControls = !isSmartHome && (!isPc || isPcCouch)
        if (!hasTvControls) {
            listOf(
                tvSectionNav to groupControls,
                tvSectionSliders to groupSliders,
                tvSectionButtons to groupButtons,
                tvSectionPower to groupPower,
            ).forEach { (label, card) ->
                label?.visibility = View.GONE
                card.visibility = View.GONE
            }
            return
        }

        tvSectionSliders?.text = activity.getString(
            if (isLgTv) R.string.settings_section_controls_volume_brightness
            else R.string.settings_section_controls_volume,
        )

        binding = true
        try {
            rowChannelPill.visibility = if (isLgTv) View.VISIBLE else View.GONE
            rowWakeAction.visibility = if (isLgTv && onWakeActionClick != null) View.VISIBLE else View.GONE

            val showVolume = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)
            val showChannels = TvStore.devBoolFor(
                prefs,
                dev.id,
                RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS,
                caps.channelButtonsDefaultShown,
            )
            val showBrightness = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true)
            switchChannelPill.isChecked = RightPill.get(prefs, dev.id) == RightPill.CHANNEL
            switchFullscreenTouchpad.isChecked = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, false)
            switchTouchpadHaptic.isChecked = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false)
            switchSwipePadHaptic.isChecked = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, false)
            switchShowVolume.isChecked = showVolume
            switchVolumeSwipe.isChecked = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_VOLUME_SWIPE, true)
            switchShowChannel.isChecked = showChannels
            switchShowBrightness.isChecked = showBrightness
            switchBrightnessSwipe.isChecked = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_BRIGHTNESS_SWIPE, true)
            refreshWakeActionLabel()

            val airMouseShown = AirMouseEngine.isEnabled(prefs, dev.id)
            switchShowAirMouse.isChecked = airMouseShown
            tvAirMouseSens.text = AirMouseEngine.sensitivityLabel(activity, AirMouseEngine.getSensitivity(prefs, dev.id))
            tvAirMouseClickSize?.text = AirMouseEngine.clickButtonSizeLabel(activity, AirMouseEngine.getClickButtonSize(prefs, dev.id))

            rowShowVolume.visibility = View.VISIBLE
            rowVolumeSwipe.visibility = if (showVolume) View.VISIBLE else View.GONE
            refreshVolumeTargetRow(dev)
            rowSwipePadHaptic.visibility = if (caps.supportsSwipePad || isPcCouch) View.VISIBLE else View.GONE

            val hasExtras = !isPc && RemoteExtraButton.availableFor(dev.type).isNotEmpty()
            rowExtraButtons.visibility = if (hasExtras) View.VISIBLE else View.GONE
            if (hasExtras) {
                tvExtraButtons.text = RemoteExtraButton.summaryFor(activity, prefs, dev.id, dev.type)
                rowExtraButtons.setOnClickListener {
                    activity.showExtraButtonsSheet(prefs, dev) {
                        tvExtraButtons.text = RemoteExtraButton.summaryFor(activity, prefs, dev.id, dev.type)
                        onChanged()
                    }
                }
            }

            refreshNavPadAndTouchpadRows(dev)
            refreshAirMouseRows(dev, airMouseShown)
            refreshBrightnessRows(dev)
        } finally {
            binding = false
        }
        syncAllGroups()
    }

    private fun syncAllGroups() {
        syncSectionGroup(tvSectionNav, groupControls)
        syncSectionGroup(tvSectionSliders, groupSliders)
        syncSectionGroup(tvSectionButtons, groupButtons)
        syncSectionGroup(tvSectionPower, groupPower)
    }

    private fun syncSectionGroup(sectionLabel: View?, card: ViewGroup) {
        syncCardDividers(card)
        val hasVisibleRow = (0 until card.childCount).any { idx ->
            val child = card.getChildAt(idx)
            child.tag != "divider" && child.visibility == View.VISIBLE
        }
        val vis = if (hasVisibleRow) View.VISIBLE else View.GONE
        sectionLabel?.visibility = vis
        card.visibility = vis
    }

    private fun refreshNavPadAndTouchpadRows(dev: TvStore.Tv) {
        val caps = DeviceCapabilities.forDevice(dev)
        val isPc = TvStore.isPc(dev)
        val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, dev.id)
        val hasTouchpad = isPcCouch || (!isPc && caps.supportsPointerTouchpad)
        val defaultNavPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, dev)
        tvDefaultNavPad.text = QuickAccessPrefs.padModeFullLabel(activity, defaultNavPad, caps)
        rowDefaultNavPad.visibility = if (caps.supportsSwipePad || isPcCouch) View.VISIBLE else View.GONE
        rowFullscreenTouchpad.visibility =
            if (hasTouchpad && defaultNavPad == QuickAccessPrefs.PadStartMode.DPAD) View.VISIBLE else View.GONE
        rowScrollWheel?.visibility = if (hasTouchpad && !isPc) View.VISIBLE else View.GONE
        if (hasTouchpad && !isPc) {
            val curWheel = AirMouseEngine.getScrollWheelSide(prefs, dev.id, dev.type)
            tvScrollWheel?.text = activity.getString(curWheel.shortLabelRes)
        }
        rowTouchpadHaptic.visibility = if (hasTouchpad) View.VISIBLE else View.GONE
        syncSectionGroup(tvSectionNav, groupControls)
        syncSectionGroup(tvSectionButtons, groupButtons)
    }

    private fun refreshAirMouseRows(dev: TvStore.Tv, enabled: Boolean) {
        val caps = DeviceCapabilities.forDevice(dev)
        val isPc = TvStore.isPc(dev)
        val hasTvAirMouse = AirMouseController.isSupported(activity) && !isPc && caps.supportsPointerTouchpad
        rowShowAirMouse.visibility = if (hasTvAirMouse) View.VISIBLE else View.GONE
        rowAirMouseSens.visibility = if (hasTvAirMouse && enabled) View.VISIBLE else View.GONE
        rowAirMouseClickSize?.visibility = if (hasTvAirMouse && enabled && !TvStore.isLgTv(dev)) View.VISIBLE else View.GONE
        syncSectionGroup(tvSectionNav, groupControls)
    }

    private fun refreshVolumeTargetRow(dev: TvStore.Tv) {
        val row = rowVolumeTarget ?: return
        val targets = com.nic.lgpower.devices.common.VolumeTargetLink.eligibleTargets(prefs, dev.id)
        val isPcCouch = TvStore.isPc(dev) && com.nic.lgpower.devices.pc.PcModePrefs.isCouchMode(prefs, dev.id)
        val show = (!TvStore.isPc(dev) || isPcCouch) && targets.isNotEmpty()
        row.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            val resolved = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(prefs, dev)
            tvVolumeTarget?.text = if (resolved.id == dev.id) {
                activity.getString(R.string.settings_volume_target_default)
            } else {
                resolved.name
            }
        }
    }

    private fun refreshBrightnessRows(dev: TvStore.Tv) {
        val caps = DeviceCapabilities.forDevice(dev)
        val isBrightnessMode = TvStore.isLgTv(dev) && RightPill.get(prefs, dev.id) != RightPill.CHANNEL
        val isChannelMode = caps.supportsChannelPill &&
            (!caps.supportsBrightnessPill || RightPill.get(prefs, dev.id) == RightPill.CHANNEL)
        val showBrightness = TvStore.devBoolFor(prefs, dev.id, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        rowShowChannel.visibility = if (isChannelMode) View.VISIBLE else View.GONE
        rowShowBrightness.visibility = if (isBrightnessMode) View.VISIBLE else View.GONE
        rowBrightnessSwipe.visibility = if (isBrightnessMode && showBrightness) View.VISIBLE else View.GONE
        tvSectionSliders?.text = activity.getString(
            when {
                TvStore.isLgTv(dev) -> R.string.settings_section_controls_volume_brightness
                caps.supportsChannelPill -> R.string.settings_section_volume_channels
                else -> R.string.settings_section_volume
            },
        )
        syncSectionGroup(tvSectionSliders, groupSliders)
    }
}

/** Shared live summary for Controls & Gestures used by both Settings Hub and Quick Setup. */
internal fun buildControlsSummary(
    context: Context,
    prefs: SharedPreferences,
    device: TvStore.Tv,
): String {
    val caps = DeviceCapabilities.forDevice(device)
    val volTarget = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(prefs, device)
    val volRedirect = if (volTarget.id != device.id) {
        context.getString(R.string.settings_hub_vol_target_fmt, volTarget.name)
    } else null

    if (TvStore.isPc(device)) {
        val isCouch = PcModePrefs.isCouchMode(prefs, device.id)
        val parts = buildList {
            if (isCouch) {
                add(context.getString(R.string.settings_pc_couch_remote))
                add(QuickAccessPrefs.padModeFullLabel(context, QuickAccessPrefs.getInAppPreferredPadMode(prefs, device), caps))
            } else {
                add(context.getString(R.string.setup_quick_trackpad))
            }
            if (AirMouseController.isSupported(context)) {
                if (AirMouseEngine.isEnabled(prefs, device.id)) {
                    val sens = AirMouseEngine.getSensitivity(prefs, device.id)
                    val label = AirMouseEngine.sensitivityLabel(context, sens).substringBefore(" (")
                    add(context.getString(R.string.settings_hub_air_mouse_fmt, label))
                } else {
                    add(context.getString(R.string.settings_hub_air_mouse_off))
                }
            }
            if (volRedirect != null) add(volRedirect)
        }
        return parts.joinToString(" · ")
    }
    val padLabel = QuickAccessPrefs.padModeFullLabel(
        context,
        QuickAccessPrefs.getInAppPreferredPadMode(prefs, device),
        caps,
    )
    val extras = buildList {
        add(padLabel)
        val showChannels = TvStore.devBoolFor(
            prefs,
            device.id,
            RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS,
            caps.channelButtonsDefaultShown,
        )
        if (TvStore.isLgTv(device)) {
            add(
                context.getString(
                    when {
                        RightPill.get(prefs, device.id) == RightPill.CHANNEL && !showChannels ->
                            R.string.settings_hub_channels_hidden
                        RightPill.get(prefs, device.id) == RightPill.CHANNEL ->
                            R.string.settings_hub_channel_pill
                        else -> R.string.settings_hub_brightness_pill
                    },
                ),
            )
        } else if (caps.supportsChannelPill) {
            if (caps.channelButtonsDefaultShown && !showChannels) {
                add(context.getString(R.string.settings_hub_channels_hidden))
            } else if (!caps.channelButtonsDefaultShown && showChannels) {
                add(context.getString(R.string.settings_hub_channel_pill))
            }
        }
        if (volRedirect != null) {
            add(volRedirect)
        } else if (!TvStore.devBoolFor(prefs, device.id, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)) {
            add(context.getString(R.string.settings_hub_volume_hidden))
        }
    }
    return extras.joinToString(" · ")
}

/** Shows the exact same `layout_settings_controls` menu inside a bottom sheet (used by Quick Setup). */
internal fun Activity.showDeviceControlsSheet(
    prefs: SharedPreferences,
    device: TvStore.Tv,
    theme: ThemeConfig,
    wakeInputsProvider: (() -> List<DeviceInputSource>)? = null,
    wakeAppsProvider: (() -> List<DeviceApp>)? = null,
    onChanged: () -> Unit = {},
) {
    if (!isAlive()) return
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.sheetSurfaceBg(theme.surfaceBg, dpf(20f))
        setPadding(dp(16), dp(12), dp(16), dp(16))
    }
    root.addView(UiKit.sheetHandle(this, ColorUtil.withAlpha(theme.secondaryText, 0x55), bottomMarginDp = 10))
    root.addView(TextView(this).apply {
        text = getString(R.string.settings_hub_controls)
        textSize = 15.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        setPadding(dp(4), 0, dp(4), dp(10))
    })

    val scroll = ScrollView(this).apply {
        val maxH = (resources.displayMetrics.heightPixels * 0.58f).toInt().coerceAtLeast(dp(260))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxH,
        )
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    val controlsView = LayoutInflater.from(this).inflate(R.layout.layout_settings_controls, scroll, false).apply {
        visibility = View.VISIBLE
    }
    ThemeManager.applyToRoot(controlsView, theme)
    // Style every grouped card cleanly against the sheet surface
    listOf(
        R.id.group_controls,
        R.id.group_controls_sliders,
        R.id.group_controls_buttons,
        R.id.group_controls_power,
    ).forEach { id ->
        controlsView.findViewById<View>(id)?.background = UiKit.roundedBg(
            fillColor = theme.windowBg,
            radiusPx = dpf(14f),
            strokeWidthPx = dp(1),
            strokeColor = theme.btnGhostBorder,
        )
    }

    lateinit var binder: DeviceControlsBinder
    binder = DeviceControlsBinder(
        activity = this,
        root = controlsView,
        prefs = prefs,
        getDevice = { device },
        onWakeActionClick = if (TvStore.isLgTv(device)) {
            { dev ->
                AppExecutors.io {
                    val inputs = wakeInputsProvider?.invoke().orEmpty()
                    val apps = wakeAppsProvider?.invoke().orEmpty()
                    runOnUiThread {
                        if (!isAlive() || !dialog.isShowing) return@runOnUiThread
                        val current = WakeAction.get(prefs, dev.id)
                        val options = mutableListOf(
                            WakeAction.Action(WakeAction.HOME),
                            WakeAction.Action(WakeAction.STAY),
                        )
                        inputs.forEach { options.add(WakeAction.Action(WakeAction.INPUT, it.id, it.label)) }
                        apps.forEach { options.add(WakeAction.Action(WakeAction.APP, it.id, it.title)) }
                        val keyOf = { a: WakeAction.Action -> "${a.kind}:${a.id}" }
                        showPickerSheet(
                            getString(R.string.settings_wake_action),
                            options.map { Triple(keyOf(it), it.display(this), keyOf(it) == keyOf(current)) },
                        ) { key ->
                            options.firstOrNull { keyOf(it) == key }?.let { WakeAction.set(prefs, it, dev.id) }
                            binder.refreshWakeActionLabel()
                            onChanged()
                        }
                    }
                }
            }
        } else null,
        onChanged = onChanged,
    )
    binder.refresh()

    scroll.addView(controlsView)
    root.addView(scroll)

    val doneBtn = Button(this).apply {
        text = getString(R.string.common_done)
        isAllCaps = false
        textSize = 14.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.btnAccentText)
        background = UiKit.roundedBg(theme.btnAccentBg, dpf(12f))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44),
        ).apply { topMargin = dp(12) }
        setOnClickListener { dialog.dismiss() }
    }
    root.addView(doneBtn)

    UiKit.showBottomSheetDialog(
        dialog = dialog,
        content = root,
        heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
    )
}

/** Ensures dividers inside a settings card only appear between visible rows. */
internal fun syncCardDividers(card: ViewGroup) {
    val children = (0 until card.childCount).map { card.getChildAt(it) }
    var seenVisibleRow = false
    for (i in children.indices) {
        val v = children[i]
        if (v.tag == "divider") {
            val hasRowAfter = children.subList(i + 1, children.size)
                .any { it.tag != "divider" && it.visibility == View.VISIBLE }
            val show = seenVisibleRow && hasRowAfter
            v.visibility = if (show) View.VISIBLE else View.GONE
            if (show) seenVisibleRow = false
        } else if (v.visibility == View.VISIBLE) {
            seenVisibleRow = true
        }
    }
}

/** Makes the entire row the touch target for [sw] so a tap toggles once cleanly. */
internal fun Activity.makeRowToggle(sw: Switch) {
    val row = sw.parent as View
    val tv = android.util.TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
    val ripple = ContextCompat.getDrawable(this, tv.resourceId)
    if (row.background != null) {
        row.foreground = ripple
    } else {
        row.background = ripple
    }
    row.isClickable = true
    row.isFocusable = true
    sw.isClickable = false
    sw.isFocusable = false
    sw.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    row.setOnClickListener { sw.toggle() }
    row.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: android.view.accessibility.AccessibilityNodeInfo,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val compat = AccessibilityNodeInfoCompat.wrap(info)
            compat.className = Switch::class.java.name
            compat.isCheckable = true
            compat.isChecked = sw.isChecked
        }
    }
}
