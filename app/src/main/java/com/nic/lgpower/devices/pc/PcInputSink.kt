package com.nic.lgpower.devices.pc

/**
 * Common low-latency PC mouse + keyboard input interface implemented by both
 * [BluetoothHidClient] (Bluetooth HID) and [WifiPcClient] (Wi-Fi companion server).
 * Lets [PcTouchpadGesture] and the PC remote UI drive either transport identically.
 */
interface PcInputSink {
    fun isConnected(): Boolean
    fun wakeLink() {}
    fun move(dx: Int, dy: Int)
    fun scroll(wheel: Int, pan: Int = 0)
    fun setMouseButton(buttonBit: Int, down: Boolean)
    fun click(buttonBit: Int)
    fun setModifier(modBit: Int, down: Boolean)
    /** Holds or releases a standard USB HID key (used by Gamepad Keyboard+Mouse Mode). */
    fun sendKeyState(keyCode: Int, down: Boolean) {
        if (down) sendKeyTap(keyCode)
    }
    fun sendKeyTap(keyCode: Int, modifiers: Int = 0)
    /** Fast repeated key tap for text-editing cursor movement and multi-backspace. */
    fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int = 0) {
        repeat(count.coerceAtLeast(0)) { sendKeyTap(keyCode, modifiers) }
    }
    fun sendShortcut(parsed: HidProtocol.ParsedShortcut)
    fun sendText(text: String)
    fun sendSystemAction(actionId: Int): Boolean = false
    fun currentLedMask(): Int = 0
    fun releaseAll()
}
