package com.nic.lgpower.devices.common

import android.content.Context
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.network.WakeOnLan

/**
 * Shared Wake-on-LAN helper for LAN-controlled TVs and PCs.
 */
internal object PowerToggleHelper {

    fun sendWol(
        context: Context,
        ip: String,
        macRaw: String,
        repeats: Int = 1,
        noMacError: String = "No MAC address saved for Wake-on-LAN",
    ): CommandResult {
        if (macRaw.isBlank()) return CommandResult.Error(noMacError)
        val sent = WakeOnLan.send(context, ip, macRaw, repeats = repeats)
        return if (sent) CommandResult.Success else CommandResult.Error("Wake-on-LAN packet failed")
    }
}
