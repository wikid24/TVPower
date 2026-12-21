package com.nic.lgpower.core

import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Device-agnostic launchable app / game shortcut model shared across LG webOS, Samsung Tizen,
 * Roku ECP, NVIDIA Shield / Android TV, and Wi-Fi PC (`pc-server`).
 */
data class DeviceApp(
    val id: String,
    val title: String,
    val iconUrl: String? = null,
)

/**
 * Device-agnostic external input source model (e.g. HDMI 1–4, Live TV) shared across LG webOS
 * and Roku TVs.
 */
data class DeviceInputSource(
    val id: String,
    val label: String,
)

/**
 * Device-agnostic command outcome shared across remote drivers, widgets, and Lock Screen Remote.
 */
sealed class CommandResult {
    object Success : CommandResult()
    object NeedsPairing : CommandResult()
    data class Error(val message: String) : CommandResult()

    val isSuccess: Boolean get() = this is Success

    fun errorMessageOrNull(deviceName: String): String? = when (this) {
        is Success -> null
        is NeedsPairing -> "$deviceName needs pairing — open the app"
        is Error -> message.ifBlank { "Could not reach $deviceName" }
    }
}

fun WebOsClient.Result.toCommandResult(): CommandResult = when (this) {
    WebOsClient.Result.Success -> CommandResult.Success
    WebOsClient.Result.NeedsPairing -> CommandResult.NeedsPairing
    is WebOsClient.Result.Error -> CommandResult.Error(message)
}

fun SamsungTvClient.Result.toCommandResult(): CommandResult = when (this) {
    SamsungTvClient.Result.Success -> CommandResult.Success
    is SamsungTvClient.Result.Error -> CommandResult.Error(message)
}

fun CommandResult.toWebOsResult(): WebOsClient.Result = when (this) {
    CommandResult.Success -> WebOsClient.Result.Success
    CommandResult.NeedsPairing -> WebOsClient.Result.NeedsPairing
    is CommandResult.Error -> WebOsClient.Result.Error(message)
}
