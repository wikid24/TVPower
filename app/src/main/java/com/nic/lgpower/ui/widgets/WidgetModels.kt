package com.nic.lgpower.ui.widgets

import android.content.SharedPreferences
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Flexible, extensible data model & per-instance config store for TVPower home-screen widgets.
 *
 * Three unified widget providers cover every use case:
 * - [WidgetKind.QUICK_ACTION] — 1×1 / 2×1 single-tap action tile (any device command, app shortcut,
 *   Smart Lights toggle/scene, or open-device shortcut).
 * - [WidgetKind.MINI_REMOTE] — 4×1 / 4×2 resizable multi-button remote bar (1–5 customizable
 *   buttons pinned to any TV/PC or following the active device).
 * - [WidgetKind.DPAD_REMOTE] — 3×3 / 4×3 directional pad + instant Swipe/Touchpad launcher.
 */
enum class WidgetKind(val id: String) {
    QUICK_ACTION("quick_action"),
    MINI_REMOTE("mini_remote"),
    DPAD_REMOTE("dpad_remote");

    companion object {
        fun fromId(id: String?): WidgetKind = entries.firstOrNull { it.id == id } ?: QUICK_ACTION
    }
}

/**
 * All discrete remote commands supported across home-screen widgets.
 * Commands are filtered dynamically by [DeviceCapabilities] so widgets only offer & render
 * buttons that the target device actually supports.
 */
