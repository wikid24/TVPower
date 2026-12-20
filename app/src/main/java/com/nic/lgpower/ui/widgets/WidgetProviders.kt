package com.nic.lgpower.ui.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickPadActivity
import com.nic.lgpower.ui.theme.IconRenderer

/**
 * 1×1 / 2×1 reconfigurable single-tap action widget (Device command, App shortcut,
 * Smart Lights toggle/scene, or Open Remote).
 */
class QuickActionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
        appWidgetIds.forEach { WidgetRenderer.updateQuickAction(context, appWidgetManager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        WidgetRenderer.updateQuickAction(context, appWidgetManager, appWidgetId, newOptions)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * 4×1 / 4×2 reconfigurable multi-button home-screen remote bar (1–5 customizable buttons).
 */
class MiniRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
        appWidgetIds.forEach { WidgetRenderer.updateMiniRemote(context, appWidgetManager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        WidgetRenderer.updateMiniRemote(context, appWidgetManager, appWidgetId, newOptions)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * 3×3 / 4×3 reconfigurable home-screen D-Pad widget with OK, Back, Home, Volume,
 * optional Power/Mute/Play row, and a 1-tap Swipe/Trackpad overlay button.
 */
class DpadRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
        appWidgetIds.forEach { WidgetRenderer.updateDpadRemote(context, appWidgetManager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        WidgetRenderer.updateDpadRemote(context, appWidgetManager, appWidgetId, newOptions)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("webos", Context.MODE_PRIVATE)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * Shared widget renderer & broadcast-PendingIntent factory for all TVPower widgets.
 */
object WidgetRenderer {

    private val MINI_BTN_IDS = intArrayOf(
        R.id.widget_mini_btn_0, R.id.widget_mini_btn_1, R.id.widget_mini_btn_2,
        R.id.widget_mini_btn_3, R.id.widget_mini_btn_4,
    )
    private val MINI_ICON_IDS = intArrayOf(
        R.id.widget_mini_icon_0, R.id.widget_mini_icon_1, R.id.widget_mini_icon_2,
        R.id.widget_mini_icon_3, R.id.widget_mini_icon_4,
    )
    private val MINI_LABEL_IDS = intArrayOf(
        R.id.widget_mini_label_0, R.id.widget_mini_label_1, R.id.widget_mini_label_2,
        R.id.widget_mini_label_3, R.id.widget_mini_label_4,
    )

    private const val AWAY_DOT_COLOR = 0xFF666666.toInt()

    /** Returns true if the user has at least one TVPower home-screen widget placed. */
    fun hasAnyWidgets(context: Context): Boolean {
        val appCtx = context.applicationContext
        val mgr = runCatching { AppWidgetManager.getInstance(appCtx) }.getOrNull() ?: return false
        val providers = listOf(
            QuickActionWidgetProvider::class.java,
            MiniRemoteWidgetProvider::class.java,
            DpadRemoteWidgetProvider::class.java,
        )
        return providers.any { cls ->
            runCatching { mgr.getAppWidgetIds(ComponentName(appCtx, cls)).isNotEmpty() }.getOrDefault(false)
        }
    }

    /** Refreshes every placed Quick Action, Mini Remote, and D-Pad widget. */
    fun refreshAll(context: Context) {
        val appCtx = context.applicationContext
        val mgr = runCatching { AppWidgetManager.getInstance(appCtx) }.getOrNull() ?: return
        runCatching {
            mgr.getAppWidgetIds(ComponentName(appCtx, QuickActionWidgetProvider::class.java))
                .forEach { updateQuickAction(appCtx, mgr, it) }
        }
        runCatching {
            mgr.getAppWidgetIds(ComponentName(appCtx, MiniRemoteWidgetProvider::class.java))
                .forEach { updateMiniRemote(appCtx, mgr, it) }
        }
        runCatching {
            mgr.getAppWidgetIds(ComponentName(appCtx, DpadRemoteWidgetProvider::class.java))
                .forEach { updateDpadRemote(appCtx, mgr, it) }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun updateQuickAction(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("webos", Context.MODE_PRIVATE)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.QUICK_ACTION)

        val views = RemoteViews(appCtx.packageName, R.layout.widget_quick_action)
        val target = resolveQuickActionTarget(prefs, cfg)
        val targetCaps = target?.let { DeviceCapabilities.forDevice(it) }
        val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        val action = cfg.action
        val autoTitle = when (action) {
            is WidgetAction.DeviceCmd -> if (action.command == WidgetCommand.OPEN_PAD && target != null) {
                QuickAccessPrefs.padModeShortLabel(preferredPad, targetCaps)
            } else {
                action.command.shortLabelFor(targetCaps)
            }
            else -> action.defaultLabel()
        }
        val title = cfg.customLabel.ifBlank { autoTitle }
        views.setTextViewText(R.id.widget_qa_title, title)

        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val baseSubtitle = resolveQuickActionSubtitle(prefs, cfg)
        val displaySubtitle = when {
            !reachability.isAvailable && target != null -> reachability.shortStatus
            baseSubtitle.equals(title, ignoreCase = true) ->
                target?.let { DeviceCapabilities.forDevice(it).shortLabel }.orEmpty()
            else -> baseSubtitle
        }
        val showDeviceRow = displaySubtitle.isNotBlank()
        views.setViewVisibility(R.id.widget_qa_device_row, if (showDeviceRow) View.VISIBLE else View.GONE)
        if (showDeviceRow) {
            applyTransportIcon(views, R.id.widget_qa_transport_icon, target, reachability.isAvailable)
            views.setTextViewText(R.id.widget_qa_subtitle, displaySubtitle)
        }

        // Render cached circular app icon when launching an app shortcut
        var usedBitmapIcon = false
        if (action is WidgetAction.LaunchApp && action.appId.isNotBlank()) {
            val rawBmp = if (target != null && TvStore.isWifiPc(target)) {
                WifiPcClient.getInstance(appCtx).loadCachedAppIcon(action.appId)
            } else {
                WebOsClient(appCtx).loadCachedIcon(action.appId)
            }
            if (rawBmp != null) {
                val circle = IconRenderer.toCircle(rawBmp, cacheKey = "widget_${action.appId}")
                views.setImageViewBitmap(R.id.widget_qa_app_icon, circle)
                views.setViewVisibility(R.id.widget_qa_app_icon, View.VISIBLE)
                views.setViewVisibility(R.id.widget_qa_icon, View.GONE)
                usedBitmapIcon = true
            }
        }
        if (!usedBitmapIcon) {
            views.setViewVisibility(R.id.widget_qa_app_icon, View.GONE)
            views.setViewVisibility(R.id.widget_qa_icon, View.VISIBLE)
            val iconRes = if (action is WidgetAction.DeviceCmd) {
                if (action.command == WidgetCommand.OPEN_PAD && target != null) {
                    QuickAccessPrefs.padModeIcon(preferredPad)
                } else {
                    action.command.iconFor(targetCaps)
                }
            } else {
                action.iconRes()
            }
            views.setImageViewResource(R.id.widget_qa_icon, iconRes)
        }

        views.setContentDescription(R.id.widget_qa_root, if (baseSubtitle.isNotBlank()) "$title ($baseSubtitle)" else title)
        views.setOnClickPendingIntent(R.id.widget_qa_root, buildActionPendingIntent(appCtx, widgetId, cfg.targetDeviceId, action))
        mgr.updateAppWidget(widgetId, views)
    }

    fun updateMiniRemote(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("webos", Context.MODE_PRIVATE)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.MINI_REMOTE)
        val opts = options ?: runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64) ?: 64

        val target = QuickAccessPrefs.resolveControllableDevice(prefs, cfg.targetDeviceId)
        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val headerTitle = cfg.customLabel.ifBlank { target?.name ?: "TV Power" }
        val rightBadge = when {
            target == null -> "Tap to setup"
            !reachability.isAvailable -> reachability.shortStatus
            else -> DeviceCapabilities.forDevice(target).shortLabel
        }

        val views = RemoteViews(appCtx.packageName, R.layout.widget_mini_remote)

        // Always display the slim transport + device-name strip (even at 4×1) so multiple
        // home-screen bars are unmistakable; show button text labels when height >= 80dp (4×2+).
        val showLabels = minH >= 80
        views.setViewVisibility(R.id.widget_mini_header, View.VISIBLE)
        applyTransportIcon(views, R.id.widget_mini_transport_icon, target, reachability.isAvailable)
        views.setTextViewText(R.id.widget_mini_title, headerTitle)
        views.setTextViewText(R.id.widget_mini_type, rightBadge)
        if (target == null) {
            views.setOnClickPendingIntent(
                R.id.widget_mini_header,
                buildOpenRemotePendingIntent(appCtx, widgetId, cfg.targetDeviceId),
            )
        }

        val targetCaps = target?.let { DeviceCapabilities.forDevice(it) }
        val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        val buttons = WidgetCommand.effectiveMiniButtonsFor(cfg.buttons, target)
        for (slot in MINI_BTN_IDS.indices) {
            if (slot < buttons.size) {
                val cmd = buttons[slot]
                val isOpenPad = cmd == WidgetCommand.OPEN_PAD && target != null
                val btnIcon = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else cmd.iconFor(targetCaps)
                val btnShortLabel = if (isOpenPad) {
                    QuickAccessPrefs.padModeShortLabel(preferredPad, targetCaps)
                } else {
                    cmd.shortLabelFor(targetCaps)
                }
                val btnContentDesc = if (isOpenPad) {
                    QuickAccessPrefs.padModeFullLabel(preferredPad, targetCaps)
                } else {
                    cmd.labelFor(targetCaps)
                }
                views.setViewVisibility(MINI_BTN_IDS[slot], View.VISIBLE)
                views.setImageViewResource(MINI_ICON_IDS[slot], btnIcon)
                views.setViewVisibility(MINI_LABEL_IDS[slot], if (showLabels) View.VISIBLE else View.GONE)
                if (showLabels) views.setTextViewText(MINI_LABEL_IDS[slot], btnShortLabel)
                views.setContentDescription(MINI_BTN_IDS[slot], "$btnContentDesc ($headerTitle)")
                views.setOnClickPendingIntent(
                    MINI_BTN_IDS[slot],
                    buildCommandPendingIntent(appCtx, widgetId * 64 + slot, cfg.targetDeviceId, cmd),
                )
            } else {
                views.setViewVisibility(MINI_BTN_IDS[slot], View.GONE)
            }
        }

        mgr.updateAppWidget(widgetId, views)
    }

    fun updateDpadRemote(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("webos", Context.MODE_PRIVATE)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.DPAD_REMOTE)
        val opts = options ?: runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180) ?: 180

        // For "Follow active device", prefer a TV/streamer so switching active device to a PC
        // doesn't leave a TV D-Pad pointing at a PC without Home/Back buttons.
        val target = resolveDpadTarget(prefs, cfg.targetDeviceId)
        val effectiveTargetId = target?.id ?: cfg.targetDeviceId
        val caps = DeviceCapabilities.forDevice(target)
        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val headerTitle = when {
            cfg.customLabel.isNotBlank() ->
                if (!reachability.isAvailable && target != null) "${cfg.customLabel} · ${reachability.shortStatus}" else cfg.customLabel
            target == null -> "TV Power"
            !reachability.isAvailable -> "${target.name} · ${reachability.shortStatus}"
            else -> DeviceCapabilities.compactDeviceTag(target)
        }
        val views = RemoteViews(appCtx.packageName, R.layout.widget_dpad_remote)
        applyTransportIcon(views, R.id.widget_dpad_transport_icon, target, reachability.isAvailable)
        views.setTextViewText(R.id.widget_dpad_title, headerTitle)
        if (target == null) {
            views.setOnClickPendingIntent(
                R.id.widget_dpad_title,
                buildOpenRemotePendingIntent(appCtx, widgetId, effectiveTargetId),
            )
        }

        val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, target)
        views.setImageViewResource(R.id.widget_dpad_pad_icon, QuickAccessPrefs.padModeIcon(overlayPad))
        views.setTextViewText(R.id.widget_dpad_pad_label, QuickAccessPrefs.padModeShortLabel(overlayPad, caps))
        views.setContentDescription(
            R.id.widget_dpad_btn_pad,
            QuickAccessPrefs.padModeFullLabel(overlayPad, caps),
        )
        views.setOnClickPendingIntent(
            R.id.widget_dpad_btn_pad,
            buildOpenPadPendingIntent(appCtx, widgetId * 64 + 60, effectiveTargetId, overlayPad),
        )

        // Match in-app D-Pad surround for muscle memory:
        // Top-Left = Home, Top-Right = Input/Source (Samsung/Android TV) or Mute (LG/Roku/Shield/PC),
        // Bottom-Left = Back, Bottom-Right = Menu/Options.
        val topRightCmd = WidgetCommand.dpadTopRightFor(target)
        views.setImageViewResource(R.id.widget_dpad_top_right_icon, topRightCmd.iconFor(caps))
        views.setContentDescription(R.id.widget_dpad_top_right, topRightCmd.labelFor(caps))
        views.setContentDescription(R.id.widget_dpad_menu, WidgetCommand.MENU.labelFor(caps))

        // Hide TV-only Home/Back/Menu/Power cells if a D-Pad widget is ever pinned to a device without them
        views.setViewVisibility(R.id.widget_dpad_home, if (caps.supportsTvNav) View.VISIBLE else View.INVISIBLE)
        views.setViewVisibility(R.id.widget_dpad_back, if (caps.supportsTvNav) View.VISIBLE else View.INVISIBLE)
        views.setViewVisibility(R.id.widget_dpad_menu, if (caps.supportsTvNav) View.VISIBLE else View.INVISIBLE)
        views.setViewVisibility(R.id.widget_dpad_power, if (caps.supportsPower) View.VISIBLE else View.GONE)
        // Avoid duplicating Mute in the bottom bar when Top-Right already shows Mute
        views.setViewVisibility(
            R.id.widget_dpad_mute,
            if (topRightCmd == WidgetCommand.MUTE) View.GONE else View.VISIBLE,
        )

        val bindings = listOf(
            R.id.widget_dpad_home to WidgetCommand.HOME,
            R.id.widget_dpad_up to WidgetCommand.UP,
            R.id.widget_dpad_top_right to topRightCmd,
            R.id.widget_dpad_left to WidgetCommand.LEFT,
            R.id.widget_dpad_ok to WidgetCommand.OK,
            R.id.widget_dpad_right to WidgetCommand.RIGHT,
            R.id.widget_dpad_back to WidgetCommand.BACK,
            R.id.widget_dpad_down to WidgetCommand.DOWN,
            R.id.widget_dpad_menu to WidgetCommand.MENU,
            R.id.widget_dpad_power to WidgetCommand.POWER,
            R.id.widget_dpad_vol_down to WidgetCommand.VOL_DOWN,
            R.id.widget_dpad_mute to WidgetCommand.MUTE,
            R.id.widget_dpad_vol_up to WidgetCommand.VOL_UP,
            R.id.widget_dpad_play_pause to WidgetCommand.PLAY_PAUSE,
        )
        bindings.forEachIndexed { idx, (viewId, cmd) ->
            views.setOnClickPendingIntent(
                viewId,
                buildCommandPendingIntent(appCtx, widgetId * 64 + 10 + idx, effectiveTargetId, cmd),
            )
        }
        views.setViewVisibility(R.id.widget_dpad_bottom_row, if (minH >= 200) View.VISIBLE else View.GONE)

        mgr.updateAppWidget(widgetId, views)
    }

    private fun resolveDpadTarget(prefs: android.content.SharedPreferences, configuredTargetId: String): TvStore.Tv? {
        val controllable = QuickAccessPrefs.controllableDevices(prefs)
        if (controllable.isEmpty()) return null
        if (configuredTargetId.isNotBlank()) {
            controllable.firstOrNull { it.id == configuredTargetId }?.let { return it }
        }
        val active = TvStore.active(prefs)
        if (active != null && DeviceCapabilities.forDevice(active).supportsTvNav) return active
        return controllable.firstOrNull { DeviceCapabilities.forDevice(it).supportsTvNav } ?: active ?: controllable.first()
    }

    private fun applyTransportIcon(
        views: RemoteViews,
        viewId: Int,
        target: TvStore.Tv?,
        isAvailable: Boolean,
    ) {
        if (target == null) {
            views.setViewVisibility(viewId, View.GONE)
            return
        }
        val iconRes: Int
        val tint: Int
        when {
            TvStore.isBtPc(target) -> {
                iconRes = R.drawable.ic_transport_bluetooth
                tint = if (isAvailable) 0xFF5AC8FA.toInt() else AWAY_DOT_COLOR
            }
            TvStore.isSmartHome(target) -> {
                iconRes = R.drawable.ic_lightbulb
                tint = if (isAvailable) 0xFFF59E0B.toInt() else AWAY_DOT_COLOR
            }
            else -> {
                iconRes = R.drawable.ic_transport_wifi
                tint = if (isAvailable) 0xFF34C759.toInt() else AWAY_DOT_COLOR
            }
        }
        views.setViewVisibility(viewId, View.VISIBLE)
        views.setImageViewResource(viewId, iconRes)
        views.setInt(viewId, "setColorFilter", tint)
    }

    private fun resolveQuickActionTarget(prefs: android.content.SharedPreferences, cfg: WidgetConfig): TvStore.Tv? {
        return when (val a = cfg.action) {
            is WidgetAction.LightsPower -> resolveLightsProfile(prefs, a.profileId)
            is WidgetAction.LightsScene -> resolveLightsProfile(prefs, a.profileId)
            else -> QuickAccessPrefs.resolveControllableDevice(prefs, cfg.targetDeviceId)
        }
    }

    private fun resolveLightsProfile(prefs: android.content.SharedPreferences, profileId: String): TvStore.Tv? {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        return profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull()
    }

    private fun resolveQuickActionSubtitle(prefs: android.content.SharedPreferences, cfg: WidgetConfig): String {
        return when (val a = cfg.action) {
            is WidgetAction.LightsPower -> resolveLightsLabel(prefs, a.profileId, a.groupId)
            is WidgetAction.LightsScene -> resolveLightsLabel(prefs, a.profileId, a.groupId)
            else -> QuickAccessPrefs.resolveControllableDevice(prefs, cfg.targetDeviceId)?.name.orEmpty()
        }
    }

    private fun resolveLightsLabel(prefs: android.content.SharedPreferences, profileId: String, groupId: String): String {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull() ?: return ""
        if (groupId.isBlank()) return profile.name
        val grp = SmartHomeStore.loadGroups(prefs, profile.id).firstOrNull { it.id == groupId }
        return grp?.name ?: profile.name
    }

    private fun startModeForCommand(cmd: WidgetCommand): QuickAccessPrefs.PadStartMode = when (cmd) {
        WidgetCommand.KEYBOARD -> QuickAccessPrefs.PadStartMode.KEYBOARD
        WidgetCommand.KEY_SHORTCUTS -> QuickAccessPrefs.PadStartMode.SHORTCUTS
        WidgetCommand.APP_SHORTCUTS -> QuickAccessPrefs.PadStartMode.APPS
        else -> QuickAccessPrefs.PadStartMode.AUTO
    }

    private fun buildCommandPendingIntent(
        context: Context,
        requestCode: Int,
        targetDeviceId: String,
        cmd: WidgetCommand,
    ): PendingIntent {
        if (cmd.opensQuickPad) {
            return buildOpenPadPendingIntent(context, requestCode, targetDeviceId, startModeForCommand(cmd))
        }
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            action = WidgetActionReceiver.ACTION_DEVICE_CMD
            putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
            putExtra(WidgetActionReceiver.EXTRA_CMD_ID, cmd.id)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildOpenPadPendingIntent(
        context: Context,
        requestCode: Int,
        targetDeviceId: String,
        startMode: QuickAccessPrefs.PadStartMode = QuickAccessPrefs.PadStartMode.AUTO,
    ): PendingIntent {
        val intent = QuickPadActivity.createIntent(context, targetDeviceId, startMode)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildOpenRemotePendingIntent(
        context: Context,
        widgetId: Int,
        targetDeviceId: String,
    ): PendingIntent {
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            action = WidgetActionReceiver.ACTION_OPEN_REMOTE
            putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
        }
        return PendingIntent.getBroadcast(
            context,
            6100 + widgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildActionPendingIntent(
        context: Context,
        widgetId: Int,
        targetDeviceId: String,
        action: WidgetAction,
    ): PendingIntent {
        if (action is WidgetAction.DeviceCmd && action.command.opensQuickPad) {
            return buildOpenPadPendingIntent(context, widgetId * 64 + 61, targetDeviceId, startModeForCommand(action.command))
        }
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            when (action) {
                is WidgetAction.DeviceCmd -> {
                    this.action = WidgetActionReceiver.ACTION_DEVICE_CMD
                    putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
                    putExtra(WidgetActionReceiver.EXTRA_CMD_ID, action.command.id)
                }
                is WidgetAction.LaunchApp -> {
                    this.action = WidgetActionReceiver.ACTION_LAUNCH_APP
                    putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
                    putExtra(WidgetActionReceiver.EXTRA_APP_ID, action.appId)
                    putExtra(WidgetActionReceiver.EXTRA_APP_TITLE, action.appTitle)
                }
                is WidgetAction.PcKeyShortcut -> {
                    this.action = WidgetActionReceiver.ACTION_PC_KEY_SHORTCUT
                    putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
                    putExtra(WidgetActionReceiver.EXTRA_SHORTCUT_SPEC, action.spec)
                    putExtra(WidgetActionReceiver.EXTRA_SHORTCUT_LABEL, action.shortcutLabel)
                }
                is WidgetAction.LightsPower -> {
                    this.action = WidgetActionReceiver.ACTION_LIGHTS_POWER
                    putExtra(WidgetActionReceiver.EXTRA_PROFILE_ID, action.profileId)
                    putExtra(WidgetActionReceiver.EXTRA_GROUP_ID, action.groupId)
                    putExtra(WidgetActionReceiver.EXTRA_LIGHTS_MODE, action.mode.id)
                }
                is WidgetAction.LightsScene -> {
                    this.action = WidgetActionReceiver.ACTION_LIGHTS_SCENE
                    putExtra(WidgetActionReceiver.EXTRA_PROFILE_ID, action.profileId)
                    putExtra(WidgetActionReceiver.EXTRA_GROUP_ID, action.groupId)
                    putExtra(WidgetActionReceiver.EXTRA_SCENE_ID, action.sceneId)
                }
                WidgetAction.OpenRemote -> {
                    this.action = WidgetActionReceiver.ACTION_OPEN_REMOTE
                    putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
                }
            }
        }
        return PendingIntent.getBroadcast(
            context,
            7100 + widgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
