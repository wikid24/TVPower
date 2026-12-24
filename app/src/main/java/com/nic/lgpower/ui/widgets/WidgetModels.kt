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
    @param:androidx.annotation.StringRes val labelRes: Int,
    @param:androidx.annotation.StringRes val shortLabelRes: Int,
    val iconRes: Int,
) {
    POWER("power", R.string.remote_power, R.string.remote_power, R.drawable.ic_power),
    MUTE("mute", R.string.remote_mute, R.string.remote_mute, R.drawable.ic_android_mute),
    VOL_DOWN("vol_down", R.string.remote_volume_down, R.string.action_vol_down_short, R.drawable.ic_volume_down),
    VOL_UP("vol_up", R.string.remote_volume_up, R.string.action_vol_up_short, R.drawable.ic_volume_up),
    CH_DOWN("ch_down", R.string.remote_channel_down, R.string.remote_ch_down_short, R.drawable.ic_channel_down),
    CH_UP("ch_up", R.string.remote_channel_up, R.string.remote_ch_up_short, R.drawable.ic_channel_up),
    PREV_TRACK("prev_track", R.string.action_prev_track, R.string.action_prev_short, R.drawable.ic_skip_previous),
    REWIND("rewind", R.string.remote_rewind, R.string.action_rewind_short, R.drawable.ic_rewind),
    PLAY_PAUSE("play_pause", R.string.action_play_pause_spaced, R.string.remote_play, R.drawable.ic_play_pause),
    STOP("stop", R.string.action_stop, R.string.action_stop, R.drawable.ic_media_stop),
    FAST_FORWARD("fast_forward", R.string.action_fast_forward, R.string.action_ff_short, R.drawable.ic_fast_forward),
    NEXT_TRACK("next_track", R.string.action_next_track, R.string.action_next_short, R.drawable.ic_skip_next),
    OK("ok", R.string.action_ok_select, R.string.common_ok, R.drawable.ic_ok),
    BACK("back", R.string.remote_back, R.string.remote_back, R.drawable.ic_android_back),
    HOME("home", R.string.remote_home, R.string.remote_home, R.drawable.ic_home),
    MENU("menu", R.string.remote_menu, R.string.remote_menu, R.drawable.ic_menu),
    INPUT("input", R.string.action_input_source, R.string.remote_input, R.drawable.ic_input),
    UP("up", R.string.action_dpad_up, R.string.remote_up, R.drawable.ic_arrow_up),
    DOWN("down", R.string.action_dpad_down, R.string.remote_down, R.drawable.ic_arrow_down),
    LEFT("left", R.string.action_dpad_left, R.string.remote_left, R.drawable.ic_arrow_left),
    RIGHT("right", R.string.action_dpad_right, R.string.remote_right, R.drawable.ic_arrow_right),
    SCREEN_OFF("screen_off", R.string.action_screen_off_lg, R.string.action_screen_short, R.drawable.ic_screen_off),
    CAPTIONS("captions", R.string.action_captions, R.string.action_captions_short, R.drawable.ic_captions),
    AMBIENT("ambient", R.string.action_ambient, R.string.action_ambient_short, R.drawable.ic_picture),
    TV_GUIDE("tv_guide", R.string.action_tv_guide, R.string.action_guide_short, R.drawable.ic_guide),
    INSTANT_REPLAY("instant_replay", R.string.action_instant_replay, R.string.action_replay_short, R.drawable.ic_replay),
    FIND_REMOTE("find_remote", R.string.action_find_remote, R.string.action_find_short, R.drawable.ic_find_remote),
    SEARCH("search", R.string.action_search, R.string.action_search, R.drawable.ic_search),
    DEVICE_SETTINGS("device_settings", R.string.action_device_settings, R.string.common_settings, R.drawable.ic_settings),
    OPEN_PAD("open_pad", R.string.action_remote_pad, R.string.widget_pad_short, R.drawable.ic_touchpad),
    KEYBOARD("keyboard", R.string.remote_keyboard, R.string.action_type_short, R.drawable.ic_android_keyboard),
    KEY_SHORTCUTS("key_shortcuts", R.string.action_key_shortcuts, R.string.action_keys_short, R.drawable.ic_tune),
    APP_SHORTCUTS("app_shortcuts", R.string.settings_hub_app_shortcuts, R.string.action_apps_short, R.drawable.ic_apps);

    fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
        POWER -> caps.supportsPower
        CH_DOWN, CH_UP -> caps.supportsChannelPill
        OK, BACK, HOME, MENU, UP, DOWN, LEFT, RIGHT -> caps.supportsTvNav
        INPUT -> caps.supportsInputSwitch
        SCREEN_OFF -> caps.supportsScreenOff
        PREV_TRACK, NEXT_TRACK -> caps.supportsMediaSkip
        REWIND, FAST_FORWARD -> caps.isTvOrStreamer
        STOP -> caps.supportsStop
        CAPTIONS -> caps.supportsCaptions
        AMBIENT -> caps.type == TvStore.TYPE_SAMSUNG
        TV_GUIDE -> caps.supportsGuide
        INSTANT_REPLAY, FIND_REMOTE -> caps.type == TvStore.TYPE_ROKU
        SEARCH -> caps.supportsSearch
        DEVICE_SETTINGS -> caps.supportsDedicatedSettings
        KEYBOARD -> caps.supportsKeyboard
        KEY_SHORTCUTS -> caps.isPc
        APP_SHORTCUTS -> caps.supportsAppShortcuts
        MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD -> true
    }

    /**
     * D-Pad grid capability check: PCs execute arrows + OK (Enter) via `PcDriverHelpers` even
     * though TV-only Home/Back/Menu buttons remain hidden from PC mini bars.
     */
    fun isSupportedInDpadGrid(caps: DeviceCapabilities): Boolean =
        isSupportedBy(caps) || (caps.isPc && (this == UP || this == DOWN || this == LEFT || this == RIGHT || this == OK))

    @androidx.annotation.StringRes
    fun labelResFor(caps: DeviceCapabilities?): Int {
        if (caps == null) return labelRes
        return when (this) {
            POWER -> if (caps.isPc) R.string.action_sleep_wake else labelRes
            MENU -> when (caps.type) {
                TvStore.TYPE_ROKU -> R.string.remote_options_star
                TvStore.TYPE_SONY -> R.string.common_options
                TvStore.TYPE_KODI, TvStore.TYPE_PLEX, TvStore.TYPE_JELLYFIN -> R.string.remote_context_menu
                else -> labelRes
            }
            INPUT -> when (caps.type) {
                TvStore.TYPE_SAMSUNG -> R.string.common_source
                TvStore.TYPE_JELLYFIN -> R.string.remote_player
                else -> R.string.remote_input
            }
            CAPTIONS -> if (caps.type == TvStore.TYPE_KODI) R.string.action_subtitles else labelRes
            OPEN_PAD -> caps.padActionLabelRes
            APP_SHORTCUTS -> when {
                caps.isPc -> R.string.action_pc_apps_games
                caps.type == TvStore.TYPE_KODI -> R.string.settings_hub_kodi_addons
                else -> R.string.settings_hub_app_shortcuts
            }
            else -> labelRes
        }
    }

    @androidx.annotation.StringRes
    fun shortLabelResFor(caps: DeviceCapabilities?): Int {
        if (caps == null) return shortLabelRes
        return when (this) {
            POWER -> if (caps.isPc) R.string.action_sleep_short else shortLabelRes
            MENU -> when (caps.type) {
                TvStore.TYPE_ROKU, TvStore.TYPE_SONY -> R.string.common_options
                else -> shortLabelRes
            }
            INPUT -> when (caps.type) {
                TvStore.TYPE_SAMSUNG -> R.string.common_source
                TvStore.TYPE_JELLYFIN -> R.string.remote_player
                else -> R.string.remote_input
            }
            CAPTIONS -> if (caps.type == TvStore.TYPE_KODI) R.string.action_subtitles_short else shortLabelRes
            OPEN_PAD -> caps.padShortLabelRes
            else -> shortLabelRes
        }
    }

    fun labelFor(context: android.content.Context, caps: DeviceCapabilities?): String =
        context.getString(labelResFor(caps))

    fun shortLabelFor(context: android.content.Context, caps: DeviceCapabilities?): String =
        context.getString(shortLabelResFor(caps))

    fun iconFor(caps: DeviceCapabilities?): Int {
        if (this == OPEN_PAD && caps != null && !caps.supportsPointerTouchpad && caps.supportsSwipePad) {
            return R.drawable.ic_swipe_pad
        }
        if (this == MENU) {
            return com.nic.lgpower.core.RemoteExtraButton.menuIconFor(caps?.type)
        }
        return iconRes
    }

    val opensQuickPad: Boolean
        get() = this == OPEN_PAD || this == KEYBOARD || this == KEY_SHORTCUTS || this == APP_SHORTCUTS

    companion object {
        val DEFAULT_MINI_BUTTONS: List<WidgetCommand> = listOf(POWER, MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE)
        val DEFAULT_PC_BT_MINI_BUTTONS: List<WidgetCommand> = listOf(MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD)
        val MINI_PICKER_OPTIONS: List<WidgetCommand> = listOf(
            POWER, MUTE, VOL_DOWN, VOL_UP, CH_DOWN, CH_UP,
            PREV_TRACK, REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, NEXT_TRACK,
            OK, BACK, HOME, MENU, INPUT, SCREEN_OFF,
            CAPTIONS, AMBIENT, TV_GUIDE, INSTANT_REPLAY, FIND_REMOTE, SEARCH, DEVICE_SETTINGS,
            OPEN_PAD, KEYBOARD, KEY_SHORTCUTS, APP_SHORTCUTS,
        )
        const val MAX_MINI_BUTTONS = 5
        const val DPAD_GRID_SIZE = 9

        fun fromId(id: String?): WidgetCommand? = entries.firstOrNull { it.id == id }

        fun defaultMiniButtonsFor(target: TvStore.Tv?): List<WidgetCommand> {
            val caps = DeviceCapabilities.forDevice(target)
            return if (target != null && !caps.supportsPower) DEFAULT_PC_BT_MINI_BUTTONS else DEFAULT_MINI_BUTTONS
        }

        /**
         * Default top-right corner command for the 3×3 D-Pad widget & floating D-Pad, matching the
         * in-app top row (`Home | Mute | Input/Source`):
         * - TVs with input switching (LG, Samsung, Roku, Android TV, Vizio, Sony) -> `INPUT`
         * - Streaming boxes without TV inputs (Shield, Fire TV, Kodi) & PCs -> `MUTE`
         */
        fun dpadTopRightFor(target: TvStore.Tv?): WidgetCommand =
            if (target != null && DeviceCapabilities.forDevice(target).supportsInputSwitch) INPUT else MUTE

        /** Default 3×3 grid for the D-Pad Remote widget, matching the in-app remote layout. */
        fun defaultDpadSlotsFor(target: TvStore.Tv?): List<WidgetCommand> {
            val caps = DeviceCapabilities.forDevice(target)
            val topRight = dpadTopRightFor(target)
            return if (target != null && !caps.supportsTvNav) {
                listOf(
                    VOL_DOWN, UP, VOL_UP,
                    LEFT, OK, RIGHT,
                    PREV_TRACK, DOWN, NEXT_TRACK,
                )
            } else {
                listOf(
                    HOME, UP, topRight,
                    LEFT, OK, RIGHT,
                    BACK, DOWN, MENU,
                )
            }
        }

        /** Default bottom quick-bar (1–5 buttons) for the D-Pad Remote widget when resized taller. */
        fun defaultDpadBottomFor(target: TvStore.Tv?, gridSlots: List<WidgetCommand>): List<WidgetCommand> {
            val caps = DeviceCapabilities.forDevice(target)
            if (target != null && caps.isPc) {
                return buildList {
                    if (caps.supportsPower && POWER !in gridSlots) add(POWER)
                    if (MUTE !in gridSlots) add(MUTE)
                    if (PLAY_PAUSE !in gridSlots) add(PLAY_PAUSE)
                    if (KEYBOARD !in gridSlots) add(KEYBOARD)
                    if (KEY_SHORTCUTS !in gridSlots) add(KEY_SHORTCUTS)
                }.take(MAX_MINI_BUTTONS)
            }
            val hasMuteInGrid = MUTE in gridSlots
            return buildList {
                if (caps.supportsPower) add(POWER)
                add(VOL_DOWN)
                if (!hasMuteInGrid) add(MUTE)
                add(VOL_UP)
                add(PLAY_PAUSE)
            }.take(MAX_MINI_BUTTONS)
        }

        /** Resolves the 9 D-Pad grid commands for [target], falling back per slot if unsupported or unconfigured. */
        fun effectiveDpadSlotsFor(configured: List<WidgetCommand>, target: TvStore.Tv?): List<WidgetCommand> {
            val defaults = defaultDpadSlotsFor(target)
            if (configured.size != DPAD_GRID_SIZE) return defaults
            if (target == null) return configured
            val caps = DeviceCapabilities.forDevice(target)
            return configured.mapIndexed { idx, cmd ->
                if (cmd.isSupportedInDpadGrid(caps)) cmd else defaults[idx]
            }
        }

        /** Resolves the 0–5 bottom-bar commands for [target] on the D-Pad Remote widget. */
        fun effectiveDpadBottomFor(
            configured: List<WidgetCommand>,
            target: TvStore.Tv?,
            gridSlots: List<WidgetCommand>,
            allowEmpty: Boolean = false,
        ): List<WidgetCommand> {
            if (configured.isEmpty()) {
                return if (allowEmpty) emptyList() else defaultDpadBottomFor(target, gridSlots)
            }
            if (target == null) return configured.take(MAX_MINI_BUTTONS)
            val caps = DeviceCapabilities.forDevice(target)
            val filtered = configured.filter { it.isSupportedBy(caps) }.distinct().take(MAX_MINI_BUTTONS)
            return if (filtered.isEmpty() && !allowEmpty) defaultDpadBottomFor(target, gridSlots) else filtered
        }

        /** All commands offered when customizing any D-Pad grid slot (includes arrows + OK + actions). */
        fun dpadSlotOptionsFor(target: TvStore.Tv?, fallbackDevices: List<TvStore.Tv> = emptyList()): List<WidgetCommand> {
            if (target != null) {
                val caps = DeviceCapabilities.forDevice(target)
                return entries.filter { it.isSupportedInDpadGrid(caps) }
            }
            val capsList = fallbackDevices.map { DeviceCapabilities.forDevice(it) }
            if (capsList.isEmpty()) return entries.toList()
            return entries.filter { cmd -> capsList.any { cmd.isSupportedInDpadGrid(it) } }
        }

        fun requiresInputOverlay(cmd: WidgetCommand, target: TvStore.Tv?): Boolean =
            cmd == INPUT && target != null && DeviceCapabilities.forDevice(target).supportsLiveInputPicker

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

enum class LightsPowerMode(
    val id: String,
    @param:androidx.annotation.StringRes val labelRes: Int,
    @param:androidx.annotation.StringRes val shortLabelRes: Int,
) {
    TOGGLE("toggle", R.string.lights_mode_toggle, R.string.setup_type_lights),
    ON("on", R.string.lights_mode_on, R.string.lights_mode_on_short),
    OFF("off", R.string.lights_mode_off, R.string.lights_mode_off_short);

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

    fun defaultLabel(context: android.content.Context): String = when (this) {
        is DeviceCmd -> context.getString(command.shortLabelRes)
        is LaunchApp -> appTitle.ifBlank { context.getString(R.string.action_app_short) }
        is PcKeyShortcut -> shortcutLabel.ifBlank { spec }
        is LightsPower -> context.getString(mode.shortLabelRes)
        is LightsScene -> sceneName.ifBlank { context.getString(R.string.action_scene_short) }
        OpenRemote -> context.getString(R.string.action_remote_short)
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
    /** Custom 9-slot 3×3 grid when [kind] == [WidgetKind.DPAD_REMOTE]; empty = device defaults. */
    val dpadSlots: List<WidgetCommand> = emptyList(),
    /** Custom 0–5 bottom-bar buttons when [kind] == [WidgetKind.DPAD_REMOTE]; empty = device defaults unless [dpadBottomCustom] is true. */
    val dpadBottomButtons: List<WidgetCommand> = emptyList(),
    /** True when the user explicitly customized the D-Pad bottom bar (allows saving 0 buttons). */
    val dpadBottomCustom: Boolean = false,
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
        if (config.dpadSlots.size == WidgetCommand.DPAD_GRID_SIZE) {
            val slotsArr = JSONArray()
            config.dpadSlots.forEach { slotsArr.put(it.id) }
            o.put("dpadSlots", slotsArr)
        }
        if (config.dpadBottomCustom || config.dpadBottomButtons.isNotEmpty()) {
            val bottomArr = JSONArray()
            config.dpadBottomButtons.distinct().take(WidgetCommand.MAX_MINI_BUTTONS)
                .forEach { bottomArr.put(it.id) }
            o.put("dpadBottomButtons", bottomArr)
            o.put("dpadBottomCustom", true)
        }
        return o.toString()
    }

    private fun JSONObject.optCleanString(key: String, fallback: String = ""): String =
        if (isNull(key)) fallback else optString(key, fallback)

    fun parseJson(raw: String?, widgetId: Int, defaultKind: WidgetKind = WidgetKind.QUICK_ACTION): WidgetConfig {
        if (raw.isNullOrBlank()) {
            return WidgetConfig(widgetId = widgetId, kind = defaultKind)
        }
        return runCatching {
            val o = JSONObject(raw)
            val rawKind = o.optCleanString("kind", "")
            val kind = WidgetKind.entries.firstOrNull { it.id == rawKind } ?: defaultKind
            val targetDeviceId = o.optCleanString("targetDeviceId", "")
            val customLabel = o.optCleanString("customLabel", "")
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
            val slotsArr = o.optJSONArray("dpadSlots")
            val dpadSlots = if (slotsArr != null && slotsArr.length() == WidgetCommand.DPAD_GRID_SIZE) {
                val parsed = (0 until slotsArr.length()).mapNotNull { WidgetCommand.fromId(slotsArr.optString(it)) }
                if (parsed.size == WidgetCommand.DPAD_GRID_SIZE) parsed else emptyList()
            } else {
                emptyList()
            }
            val bottomArr = o.optJSONArray("dpadBottomButtons")
            val dpadBottomButtons = if (bottomArr != null) {
                buildList {
                    for (i in 0 until bottomArr.length()) {
                        WidgetCommand.fromId(bottomArr.optString(i))?.let { add(it) }
                    }
                }.distinct().take(WidgetCommand.MAX_MINI_BUTTONS)
            } else {
                emptyList()
            }
            val dpadBottomCustom = o.optBoolean("dpadBottomCustom", dpadBottomButtons.isNotEmpty())
            WidgetConfig(
                widgetId = widgetId,
                kind = kind,
                targetDeviceId = targetDeviceId,
                customLabel = customLabel,
                action = action,
                buttons = buttons,
                dpadSlots = dpadSlots,
                dpadBottomButtons = dpadBottomButtons,
                dpadBottomCustom = dpadBottomCustom,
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

/**
 * Pure per-button dimension calculations for home-screen widgets: shows button text labels
 * whenever the rendered button has enough width and height, and cleanly hides them when a
 * widget is resized too small so icons stay crisp and unclipped.
 */
object WidgetLayoutFit {

    data class QuickActionFit(
        val showTitle: Boolean,
        val showSubtitle: Boolean,
    )

    data class MiniRemoteFit(
        val showLabels: Boolean,
    )

    data class DpadRemoteFit(
        val showPadLabel: Boolean,
        val showGridLabels: Boolean,
        val showBottomRow: Boolean,
        val showBottomLabels: Boolean,
    )

    fun quickActionTitleMinSize(fontScale: Float = 1f): Pair<Int, Int> {
        val fs = fontScale.coerceAtLeast(1f)
        return kotlin.math.ceil(38f * fs).toInt() to kotlin.math.ceil(34f + 14f * fs).toInt() // 38×48dp at 1.0x
    }

    fun quickActionSubtitleMinSize(fontScale: Float = 1f): Pair<Int, Int> {
        val fs = fontScale.coerceAtLeast(1f)
        return kotlin.math.ceil(46f * fs).toInt() to kotlin.math.ceil(38f + 26f * fs).toInt() // 46×64dp at 1.0x
    }

    fun forQuickAction(
        widthDp: Int,
        heightDp: Int,
        hasSubtitle: Boolean,
        fontScale: Float = 1f,
    ): QuickActionFit {
        val (minWForTitle, minHForTitle) = quickActionTitleMinSize(fontScale)
        val showTitle = widthDp >= minWForTitle && heightDp >= minHForTitle

        val (minWForSub, minHForSub) = quickActionSubtitleMinSize(fontScale)
        val showSubtitle = hasSubtitle && showTitle && widthDp >= minWForSub && heightDp >= minHForSub
        return QuickActionFit(showTitle = showTitle, showSubtitle = showSubtitle)
    }

    fun miniRemoteMinSizeForLabels(
        buttonCount: Int,
        fontScale: Float = 1f,
    ): Pair<Int, Int> {
        val fs = fontScale.coerceAtLeast(1f)
        val count = buttonCount.coerceAtLeast(1)
        // Card padding: 16dp H, 8dp V; header + margin: 14dp V; 4dp gaps between buttons
        // Mirrors live preview: 18dp icon + 2dp gap + 9.5sp (~9.5dp, no font padding)
        val minW = kotlin.math.ceil(16f + (count - 1) * 4f + count * 30f * fs).toInt()
        val minH = kotlin.math.ceil(22f + 17f + 9f * fs).toInt() // 48dp at 1.0x
        return minW to minH
    }

    fun forMiniRemote(
        widthDp: Int,
        heightDp: Int,
        buttonCount: Int,
        fontScale: Float = 1f,
    ): MiniRemoteFit {
        val (minW, minH) = miniRemoteMinSizeForLabels(buttonCount, fontScale)
        return MiniRemoteFit(showLabels = widthDp >= minW && heightDp >= minH)
    }

    fun forDpadRemote(
        widthDp: Int,
        heightDp: Int,
        bottomButtonCount: Int,
        fontScale: Float = 1f,
    ): DpadRemoteFit {
        val fs = fontScale.coerceAtLeast(1f)
        val showBottomRow = bottomButtonCount > 0 && heightDp >= 200
        // Card padding: 20dp H, 20dp V; header 28dp + 8dp margin = 36dp; 6dp row gaps
        val availH = if (showBottomRow) {
            (heightDp - 20 - 36 - 18).coerceAtLeast(0).toFloat()
        } else {
            (heightDp - 20 - 36 - 12).coerceAtLeast(0).toFloat()
        }
        val totalWeight = if (showBottomRow) 3.85f else 3f
        val gridCellH = availH / totalWeight
        val gridCellW = (widthDp - 20 - 12) / 3f

        // Mirror live preview: 19dp icon + 2dp gap + 9.5sp (~11dp) label
        val minCellW = 34f * fs
        val minGridCellH = 20f + 12f * fs // 32dp at 1.0x
        val showGridLabels = gridCellW >= minCellW && gridCellH >= minGridCellH

        val showBottomLabels = if (showBottomRow) {
            val count = bottomButtonCount.coerceAtLeast(1)
            val bottomCellW = (widthDp - 20 - (count - 1) * 6) / count.toFloat()
            val bottomCellH = availH * (0.85f / totalWeight)
            // 18dp icon + 2dp gap + 9.5sp (~11dp) label
            val minBottomCellH = 19f + 12f * fs // 31dp at 1.0x
            bottomCellW >= minCellW && bottomCellH >= minBottomCellH
        } else {
            false
        }

        val showPadLabel = widthDp >= kotlin.math.ceil(170f * fs).toInt()
        return DpadRemoteFit(
            showPadLabel = showPadLabel,
            showGridLabels = showGridLabels,
            showBottomRow = showBottomRow,
            showBottomLabels = showBottomLabels,
        )
    }

    /**
     * Responsive breakpoint sizes `(widthDp, heightDp)` for Android 12+ `RemoteViews(Map<SizeF, RemoteViews>)`
     * covering every D-Pad state transition monotonically.
     */
    fun dpadResponsiveBreakpoints(
        bottomButtonCount: Int,
        fontScale: Float = 1f,
    ): List<Pair<Int, Int>> {
        val fs = fontScale.coerceAtLeast(1f)
        val padW = kotlin.math.ceil(170f * fs).toInt()
        val gridW = kotlin.math.ceil(32f + 3f * 34f * fs).toInt()
        val gridHNoBottom = kotlin.math.ceil(68f + 3f * (20f + 12f * fs)).toInt()
        val pts = LinkedHashSet<Pair<Int, Int>>()
        pts.add(0 to 0)
        pts.add(padW to 1)
        pts.add(gridW to gridHNoBottom)
        pts.add(maxOf(padW, gridW) to gridHNoBottom)
        if (bottomButtonCount > 0) {
            val bottomW = kotlin.math.ceil(20f + (bottomButtonCount - 1) * 6f + bottomButtonCount * 34f * fs).toInt()
            val bottomLabelH = kotlin.math.ceil(74f + (19f + 12f * fs) * (3.85f / 0.85f)).toInt()
            pts.add(1 to 200)
            pts.add(gridW to 200)
            pts.add(maxOf(padW, gridW) to 200)
            pts.add(bottomW to maxOf(200, bottomLabelH))
            pts.add(maxOf(padW, bottomW) to maxOf(200, bottomLabelH))
        }
        return pts.toList()
    }
}