enum class WidgetCommand(
    val id: String,
    val label: String,
    val shortLabel: String,
    val iconRes: Int,
) {
    POWER("power", "Power", "Power", R.drawable.ic_power),
    MUTE("mute", "Mute", "Mute", R.drawable.ic_android_mute),
    VOL_DOWN("vol_down", "Volume Down", "Vol −", R.drawable.ic_volume_down),
    VOL_UP("vol_up", "Volume Up", "Vol +", R.drawable.ic_volume_up),
    PREV_TRACK("prev_track", "Previous Track", "Prev", R.drawable.ic_skip_previous),
    PLAY_PAUSE("play_pause", "Play / Pause", "Play", R.drawable.ic_play_pause),
    NEXT_TRACK("next_track", "Next Track", "Next", R.drawable.ic_skip_next),
    OK("ok", "OK / Select", "OK", R.drawable.ic_ok),
    BACK("back", "Back", "Back", R.drawable.ic_android_back),
    HOME("home", "Home", "Home", R.drawable.ic_home),
    MENU("menu", "Menu", "Menu", R.drawable.ic_settings),
    INPUT("input", "Input / Source", "Input", R.drawable.ic_input),
    UP("up", "D-Pad Up", "Up", R.drawable.ic_arrow_up),
    DOWN("down", "D-Pad Down", "Down", R.drawable.ic_arrow_down),
    LEFT("left", "D-Pad Left", "Left", R.drawable.ic_arrow_left),
    RIGHT("right", "D-Pad Right", "Right", R.drawable.ic_arrow_right),
    SCREEN_OFF("screen_off", "Screen Off (LG OLED)", "Screen", R.drawable.ic_screen_off),
    OPEN_PAD("open_pad", "Remote Pad (D-Pad / Swipe Pad / Trackpad)", "Pad", R.drawable.ic_touchpad),
    KEYBOARD("keyboard", "Keyboard", "Type", R.drawable.ic_android_keyboard),
    KEY_SHORTCUTS("key_shortcuts", "Key Shortcuts", "Keys", R.drawable.ic_tune),
    APP_SHORTCUTS("app_shortcuts", "App Shortcuts", "Apps", R.drawable.ic_remote);

    fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
        POWER -> caps.supportsPower
        OK, BACK, HOME, MENU, UP, DOWN, LEFT, RIGHT -> caps.supportsTvNav
        INPUT -> caps.type == TvStore.TYPE_SAMSUNG || caps.type == TvStore.TYPE_ANDROID_TV
        SCREEN_OFF -> caps.supportsScreenOff
        PREV_TRACK, NEXT_TRACK -> caps.supportsMediaSkip
        KEYBOARD, KEY_SHORTCUTS -> caps.isPc
        APP_SHORTCUTS -> caps.supportsAppShortcuts
        MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD -> true
    }

    fun labelFor(caps: DeviceCapabilities?): String {
        if (caps == null) return label
        return when (this) {
            POWER -> if (caps.isPc) "Sleep / Wake" else label
            MENU -> if (caps.type == TvStore.TYPE_ROKU) "Options (*)" else label
            INPUT -> if (caps.type == TvStore.TYPE_SAMSUNG) "Source" else "Input"
            OPEN_PAD -> caps.padActionLabel
            APP_SHORTCUTS -> if (caps.isPc) "PC Apps & Games" else "App Shortcuts"
            else -> label
        }
    }

    fun shortLabelFor(caps: DeviceCapabilities?): String {
        if (caps == null) return shortLabel
        return when (this) {
            POWER -> if (caps.isPc) "Sleep" else shortLabel
            MENU -> if (caps.type == TvStore.TYPE_ROKU) "Options" else shortLabel
            INPUT -> if (caps.type == TvStore.TYPE_SAMSUNG) "Source" else "Input"
            OPEN_PAD -> caps.padShortLabel
            else -> shortLabel
        }
    }

    fun iconFor(caps: DeviceCapabilities?): Int {
        if (this == OPEN_PAD && caps != null && !caps.supportsPointerTouchpad && caps.supportsSwipePad) {
            return R.drawable.ic_swipe_pad
        }
        return iconRes
    }

    val opensQuickPad: Boolean
        get() = this == OPEN_PAD || this == KEYBOARD || this == KEY_SHORTCUTS || this == APP_SHORTCUTS

    companion object {
        val DEFAULT_MINI_BUTTONS: List<WidgetCommand> = listOf(POWER, MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE)
        val DEFAULT_PC_BT_MINI_BUTTONS: List<WidgetCommand> = listOf(MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD)
        val MINI_PICKER_OPTIONS: List<WidgetCommand> = listOf(
            POWER, MUTE, VOL_DOWN, VOL_UP, PREV_TRACK, PLAY_PAUSE, NEXT_TRACK,
            OK, BACK, HOME, SCREEN_OFF, OPEN_PAD, KEYBOARD, KEY_SHORTCUTS, APP_SHORTCUTS,
        )
        const val MAX_MINI_BUTTONS = 5

        fun fromId(id: String?): WidgetCommand? = entries.firstOrNull { it.id == id }

        fun defaultMiniButtonsFor(target: TvStore.Tv?): List<WidgetCommand> {
            val caps = DeviceCapabilities.forDevice(target)
            return if (target != null && !caps.supportsPower) DEFAULT_PC_BT_MINI_BUTTONS else DEFAULT_MINI_BUTTONS
        }

        /**
         * Top-right corner command for the 3×3 D-Pad widget & floating D-Pad, matching the in-app
         * top row (`Home | Mute | Input/Source`):
         * - Samsung TV & Android TV / Google TV -> single-tap headless `INPUT` (Source / Input)
         * - NVIDIA Shield (no Input), LG webOS & Roku (in-app Input is an interactive picker), PCs -> `MUTE`
         */
        fun dpadTopRightFor(target: TvStore.Tv?): WidgetCommand = when (target?.type) {
            TvStore.TYPE_SAMSUNG, TvStore.TYPE_ANDROID_TV -> INPUT
            else -> MUTE
        }

        fun quickActionOptionsFor(target: TvStore.Tv?, fallbackDevices: List<TvStore.Tv> = emptyList()): List<WidgetCommand> =
            filterOptions(entries.toList(), target, fallbackDevices)

        fun miniPickerOptionsFor(target: TvStore.Tv?, fallbackDevices: List<TvStore.Tv> = emptyList()): List<WidgetCommand> =
            filterOptions(MINI_PICKER_OPTIONS, target, fallbackDevices)

        fun effectiveMiniButtonsFor(configured: List<WidgetCommand>, target: TvStore.Tv?): List<WidgetCommand> {
            if (target == null) return configured.take(MAX_MINI_BUTTONS).ifEmpty { DEFAULT_MINI_BUTTONS }
            val caps = DeviceCapabilities.forDevice(target)
            val filtered = configured.filter { it.isSupportedBy(caps) }.distinct().take(MAX_MINI_BUTTONS)
            return filtered.ifEmpty { defaultMiniButtonsFor(target) }
        }

        private fun filterOptions(
            options: List<WidgetCommand>,
            target: TvStore.Tv?,
            fallbackDevices: List<TvStore.Tv>,
        ): List<WidgetCommand> {
            if (target != null) {
                val caps = DeviceCapabilities.forDevice(target)
                return options.filter { it.isSupportedBy(caps) }
            }
            val capsList = fallbackDevices.map { DeviceCapabilities.forDevice(it) }
            if (capsList.isEmpty()) return options
            return options.filter { cmd -> capsList.any { cmd.isSupportedBy(it) } }
        }
    }
}

