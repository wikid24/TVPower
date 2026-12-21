package com.nic.lgpower.core

import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient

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
