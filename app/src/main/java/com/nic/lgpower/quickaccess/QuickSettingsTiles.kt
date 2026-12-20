package com.nic.lgpower.quickaccess

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore

private val tileMainHandler = Handler(Looper.getMainLooper())

/**
 * Android Quick Settings Tiles (Feature #1):
 * - [TvPowerTileService] — toggles power on the configured or active TV/PC.
 * - [TvMuteTileService] — toggles mute on the configured or active TV/PC.
 * - [RemotePadTileService] — opens the floating Trackpad / Swipe Pad / D-Pad overlay.
 * - [LightsToggleTileService] — toggles the configured Smart Lights group (or all lights).
 *
 * All tiles identify their target device concisely via `label` + `subtitle` (`Device · Type`)
 * and automatically enter [Tile.STATE_UNAVAILABLE] ("Away" / "No Wi-Fi") without issuing any
 * network traffic when the phone is away from home Wi-Fi or the target cannot be reached —
 * saving battery while preserving the user's pinned tile placement in Quick Settings.
 */
class TvPowerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile(allowAsyncProbe = true)
    }

    override fun onClick() {
        super.onClick()
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        if (!QuickAccessPrefs.isQsPowerEnabled(prefs)) {
            refreshTile(allowAsyncProbe = false)
            return
        }
        val configuredId = QuickAccessPrefs.getQsPowerTargetId(prefs)
        val target = resolvePowerTarget(prefs, configuredId)
        if (target == null || !HomeNetworkDetector.checkTargetReachability(this, prefs, target).isAvailable) {
            refreshTile(allowAsyncProbe = false)
            return
        }

        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }

        AppExecutors.io {
            val outcome = QuickActionExecutor.executeAction(
                this,
                prefs,
                target.id,
                QuickAccessPrefs.MiniAction.POWER,
            )
            tileMainHandler.post {
                refreshTile(allowAsyncProbe = false)
                val msg = if (outcome.ok) {
                    "Power sent to ${outcome.deviceName ?: "device"}"
                } else {
                    outcome.message ?: "Could not reach device"
                }
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshTile(allowAsyncProbe: Boolean) {
        val tile = qsTile ?: return
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        val enabled = QuickAccessPrefs.isQsPowerEnabled(prefs)
        val target = resolvePowerTarget(prefs, QuickAccessPrefs.getQsPowerTargetId(prefs))
        val caps = DeviceCapabilities.forDevice(target)
        val reachability = applyControllableTile(
            context = this,
            prefs = prefs,
            tile = tile,
            enabled = enabled,
            target = target,
            label = if (target != null && caps.isPc) "PC Sleep" else "TV Power",
            iconRes = R.drawable.ic_power,
        )
        if (allowAsyncProbe && enabled && target != null && !reachability.isAvailable) {
            scheduleAsyncHomeProbeIfNeeded(this, prefs, target) { refreshTile(allowAsyncProbe = false) }
        }
    }

    private fun resolvePowerTarget(prefs: SharedPreferences, configuredId: String): TvStore.Tv? {
        val powerCapable = QuickAccessPrefs.controllableDevices(prefs)
            .filter { DeviceCapabilities.forDevice(it).supportsPower }
        if (powerCapable.isEmpty()) return null
        if (configuredId.isNotBlank()) {
            powerCapable.firstOrNull { it.id == configuredId }?.let { return it }
        }
        val activeId = TvStore.activeId(prefs)
        if (!activeId.isNullOrBlank()) {
            powerCapable.firstOrNull { it.id == activeId }?.let { return it }
        }
        return powerCapable.first()
    }
}

class TvMuteTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile(allowAsyncProbe = true)
    }

    override fun onClick() {
        super.onClick()
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        if (!QuickAccessPrefs.isQsMuteEnabled(prefs)) {
            refreshTile(allowAsyncProbe = false)
            return
        }
        val targetId = QuickAccessPrefs.getQsMuteTargetId(prefs)
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
        if (!HomeNetworkDetector.checkTargetReachability(this, prefs, target).isAvailable) {
            refreshTile(allowAsyncProbe = false)
            return
        }

        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }

        AppExecutors.io {
            val outcome = QuickActionExecutor.executeAction(
                this,
                prefs,
                targetId,
                QuickAccessPrefs.MiniAction.MUTE,
            )
            tileMainHandler.post {
                refreshTile(allowAsyncProbe = false)
                val msg = if (outcome.ok) {
                    "Mute toggled on ${outcome.deviceName ?: "device"}"
                } else {
                    outcome.message ?: "Could not reach device"
                }
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshTile(allowAsyncProbe: Boolean) {
        val tile = qsTile ?: return
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        val enabled = QuickAccessPrefs.isQsMuteEnabled(prefs)
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getQsMuteTargetId(prefs))
        val caps = DeviceCapabilities.forDevice(target)
        val reachability = applyControllableTile(
            context = this,
            prefs = prefs,
            tile = tile,
            enabled = enabled,
            target = target,
            label = if (target != null && caps.isPc) "PC Mute" else "TV Mute",
            iconRes = R.drawable.ic_android_mute,
        )
        if (allowAsyncProbe && enabled && target != null && !reachability.isAvailable) {
            scheduleAsyncHomeProbeIfNeeded(this, prefs, target) { refreshTile(allowAsyncProbe = false) }
        }
    }
}

class LightsToggleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile(queryLive = true, allowAsyncProbe = true)
    }

    override fun onClick() {
        super.onClick()
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        if (!QuickAccessPrefs.isQsLightsEnabled(prefs)) {
            refreshTile(queryLive = false, allowAsyncProbe = false)
            return
        }
        val (profile, _) = QuickAccessPrefs.resolveLightsTarget(prefs)
        if (!HomeNetworkDetector.checkTargetReachability(this, prefs, profile).isAvailable) {
            refreshTile(queryLive = false, allowAsyncProbe = false)
            return
        }

        qsTile?.apply {
            state = if (state == Tile.STATE_ACTIVE) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            updateTile()
        }
        AppExecutors.io {
            val outcome = QuickActionExecutor.toggleLights(this, prefs)
            tileMainHandler.post {
                applyLightsState(
                    label = outcome.label,
                    isOn = outcome.isOn,
                    enabled = true,
                    hasLights = true,
                    reachability = HomeNetworkDetector.Reachability.AVAILABLE,
                )
                if (!outcome.ok && outcome.message != null) {
                    Toast.makeText(applicationContext, outcome.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun refreshTile(queryLive: Boolean, allowAsyncProbe: Boolean) {
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        val enabled = QuickAccessPrefs.isQsLightsEnabled(prefs)
        val (profile, group) = QuickAccessPrefs.resolveLightsTarget(prefs)
        val hasLights = profile != null && SmartHomeStore.loadDevices(prefs, profile.id).isNotEmpty()
        val label = group?.name ?: profile?.name ?: "Smart Lights"
        val reachability = if (enabled && hasLights) {
            HomeNetworkDetector.checkTargetReachability(this, prefs, profile)
        } else {
            HomeNetworkDetector.Reachability.NO_TARGET
        }

        applyLightsState(label, isOn = null, enabled = enabled, hasLights = hasLights, reachability = reachability)

        if (enabled && hasLights && !reachability.isAvailable) {
            if (allowAsyncProbe) {
                scheduleAsyncHomeProbeIfNeeded(this, prefs, profile) {
                    refreshTile(queryLive = true, allowAsyncProbe = false)
                }
            }
            return
        }

        if (queryLive && enabled && hasLights) {
            AppExecutors.io {
                val (liveLabel, isOn) = QuickActionExecutor.queryLightsOn(this, prefs)
                tileMainHandler.post {
                    applyLightsState(
                        label = liveLabel,
                        isOn = isOn,
                        enabled = true,
                        hasLights = true,
                        reachability = HomeNetworkDetector.Reachability.AVAILABLE,
                    )
                }
            }
        }
    }

    private fun applyLightsState(
        label: String,
        isOn: Boolean?,
        enabled: Boolean,
        hasLights: Boolean,
        reachability: HomeNetworkDetector.Reachability,
    ) {
        val tile = qsTile ?: return
        tile.label = "Lights"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !enabled -> "Disabled"
                !hasLights -> "No lights"
                !reachability.isAvailable -> "${reachability.shortStatus} · $label"
                isOn == true -> "$label · On"
                isOn == false -> "$label · Off"
                else -> label
            }
        }
        tile.state = when {
            !enabled || !hasLights || !reachability.isAvailable -> Tile.STATE_UNAVAILABLE
            isOn == true -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}

/**
 * Quick Settings Tile that collapses the shade and launches the lightweight floating
 * [QuickPadActivity] overlay (Trackpad, Swipe Pad, or D-Pad adapted to the target device).
 */
class RemotePadTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile(allowAsyncProbe = true)
    }

    override fun onClick() {
        super.onClick()
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        if (!QuickAccessPrefs.isQsPadEnabled(prefs)) {
            refreshTile(allowAsyncProbe = false)
            return
        }
        val targetId = QuickAccessPrefs.getQsPadTargetId(prefs)
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
        if (!HomeNetworkDetector.checkTargetReachability(this, prefs, target).isAvailable) {
            refreshTile(allowAsyncProbe = false)
            return
        }

        val startMode = QuickAccessPrefs.getQsPadMode(prefs)
        val padIntent = QuickPadActivity.createIntent(this, targetId, startMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                4399,
                padIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(padIntent)
        }
    }

    private fun refreshTile(allowAsyncProbe: Boolean) {
        val tile = qsTile ?: return
        val prefs = getSharedPreferences("webos", MODE_PRIVATE)
        val enabled = QuickAccessPrefs.isQsPadEnabled(prefs)
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getQsPadTargetId(prefs))
        val caps = DeviceCapabilities.forDevice(target)
        val configuredMode = QuickAccessPrefs.getQsPadMode(prefs)
        val effectiveMode = if (configuredMode == QuickAccessPrefs.PadStartMode.AUTO) {
            QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        } else {
            configuredMode
        }
        val padTileLabel = if (target != null) {
            QuickAccessPrefs.padModeFullLabel(effectiveMode, caps)
        } else {
            "Remote Pad"
        }
        val padIconRes = if (target != null) {
            QuickAccessPrefs.padModeIcon(effectiveMode)
        } else {
            R.drawable.ic_touchpad
        }
        val reachability = applyControllableTile(
            context = this,
            prefs = prefs,
            tile = tile,
            enabled = enabled,
            target = target,
            label = padTileLabel,
            iconRes = padIconRes,
        )
        if (allowAsyncProbe && enabled && target != null && !reachability.isAvailable) {
            scheduleAsyncHomeProbeIfNeeded(this, prefs, target) { refreshTile(allowAsyncProbe = false) }
        }
    }
}

private fun applyControllableTile(
    context: Context,
    prefs: SharedPreferences,
    tile: Tile,
    enabled: Boolean,
    target: TvStore.Tv?,
    label: String,
    iconRes: Int,
): HomeNetworkDetector.Reachability {
    val reachability = if (enabled && target != null) {
        HomeNetworkDetector.checkTargetReachability(context, prefs, target)
    } else {
        HomeNetworkDetector.Reachability.NO_TARGET
    }
    tile.label = label
    tile.icon = Icon.createWithResource(context, iconRes)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        tile.subtitle = when {
            !enabled -> "Disabled"
            target == null -> "No device"
            !reachability.isAvailable -> "${reachability.shortStatus} · ${target.name}"
            else -> DeviceCapabilities.compactDeviceTag(target)
        }
    }
    tile.state = if (enabled && target != null && reachability.isAvailable) {
        Tile.STATE_INACTIVE
    } else {
        Tile.STATE_UNAVAILABLE
    }
    tile.updateTile()
    return reachability
}