enum class LightsPowerMode(val id: String, val label: String, val shortLabel: String) {
    TOGGLE("toggle", "Toggle Lights", "Lights"),
    ON("on", "Turn Lights On", "Lights On"),
    OFF("off", "Turn Lights Off", "Lights Off");

    companion object {
        fun fromId(id: String?): LightsPowerMode = entries.firstOrNull { it.id == id } ?: TOGGLE
    }
}

/**
 * Extensible sealed hierarchy describing what tapping a Quick Action widget (or a slot) executes.
 */
sealed class WidgetAction {
    data class DeviceCmd(val command: WidgetCommand) : WidgetAction()

    data class LaunchApp(
        val appId: String,
        val appTitle: String,
    ) : WidgetAction()

    data class PcKeyShortcut(
        val spec: String,
        val shortcutLabel: String,
    ) : WidgetAction()

    data class LightsPower(
        val profileId: String,
        val groupId: String, // empty = all lights in profile
        val mode: LightsPowerMode = LightsPowerMode.TOGGLE,
    ) : WidgetAction()

    data class LightsScene(
        val profileId: String,
        val groupId: String, // empty = all lights in profile
        val sceneId: String,
        val sceneName: String,
    ) : WidgetAction()

    data object OpenRemote : WidgetAction()

    fun defaultLabel(): String = when (this) {
        is DeviceCmd -> command.shortLabel
        is LaunchApp -> appTitle.ifBlank { "App" }
        is PcKeyShortcut -> shortcutLabel.ifBlank { spec }
        is LightsPower -> mode.shortLabel
        is LightsScene -> sceneName.ifBlank { "Scene" }
        OpenRemote -> "Remote"
    }

    fun iconRes(): Int = when (this) {
        is DeviceCmd -> command.iconRes
        is LaunchApp -> R.drawable.ic_remote
        is PcKeyShortcut -> R.drawable.ic_tune
        is LightsPower -> R.drawable.ic_lightbulb
        is LightsScene -> R.drawable.ic_lightbulb
        OpenRemote -> R.drawable.ic_remote
    }
}

data class WidgetConfig(
    val widgetId: Int,
    val kind: WidgetKind,
    /** Empty string = follow active controllable device. */
    val targetDeviceId: String = "",
    /** Optional custom label override; blank uses automatic label. */
    val customLabel: String = "",
    /** Primary action when [kind] == [WidgetKind.QUICK_ACTION]. */
    val action: WidgetAction = WidgetAction.DeviceCmd(WidgetCommand.POWER),
    /** Ordered 1–5 buttons when [kind] == [WidgetKind.MINI_REMOTE]. */
    val buttons: List<WidgetCommand> = WidgetCommand.DEFAULT_MINI_BUTTONS,
)

/**
 * Pure JSON codec & [SharedPreferences] persistence for per-instance widget configurations.
 */
object WidgetConfigStore {

    private const val KEY_PREFIX = "widget_cfg_v2_"

    fun load(prefs: SharedPreferences, widgetId: Int, defaultKind: WidgetKind = WidgetKind.QUICK_ACTION): WidgetConfig {
        val raw = prefs.getString("$KEY_PREFIX$widgetId", null)
        return parseJson(raw, widgetId, defaultKind)
    }

    fun save(prefs: SharedPreferences, config: WidgetConfig) {
        prefs.edit().putString("$KEY_PREFIX${config.widgetId}", toJson(config)).apply()
    }

    fun delete(prefs: SharedPreferences, widgetId: Int) {
        prefs.edit().remove("$KEY_PREFIX$widgetId").apply()
    }

