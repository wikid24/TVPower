package com.nic.lgpower.devices.pc

import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.nic.lgpower.R
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Models, XInput bitmasks, presets, and SharedPreferences persistence for TV Power's
 * Hybrid Gamepad Mode (Native Virtual Xbox 360 + zero-driver Keyboard & Mouse Mode).
 */
object GamepadXInput {
    const val DPAD_UP = 0x0001
    const val DPAD_DOWN = 0x0002
    const val DPAD_LEFT = 0x0004
    const val DPAD_RIGHT = 0x0008
    const val START = 0x0010
    const val BACK = 0x0020
    const val LEFT_THUMB = 0x0040
    const val RIGHT_THUMB = 0x0080
    const val LEFT_SHOULDER = 0x0100
    const val RIGHT_SHOULDER = 0x0200
    const val GUIDE = 0x0400
    const val A = 0x1000
    const val B = 0x2000
    const val X = 0x4000
    const val Y = 0x8000

    fun applyDeadzone(x: Float, y: Float, deadzone: Float = 0.12f): Pair<Float, Float> {
        val mag = hypot(x.toDouble(), y.toDouble()).toFloat()
        if (mag <= deadzone) return 0f to 0f
        val clamped = mag.coerceAtMost(1f)
        val scaled = ((clamped - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val factor = scaled / mag
        return (x * factor).coerceIn(-1f, 1f) to (y * factor).coerceIn(-1f, 1f)
    }

    /** Converts normalized [-1, 1] stick coordinate to signed 16-bit XInput axis. */
    fun axisToShort(v: Float): Int =
        (v.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
}

enum class GamepadControlMode(val id: String) {
    XBOX_360("xbox360"),
    KEYBOARD_MOUSE("kbm");

    companion object {
        fun fromId(raw: String?): GamepadControlMode =
            entries.firstOrNull { it.id == raw } ?: XBOX_360
    }
}

enum class GamepadButton(val id: String, val shortLabel: String, val xinputBit: Int = 0) {
    A("a", "A", GamepadXInput.A),
    B("b", "B", GamepadXInput.B),
    X("x", "X", GamepadXInput.X),
    Y("y", "Y", GamepadXInput.Y),
    LB("lb", "LB", GamepadXInput.LEFT_SHOULDER),
    RB("rb", "RB", GamepadXInput.RIGHT_SHOULDER),
    LT("lt", "LT"),
    RT("rt", "RT"),
    BACK("back", "Back", GamepadXInput.BACK),
    START("start", "Start", GamepadXInput.START),
    L3("l3", "L3", GamepadXInput.LEFT_THUMB),
    R3("r3", "R3", GamepadXInput.RIGHT_THUMB),
    DPAD_UP("dpad_up", "D-Up", GamepadXInput.DPAD_UP),
    DPAD_DOWN("dpad_down", "D-Down", GamepadXInput.DPAD_DOWN),
    DPAD_LEFT("dpad_left", "D-Left", GamepadXInput.DPAD_LEFT),
    DPAD_RIGHT("dpad_right", "D-Right", GamepadXInput.DPAD_RIGHT),
    LS_UP("ls_up", "LS Up"),
    LS_DOWN("ls_down", "LS Down"),
    LS_LEFT("ls_left", "LS Left"),
    LS_RIGHT("ls_right", "LS Right"),
}

sealed class GamepadBinding(val token: String, val shortLabel: String) {
    data object None : GamepadBinding("none", "—")
    data class Key(val hidCode: Int, val label: String) : GamepadBinding("k:$hidCode", label)
    data class Modifier(val modBit: Int, val label: String) : GamepadBinding("m:$modBit", label)
    data class MouseBtn(val buttonBit: Int, val label: String) : GamepadBinding("b:$buttonBit", label)

    companion object {
        private const val KEY_A = 0x04
        private const val KEY_1 = 0x1E
        private const val KEY_0 = 0x27

        val ALL_BINDABLE_OPTIONS: List<GamepadBinding> = buildList {
            add(None)
            add(MouseBtn(HidProtocol.MOUSE_LEFT, "LMB"))
            add(MouseBtn(HidProtocol.MOUSE_RIGHT, "RMB"))
            add(MouseBtn(HidProtocol.MOUSE_MIDDLE, "MMB"))
            add(Key(HidProtocol.KEY_SPACE, "Space"))
            add(Key(HidProtocol.KEY_ENTER, "Enter"))
            add(Key(HidProtocol.KEY_ESC, "Esc"))
            add(Key(HidProtocol.KEY_TAB, "Tab"))
            add(Modifier(HidProtocol.MOD_LEFT_SHIFT, "Shift"))
            add(Modifier(HidProtocol.MOD_LEFT_CTRL, "Ctrl"))
            add(Modifier(HidProtocol.MOD_LEFT_ALT, "Alt"))
            add(Key(HidProtocol.KEY_UP, "↑"))
            add(Key(HidProtocol.KEY_DOWN, "↓"))
            add(Key(HidProtocol.KEY_LEFT, "←"))
            add(Key(HidProtocol.KEY_RIGHT, "→"))
            for (c in 'A'..'Z') {
                add(Key(KEY_A + (c - 'A'), c.toString()))
            }
            for (n in 1..9) {
                add(Key(KEY_1 + (n - 1), n.toString()))
            }
            add(Key(KEY_0, "0"))
            add(Key(HidProtocol.KEY_BACKSPACE, "Bksp"))
        }

        private val byToken: Map<String, GamepadBinding> = ALL_BINDABLE_OPTIONS.associateBy { it.token }

        fun fromToken(token: String?): GamepadBinding = byToken[token] ?: None

        fun letter(ch: Char): Key {
            val u = ch.uppercaseChar()
            require(u in 'A'..'Z')
            return Key(KEY_A + (u - 'A'), u.toString())
        }

        fun digit(n: Int): Key =
            if (n == 0) Key(KEY_0, "0") else Key(KEY_1 + (n - 1), n.toString())
    }
}

enum class GamepadPreset(val id: String, @param:StringRes val labelRes: Int) {
    FPS("fps", R.string.pc_gamepad_preset_fps),
    PLATFORMER("platformer", R.string.pc_gamepad_preset_platformer),
    RETRO("retro", R.string.pc_gamepad_preset_retro),
    CUSTOM("custom", R.string.pc_gamepad_preset_custom);

    fun defaultBindings(): Map<GamepadButton, GamepadBinding> = when (this) {
        FPS, CUSTOM -> mapOf(
            GamepadButton.LS_UP to GamepadBinding.letter('W'),
            GamepadButton.LS_DOWN to GamepadBinding.letter('S'),
            GamepadButton.LS_LEFT to GamepadBinding.letter('A'),
            GamepadButton.LS_RIGHT to GamepadBinding.letter('D'),
            GamepadButton.RT to GamepadBinding.MouseBtn(HidProtocol.MOUSE_LEFT, "LMB"),
            GamepadButton.LT to GamepadBinding.MouseBtn(HidProtocol.MOUSE_RIGHT, "RMB"),
            GamepadButton.A to GamepadBinding.Key(HidProtocol.KEY_SPACE, "Space"),
            GamepadButton.B to GamepadBinding.Modifier(HidProtocol.MOD_LEFT_CTRL, "Ctrl"),
            GamepadButton.X to GamepadBinding.letter('R'),
            GamepadButton.Y to GamepadBinding.letter('E'),
            GamepadButton.LB to GamepadBinding.letter('Q'),
            GamepadButton.RB to GamepadBinding.letter('F'),
            GamepadButton.L3 to GamepadBinding.Modifier(HidProtocol.MOD_LEFT_SHIFT, "Shift"),
            GamepadButton.R3 to GamepadBinding.letter('V'),
            GamepadButton.START to GamepadBinding.Key(HidProtocol.KEY_ESC, "Esc"),
            GamepadButton.BACK to GamepadBinding.Key(HidProtocol.KEY_TAB, "Tab"),
            GamepadButton.DPAD_UP to GamepadBinding.digit(1),
            GamepadButton.DPAD_RIGHT to GamepadBinding.digit(2),
            GamepadButton.DPAD_DOWN to GamepadBinding.digit(3),
            GamepadButton.DPAD_LEFT to GamepadBinding.digit(4),
        )
        PLATFORMER -> mapOf(
            GamepadButton.LS_UP to GamepadBinding.Key(HidProtocol.KEY_UP, "↑"),
            GamepadButton.LS_DOWN to GamepadBinding.Key(HidProtocol.KEY_DOWN, "↓"),
            GamepadButton.LS_LEFT to GamepadBinding.Key(HidProtocol.KEY_LEFT, "←"),
            GamepadButton.LS_RIGHT to GamepadBinding.Key(HidProtocol.KEY_RIGHT, "→"),
            GamepadButton.DPAD_UP to GamepadBinding.Key(HidProtocol.KEY_UP, "↑"),
            GamepadButton.DPAD_DOWN to GamepadBinding.Key(HidProtocol.KEY_DOWN, "↓"),
            GamepadButton.DPAD_LEFT to GamepadBinding.Key(HidProtocol.KEY_LEFT, "←"),
            GamepadButton.DPAD_RIGHT to GamepadBinding.Key(HidProtocol.KEY_RIGHT, "→"),
            GamepadButton.A to GamepadBinding.Key(HidProtocol.KEY_SPACE, "Space"),
            GamepadButton.B to GamepadBinding.Modifier(HidProtocol.MOD_LEFT_SHIFT, "Shift"),
            GamepadButton.X to GamepadBinding.letter('Z'),
            GamepadButton.Y to GamepadBinding.letter('X'),
            GamepadButton.LB to GamepadBinding.letter('Q'),
            GamepadButton.RB to GamepadBinding.letter('E'),
            GamepadButton.LT to GamepadBinding.letter('C'),
            GamepadButton.RT to GamepadBinding.letter('F'),
            GamepadButton.L3 to GamepadBinding.Modifier(HidProtocol.MOD_LEFT_CTRL, "Ctrl"),
            GamepadButton.R3 to GamepadBinding.Key(HidProtocol.KEY_TAB, "Tab"),
            GamepadButton.START to GamepadBinding.Key(HidProtocol.KEY_ESC, "Esc"),
            GamepadButton.BACK to GamepadBinding.Key(HidProtocol.KEY_ENTER, "Enter"),
        )
        RETRO -> mapOf(
            GamepadButton.LS_UP to GamepadBinding.Key(HidProtocol.KEY_UP, "↑"),
            GamepadButton.LS_DOWN to GamepadBinding.Key(HidProtocol.KEY_DOWN, "↓"),
            GamepadButton.LS_LEFT to GamepadBinding.Key(HidProtocol.KEY_LEFT, "←"),
            GamepadButton.LS_RIGHT to GamepadBinding.Key(HidProtocol.KEY_RIGHT, "→"),
            GamepadButton.DPAD_UP to GamepadBinding.Key(HidProtocol.KEY_UP, "↑"),
            GamepadButton.DPAD_DOWN to GamepadBinding.Key(HidProtocol.KEY_DOWN, "↓"),
            GamepadButton.DPAD_LEFT to GamepadBinding.Key(HidProtocol.KEY_LEFT, "←"),
            GamepadButton.DPAD_RIGHT to GamepadBinding.Key(HidProtocol.KEY_RIGHT, "→"),
            GamepadButton.A to GamepadBinding.letter('Z'),
            GamepadButton.B to GamepadBinding.letter('X'),
            GamepadButton.X to GamepadBinding.letter('A'),
            GamepadButton.Y to GamepadBinding.letter('S'),
            GamepadButton.LB to GamepadBinding.letter('Q'),
            GamepadButton.RB to GamepadBinding.letter('W'),
            GamepadButton.LT to GamepadBinding.digit(1),
            GamepadButton.RT to GamepadBinding.digit(2),
            GamepadButton.L3 to GamepadBinding.None,
            GamepadButton.R3 to GamepadBinding.None,
            GamepadButton.START to GamepadBinding.Key(HidProtocol.KEY_ENTER, "Enter"),
            GamepadButton.BACK to GamepadBinding.Modifier(HidProtocol.MOD_LEFT_SHIFT, "Shift"),
        )
    }

    companion object {
        fun fromId(raw: String?): GamepadPreset =
            entries.firstOrNull { it.id == raw } ?: FPS
    }
}

/** Mutable controller state updated by [com.nic.lgpower.ui.pc.GamepadView] with zero allocations. */
class GamepadLiveState {
    var buttons: Int = 0
    var lt: Int = 0 // 0..255
    var rt: Int = 0 // 0..255
    var lx: Float = 0f // -1..1 (right positive)
    var ly: Float = 0f // -1..1 (up positive)
    var rx: Float = 0f // -1..1 (right positive)
    var ry: Float = 0f // -1..1 (up positive)

    fun reset() {
        buttons = 0
        lt = 0
        rt = 0
        lx = 0f
        ly = 0f
        rx = 0f
        ry = 0f
    }

    fun hasStickMotion(): Boolean =
        abs(rx) > 0.01f || abs(ry) > 0.01f || abs(lx) > 0.01f || abs(ly) > 0.01f
}

object GamepadPrefs {
    private const val KEY_MODE = "pc_gamepad_mode"
    private const val KEY_PRESET = "pc_gamepad_preset"
    private const val KEY_CUSTOM_MAP = "pc_gamepad_custom_map"
    private const val KEY_LOOK_SENS = "pc_gamepad_look_sens"

    fun getMode(prefs: SharedPreferences): GamepadControlMode =
        GamepadControlMode.fromId(prefs.getString(KEY_MODE, null))

    fun setMode(prefs: SharedPreferences, mode: GamepadControlMode) {
        prefs.edit { putString(KEY_MODE, mode.id) }
    }

    fun getPreset(prefs: SharedPreferences): GamepadPreset =
        GamepadPreset.fromId(prefs.getString(KEY_PRESET, null))

    fun setPreset(prefs: SharedPreferences, preset: GamepadPreset) {
        prefs.edit { putString(KEY_PRESET, preset.id) }
    }

    fun getLookSensitivity(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_LOOK_SENS, 14).coerceIn(4, 35)

    fun setLookSensitivity(prefs: SharedPreferences, value: Int) {
        prefs.edit { putInt(KEY_LOOK_SENS, value.coerceIn(4, 35)) }
    }

    fun loadBindings(prefs: SharedPreferences, preset: GamepadPreset): Map<GamepadButton, GamepadBinding> {
        val base = preset.defaultBindings().toMutableMap()
        if (preset != GamepadPreset.CUSTOM) return base
        val raw = prefs.getString(KEY_CUSTOM_MAP, null) ?: return base
        runCatching {
            val obj = JSONObject(raw)
            GamepadButton.entries.forEach { btn ->
                if (obj.has(btn.id)) {
                    base[btn.id.let { btn }] = GamepadBinding.fromToken(obj.optString(btn.id))
                }
            }
        }
        return base
    }

    fun saveCustomBindings(prefs: SharedPreferences, map: Map<GamepadButton, GamepadBinding>) {
        val obj = JSONObject()
        map.forEach { (btn, binding) ->
            obj.put(btn.id, binding.token)
        }
        prefs.edit {
            putString(KEY_CUSTOM_MAP, obj.toString())
            putString(KEY_PRESET, GamepadPreset.CUSTOM.id)
        }
    }
}