private fun scheduleAsyncHomeProbeIfNeeded(
    context: Context,
    prefs: SharedPreferences,
    target: TvStore.Tv?,
    onNowAvailable: () -> Unit,
) {
    if (!HomeNetworkDetector.needsAsyncProbe(context, prefs, target)) return
    val appCtx = context.applicationContext
    AppExecutors.io {
        val probed = HomeNetworkDetector.checkTargetReachability(
            appCtx,
            prefs,
            target,
            allowQuickProbe = true,
        )
        if (probed.isAvailable) {
            tileMainHandler.post { onNowAvailable() }
        }
    }
}

/**
 * Helper to trigger Android 13+'s system "Add Quick Settings Tile?" prompt directly from Settings,
 * with a clean fallback toast on Android 8–12.
 */
object QuickSettingsTileHelper {
    fun requestAddTile(
        context: Context,
        serviceClass: Class<out TileService>,
        label: String,
        iconRes: Int,
        onResult: ((String) -> Unit)? = null,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sbm = context.getSystemService(StatusBarManager::class.java)
            if (sbm != null) {
                val cn = ComponentName(context.applicationContext, serviceClass)
                val icon = Icon.createWithResource(context.applicationContext, iconRes)
                sbm.requestAddTileService(cn, label, icon, context.mainExecutor) { code ->
                    val msg = when (code) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "$label tile added to Quick Settings"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "$label tile is already in Quick Settings"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "$label tile was not added"
                        else -> "Could not add $label tile"
                    }
                    onResult?.invoke(msg)
                }
                return
            }
        }
        onResult?.invoke("Swipe down from the top of your screen, tap Edit, and drag \"$label\" into Quick Settings")
    }
}