    fun toJson(config: WidgetConfig): String {
        val o = JSONObject()
        o.put("kind", config.kind.id)
        o.put("targetDeviceId", config.targetDeviceId)
        o.put("customLabel", config.customLabel)
        o.put("action", serializeAction(config.action))
        val btns = JSONArray()
        config.buttons.distinct().take(WidgetCommand.MAX_MINI_BUTTONS)
            .ifEmpty { WidgetCommand.DEFAULT_MINI_BUTTONS }
            .forEach { btns.put(it.id) }
        o.put("buttons", btns)
        return o.toString()
    }

    fun parseJson(raw: String?, widgetId: Int, defaultKind: WidgetKind = WidgetKind.QUICK_ACTION): WidgetConfig {
        if (raw.isNullOrBlank()) {
            return WidgetConfig(widgetId = widgetId, kind = defaultKind)
        }
        return runCatching {
            val o = JSONObject(raw)
            val kind = WidgetKind.fromId(o.optString("kind", defaultKind.id))
            val targetDeviceId = o.optString("targetDeviceId", "")
            val customLabel = o.optString("customLabel", "")
            val action = parseAction(o.optJSONObject("action"))
            val btnsArr = o.optJSONArray("buttons")
            val buttons = if (btnsArr != null) {
                buildList {
                    for (i in 0 until btnsArr.length()) {
                        WidgetCommand.fromId(btnsArr.optString(i))?.let { add(it) }
                    }
                }.distinct().take(WidgetCommand.MAX_MINI_BUTTONS).ifEmpty { WidgetCommand.DEFAULT_MINI_BUTTONS }
            } else {
                WidgetCommand.DEFAULT_MINI_BUTTONS
            }
            WidgetConfig(
                widgetId = widgetId,
                kind = kind,
                targetDeviceId = targetDeviceId,
                customLabel = customLabel,
                action = action,
                buttons = buttons,
            )
        }.getOrElse {
            WidgetConfig(widgetId = widgetId, kind = defaultKind)
        }
    }

    private fun serializeAction(action: WidgetAction): JSONObject {
        val a = JSONObject()
        when (action) {
            is WidgetAction.DeviceCmd -> {
                a.put("type", "device_cmd")
                a.put("cmd", action.command.id)
            }
            is WidgetAction.LaunchApp -> {
                a.put("type", "launch_app")
                a.put("appId", action.appId)
                a.put("appTitle", action.appTitle)
            }
            is WidgetAction.PcKeyShortcut -> {
                a.put("type", "pc_key_shortcut")
                a.put("spec", action.spec)
                a.put("shortcutLabel", action.shortcutLabel)
            }
            is WidgetAction.LightsPower -> {
                a.put("type", "lights_power")
                a.put("profileId", action.profileId)
                a.put("groupId", action.groupId)
                a.put("mode", action.mode.id)
            }
            is WidgetAction.LightsScene -> {
                a.put("type", "lights_scene")
                a.put("profileId", action.profileId)
                a.put("groupId", action.groupId)
                a.put("sceneId", action.sceneId)
                a.put("sceneName", action.sceneName)
            }
            WidgetAction.OpenRemote -> {
                a.put("type", "open_remote")
            }
        }
        return a
    }

    private fun parseAction(a: JSONObject?): WidgetAction {
        if (a == null) return WidgetAction.DeviceCmd(WidgetCommand.POWER)
        return when (a.optString("type")) {
            "device_cmd" -> {
                val cmd = WidgetCommand.fromId(a.optString("cmd")) ?: WidgetCommand.POWER
                WidgetAction.DeviceCmd(cmd)
            }
            "launch_app" -> WidgetAction.LaunchApp(
                appId = a.optString("appId", ""),
                appTitle = a.optString("appTitle", ""),
            )
            "pc_key_shortcut" -> WidgetAction.PcKeyShortcut(
                spec = a.optString("spec", ""),
                shortcutLabel = a.optString("shortcutLabel", ""),
            )
            "lights_power" -> WidgetAction.LightsPower(
                profileId = a.optString("profileId", ""),
                groupId = a.optString("groupId", ""),
                mode = LightsPowerMode.fromId(a.optString("mode")),
            )
            "lights_scene" -> WidgetAction.LightsScene(
                profileId = a.optString("profileId", ""),
                groupId = a.optString("groupId", ""),
                sceneId = a.optString("sceneId", ""),
                sceneName = a.optString("sceneName", ""),
            )
            "open_remote" -> WidgetAction.OpenRemote
            else -> WidgetAction.DeviceCmd(WidgetCommand.POWER)
        }
    }
}
