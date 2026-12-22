package com.nic.lgpower.ui.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.core.AppIconCache
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.quickpad.QuickPadActivity
import com.nic.lgpower.ui.theme.IconRenderer

private fun AppWidgetProvider.runWidgetAsync(block: () -> Unit) {
    val pending = runCatching { goAsync() }.getOrNull()
    if (pending == null) {
        block()
        return
    }
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    val mainHandler = Handler(Looper.getMainLooper())
    val finishGuard = Runnable {
        if (finished.compareAndSet(false, true)) {
            runCatching { pending.finish() }
        }
    }
    // Always release BroadcastReceiver before Android's 10s ANR limit even if multiple LAN probes stall
    mainHandler.postDelayed(finishGuard, 8_000L)
    AppExecutors.forDevice("__widget_refresh__") {
        try {
            block()
        } finally {
            mainHandler.removeCallbacks(finishGuard)
            finishGuard.run()
        }
    }
}

/**
 * 1×1 / 2×1 reconfigurable single-tap action widget (Device command, App shortcut,
 * Smart Lights toggle/scene, or Open Remote).
 */
class QuickActionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateQuickAction(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateQuickAction(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * 4×1 / 4×2 reconfigurable multi-button home-screen remote bar (1–5 customizable buttons).
 */
class MiniRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateMiniRemote(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateMiniRemote(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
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
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateDpadRemote(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateDpadRemote(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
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
    private val DPAD_SLOT_IDS = intArrayOf(
        R.id.widget_dpad_slot_0, R.id.widget_dpad_slot_1, R.id.widget_dpad_slot_2,
        R.id.widget_dpad_slot_3, R.id.widget_dpad_slot_4, R.id.widget_dpad_slot_5,
        R.id.widget_dpad_slot_6, R.id.widget_dpad_slot_7, R.id.widget_dpad_slot_8,
    )
    private val DPAD_ICON_IDS = intArrayOf(
        R.id.widget_dpad_icon_0, R.id.widget_dpad_icon_1, R.id.widget_dpad_icon_2,
        R.id.widget_dpad_icon_3, R.id.widget_dpad_icon_4, R.id.widget_dpad_icon_5,
        R.id.widget_dpad_icon_6, R.id.widget_dpad_icon_7, R.id.widget_dpad_icon_8,
    )
    private val DPAD_TEXT_IDS = intArrayOf(
        R.id.widget_dpad_text_0, R.id.widget_dpad_text_1, R.id.widget_dpad_text_2,
        R.id.widget_dpad_text_3, R.id.widget_dpad_text_4, R.id.widget_dpad_text_5,
        R.id.widget_dpad_text_6, R.id.widget_dpad_text_7, R.id.widget_dpad_text_8,
    )
    private val DPAD_LABEL_IDS = intArrayOf(
        R.id.widget_dpad_label_0, R.id.widget_dpad_label_1, R.id.widget_dpad_label_2,
        R.id.widget_dpad_label_3, R.id.widget_dpad_label_4, R.id.widget_dpad_label_5,
        R.id.widget_dpad_label_6, R.id.widget_dpad_label_7, R.id.widget_dpad_label_8,
    )
    private val DPAD_BOTTOM_IDS = intArrayOf(
        R.id.widget_dpad_bottom_0, R.id.widget_dpad_bottom_1, R.id.widget_dpad_bottom_2,
        R.id.widget_dpad_bottom_3, R.id.widget_dpad_bottom_4,
    )
    private val DPAD_BOTTOM_ICON_IDS = intArrayOf(
        R.id.widget_dpad_bottom_icon_0, R.id.widget_dpad_bottom_icon_1, R.id.widget_dpad_bottom_icon_2,
        R.id.widget_dpad_bottom_icon_3, R.id.widget_dpad_bottom_icon_4,
    )
    private val DPAD_BOTTOM_LABEL_IDS = intArrayOf(
        R.id.widget_dpad_bottom_label_0, R.id.widget_dpad_bottom_label_1, R.id.widget_dpad_bottom_label_2,
        R.id.widget_dpad_bottom_label_3, R.id.widget_dpad_bottom_label_4,
    )

    private const val AWAY_DOT_COLOR = 0xFF666666.toInt()
    private const val REFRESH_COALESCE_MS = 120L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val refreshLock = Any()
    private var pendingRefresh: Runnable? = null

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

    /**
     * Coalesces rapid UI-triggered widget refreshes (device switches, pad mode changes, settings
     * toggles) and executes them off the main thread so UI responsiveness stays instant.
     */
    fun refreshAllAsync(context: Context) {
        val appCtx = context.applicationContext
        synchronized(refreshLock) {
            pendingRefresh?.let { mainHandler.removeCallbacks(it) }
            val task = Runnable {
                synchronized(refreshLock) { pendingRefresh = null }
                AppExecutors.forDevice("__widget_refresh__") { refreshAll(appCtx) }
            }
            pendingRefresh = task
            mainHandler.postDelayed(task, REFRESH_COALESCE_MS)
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

    fun updateQuickAction(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = AppPrefs.get(appCtx)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.QUICK_ACTION)
        val opts = options ?: runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
        val fontScale = appCtx.resources.configuration.fontScale.coerceAtLeast(1f)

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

        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val statusDotColor = WidgetConnectionStatus.resolveWidgetDotColor(appCtx, prefs, target, reachability)
        val baseSubtitle = resolveQuickActionSubtitle(prefs, cfg)
        val displaySubtitle = when {
            !reachability.isAvailable && target != null -> reachability.shortStatus
            baseSubtitle.equals(title, ignoreCase = true) ->
                target?.let { DeviceCapabilities.forDevice(it).shortLabel }.orEmpty()
            else -> baseSubtitle
        }

        // Preload app icon bitmap once across all responsive size variants
        val circleBitmap = if (action is WidgetAction.LaunchApp && action.appId.isNotBlank()) {
            val rawBmp = if (target != null && TvStore.isWifiPc(target)) {
                WifiPcClient.getInstance(appCtx).loadCachedAppIcon(action.appId)
            } else {
                AppIconCache.loadCachedIcon(appCtx, action.appId)
            }
            rawBmp?.let { IconRenderer.toCircle(it, cacheKey = "widget_${action.appId}", maxSizePx = 144) }
        } else {
            null
        }
        val iconRes = if (action is WidgetAction.DeviceCmd) {
            if (action.command == WidgetCommand.OPEN_PAD && target != null) {
                QuickAccessPrefs.padModeIcon(preferredPad)
            } else {
                action.command.iconFor(targetCaps)
            }
        } else {
            action.iconRes()
        }
        val contentDesc = if (baseSubtitle.isNotBlank()) "$title ($baseSubtitle)" else title
        val clickIntent = buildActionPendingIntent(appCtx, widgetId, cfg.targetDeviceId, action, target)

        val hasSubtitle = displaySubtitle.isNotBlank()
        val (titleW, titleH) = WidgetLayoutFit.quickActionTitleMinSize(fontScale)
        val (subW, subH) = WidgetLayoutFit.quickActionSubtitleMinSize(fontScale)
        val breakpoints = buildList {
            add(0 to 0)
            add(titleW to titleH)
            if (hasSubtitle) add(subW to subH)
        }
        val remoteViews = buildResponsiveViews(appCtx, opts, breakpoints, defaultW = 72, defaultH = 84) { wDp, hDp ->
            val fit = WidgetLayoutFit.forQuickAction(wDp, hDp, hasSubtitle, fontScale)
            RemoteViews(appCtx.packageName, R.layout.widget_quick_action).also { views ->
                views.setViewVisibility(R.id.widget_qa_title, if (fit.showTitle) View.VISIBLE else View.GONE)
                if (fit.showTitle) views.setTextViewText(R.id.widget_qa_title, title)

                views.setViewVisibility(R.id.widget_qa_device_row, if (fit.showSubtitle) View.VISIBLE else View.GONE)
                if (fit.showSubtitle) {
                    applyTransportIcon(views, R.id.widget_qa_transport_icon, target, reachability.isAvailable)
                    applyStatusDot(views, R.id.widget_qa_status_dot, target, statusDotColor)
                    views.setTextViewText(R.id.widget_qa_subtitle, displaySubtitle)
                }

                if (circleBitmap != null) {
                    views.setImageViewBitmap(R.id.widget_qa_app_icon, circleBitmap)
                    views.setViewVisibility(R.id.widget_qa_app_icon, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_qa_icon, View.GONE)
                } else {
                    views.setViewVisibility(R.id.widget_qa_app_icon, View.GONE)
                    views.setViewVisibility(R.id.widget_qa_icon, View.VISIBLE)
                    views.setImageViewResource(R.id.widget_qa_icon, iconRes)
                }

                views.setContentDescription(R.id.widget_qa_root, contentDesc)
                views.setOnClickPendingIntent(R.id.widget_qa_root, clickIntent)
            }
        }
        mgr.updateAppWidget(widgetId, remoteViews)
    }

    fun updateMiniRemote(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = AppPrefs.get(appCtx)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.MINI_REMOTE)
        val opts = options ?: runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
        val fontScale = appCtx.resources.configuration.fontScale.coerceAtLeast(1f)

        val target = QuickAccessPrefs.resolveControllableDevice(prefs, cfg.targetDeviceId)
        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val statusDotColor = WidgetConnectionStatus.resolveWidgetDotColor(appCtx, prefs, target, reachability)
        val headerTitle = cfg.customLabel.ifBlank { target?.name ?: "TV Power" }
        val rightBadge = when {
            target == null -> context.getString(R.string.widget_tap_to_setup)
            !reachability.isAvailable -> reachability.shortStatus
            else -> DeviceCapabilities.forDevice(target).shortLabel
        }
        val targetCaps = target?.let { DeviceCapabilities.forDevice(it) }
        val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        val buttons = WidgetCommand.effectiveMiniButtonsFor(cfg.buttons, target)

        val (labelW, labelH) = WidgetLayoutFit.miniRemoteMinSizeForLabels(buttons.size, fontScale)
        val breakpoints = listOf(0 to 0, labelW to labelH)
        val remoteViews = buildResponsiveViews(appCtx, opts, breakpoints, defaultW = 268, defaultH = 84) { wDp, hDp ->
            val fit = WidgetLayoutFit.forMiniRemote(wDp, hDp, buttons.size, fontScale)
            RemoteViews(appCtx.packageName, R.layout.widget_mini_remote).also { views ->
                views.setViewVisibility(R.id.widget_mini_header, View.VISIBLE)
                applyTransportIcon(views, R.id.widget_mini_transport_icon, target, reachability.isAvailable)
                applyStatusDot(views, R.id.widget_mini_status_dot, target, statusDotColor)
                views.setTextViewText(R.id.widget_mini_title, headerTitle)
                views.setTextViewText(R.id.widget_mini_type, rightBadge)
                views.setOnClickPendingIntent(
                    R.id.widget_mini_header,
                    buildOpenRemotePendingIntent(appCtx, widgetId, cfg.targetDeviceId),
                )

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
                        views.setViewVisibility(MINI_LABEL_IDS[slot], if (fit.showLabels) View.VISIBLE else View.GONE)
                        if (fit.showLabels) views.setTextViewText(MINI_LABEL_IDS[slot], btnShortLabel)
                        views.setContentDescription(MINI_BTN_IDS[slot], "$btnContentDesc ($headerTitle)")
                        views.setOnClickPendingIntent(
                            MINI_BTN_IDS[slot],
                            buildCommandPendingIntent(appCtx, widgetId * 64 + slot, cfg.targetDeviceId, cmd, target),
                        )
                    } else {
                        views.setViewVisibility(MINI_BTN_IDS[slot], View.GONE)
                    }
                }
            }
        }
        mgr.updateAppWidget(widgetId, remoteViews)
    }

    fun updateDpadRemote(
        context: Context,
        mgr: AppWidgetManager,
        widgetId: Int,
        options: Bundle? = null,
    ) {
        val appCtx = context.applicationContext
        val prefs = AppPrefs.get(appCtx)
        val cfg = WidgetConfigStore.load(prefs, widgetId, WidgetKind.DPAD_REMOTE)
        val opts = options ?: runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
        val fontScale = appCtx.resources.configuration.fontScale.coerceAtLeast(1f)

        // For "Follow active device", keep targetId blank when the active device is already a TV
        // so switching devices takes effect instantly; only pin the resolved TV fallback when the
        // active device is a PC/Lights profile without D-Pad TV nav.
        val target = resolveDpadTarget(prefs, cfg.targetDeviceId)
        val activeDev = TvStore.active(prefs)
        val effectiveTargetId = when {
            cfg.targetDeviceId.isNotBlank() -> cfg.targetDeviceId
            activeDev != null && DeviceCapabilities.forDevice(activeDev).supportsTvNav -> ""
            else -> target?.id.orEmpty()
        }
        val caps = DeviceCapabilities.forDevice(target)
        val reachability = HomeNetworkDetector.checkTargetReachability(appCtx, prefs, target)
        val statusDotColor = WidgetConnectionStatus.resolveWidgetDotColor(appCtx, prefs, target, reachability)
        val headerTitle = when {
            cfg.customLabel.isNotBlank() ->
                if (!reachability.isAvailable && target != null) "${cfg.customLabel} · ${reachability.shortStatus}" else cfg.customLabel
            target == null -> context.getString(R.string.app_name)
            !reachability.isAvailable -> "${target.name} · ${reachability.shortStatus}"
            else -> DeviceCapabilities.compactDeviceTag(target)
        }
        val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, target)
        val gridSlots = WidgetCommand.effectiveDpadSlotsFor(cfg.dpadSlots, target)
        val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        val bottomButtons = WidgetCommand.effectiveDpadBottomFor(
            cfg.dpadBottomButtons,
            target,
            gridSlots,
            allowEmpty = cfg.dpadBottomCustom,
        )

        // Deduplicate breakpoints that produce identical DpadRemoteFit states to cut RemoteViews
        // allocations & Binder parcel size on Android 12+ by ~35-45%
        val seenFits = LinkedHashMap<WidgetLayoutFit.DpadRemoteFit, Pair<Int, Int>>()
        for (pt in WidgetLayoutFit.dpadResponsiveBreakpoints(bottomButtons.size, fontScale)) {
            val fit = WidgetLayoutFit.forDpadRemote(pt.first, pt.second, bottomButtons.size, fontScale)
            seenFits.putIfAbsent(fit, pt)
        }
        val breakpoints = seenFits.values.toList()
        val remoteViews = buildResponsiveViews(appCtx, opts, breakpoints, defaultW = 200, defaultH = 248) { wDp, hDp ->
            val fit = WidgetLayoutFit.forDpadRemote(wDp, hDp, bottomButtons.size, fontScale)
            RemoteViews(appCtx.packageName, R.layout.widget_dpad_remote).also { views ->
                applyTransportIcon(views, R.id.widget_dpad_transport_icon, target, reachability.isAvailable)
                applyStatusDot(views, R.id.widget_dpad_status_dot, target, statusDotColor)
                views.setTextViewText(R.id.widget_dpad_title, headerTitle)
                views.setOnClickPendingIntent(
                    R.id.widget_dpad_title,
                    buildOpenRemotePendingIntent(appCtx, widgetId, effectiveTargetId),
                )

                views.setImageViewResource(R.id.widget_dpad_pad_icon, QuickAccessPrefs.padModeIcon(overlayPad))
                views.setViewVisibility(R.id.widget_dpad_pad_label, if (fit.showPadLabel) View.VISIBLE else View.GONE)
                if (fit.showPadLabel) {
                    views.setTextViewText(R.id.widget_dpad_pad_label, QuickAccessPrefs.padModeShortLabel(overlayPad, caps))
                }
                views.setContentDescription(
                    R.id.widget_dpad_btn_pad,
                    QuickAccessPrefs.padModeFullLabel(overlayPad, caps),
                )
                views.setOnClickPendingIntent(
                    R.id.widget_dpad_btn_pad,
                    buildOpenPadPendingIntent(appCtx, widgetId * 64 + 60, effectiveTargetId, overlayPad),
                )

                // Render all 9 customizable 3×3 D-Pad grid slots; show labels on non-arrow/non-OK
                // buttons only when each cell has enough room
                for (slot in DPAD_SLOT_IDS.indices) {
                    val cmd = gridSlots[slot]
                    val isOkText = cmd == WidgetCommand.OK
                    val isArrow = cmd == WidgetCommand.UP || cmd == WidgetCommand.DOWN ||
                        cmd == WidgetCommand.LEFT || cmd == WidgetCommand.RIGHT
                    val isOpenPad = cmd == WidgetCommand.OPEN_PAD && target != null
                    val iconRes = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else cmd.iconFor(caps)
                    val shortLabel = if (isOpenPad) {
                        QuickAccessPrefs.padModeShortLabel(preferredPad, caps)
                    } else {
                        cmd.shortLabelFor(caps)
                    }
                    val contentDesc = if (isOpenPad) {
                        QuickAccessPrefs.padModeFullLabel(preferredPad, caps)
                    } else {
                        cmd.labelFor(caps)
                    }
                    val showLabel = fit.showGridLabels && !isOkText && !isArrow
                    views.setViewVisibility(DPAD_SLOT_IDS[slot], View.VISIBLE)
                    views.setViewVisibility(DPAD_ICON_IDS[slot], if (isOkText) View.GONE else View.VISIBLE)
                    views.setViewVisibility(DPAD_TEXT_IDS[slot], if (isOkText) View.VISIBLE else View.GONE)
                    views.setViewVisibility(DPAD_LABEL_IDS[slot], if (showLabel) View.VISIBLE else View.GONE)
                    if (!isOkText) {
                        views.setImageViewResource(DPAD_ICON_IDS[slot], iconRes)
                    }
                    if (showLabel) {
                        views.setTextViewText(DPAD_LABEL_IDS[slot], shortLabel)
                    }
                    views.setContentDescription(DPAD_SLOT_IDS[slot], contentDesc)
                    views.setOnClickPendingIntent(
                        DPAD_SLOT_IDS[slot],
                        buildCommandPendingIntent(appCtx, widgetId * 64 + 10 + slot, effectiveTargetId, cmd, target),
                    )
                }

                // Render 0–5 customizable bottom-bar buttons; show labels only when cells fit
                val showBottom = fit.showBottomRow && bottomButtons.isNotEmpty()
                views.setViewVisibility(R.id.widget_dpad_bottom_row, if (showBottom) View.VISIBLE else View.GONE)
                for (slot in DPAD_BOTTOM_IDS.indices) {
                    if (slot < bottomButtons.size) {
                        val cmd = bottomButtons[slot]
                        val isOpenPad = cmd == WidgetCommand.OPEN_PAD && target != null
                        val iconRes = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else cmd.iconFor(caps)
                        val shortLabel = if (isOpenPad) {
                            QuickAccessPrefs.padModeShortLabel(preferredPad, caps)
                        } else {
                            cmd.shortLabelFor(caps)
                        }
                        val contentDesc = if (isOpenPad) {
                            QuickAccessPrefs.padModeFullLabel(preferredPad, caps)
                        } else {
                            cmd.labelFor(caps)
                        }
                        views.setViewVisibility(DPAD_BOTTOM_IDS[slot], View.VISIBLE)
                        views.setImageViewResource(DPAD_BOTTOM_ICON_IDS[slot], iconRes)
                        views.setViewVisibility(
                            DPAD_BOTTOM_LABEL_IDS[slot],
                            if (fit.showBottomLabels) View.VISIBLE else View.GONE,
                        )
                        if (fit.showBottomLabels) {
                            views.setTextViewText(DPAD_BOTTOM_LABEL_IDS[slot], shortLabel)
                        }
                        views.setContentDescription(DPAD_BOTTOM_IDS[slot], contentDesc)
                        views.setOnClickPendingIntent(
                            DPAD_BOTTOM_IDS[slot],
                            buildCommandPendingIntent(appCtx, widgetId * 64 + 25 + slot, effectiveTargetId, cmd, target),
                        )
                    } else {
                        views.setViewVisibility(DPAD_BOTTOM_IDS[slot], View.GONE)
                    }
                }
            }
        }
        mgr.updateAppWidget(widgetId, remoteViews)
    }

    /**
     * Builds Android 12+ responsive breakpoint [RemoteViews] anchored at `SizeF(0f, 0f)` so
     * `AppWidgetHostView` evaluates each widget's actual live rendered bounds directly (eliminating
     * `OPTION_APPWIDGET_SIZES` padding-mismatch / landscape-area fallback bugs), with an
     * orientation-aware `MIN`/`MAX` fallback on Android 8–11.
     */
    private fun buildResponsiveViews(
        context: Context,
        opts: Bundle?,
        breakpoints: List<Pair<Int, Int>>,
        defaultW: Int,
        defaultH: Int,
        builder: (widthDp: Int, heightDp: Int) -> RemoteViews,
    ): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mapping = LinkedHashMap<SizeF, RemoteViews>(breakpoints.size)
            for ((w, h) in breakpoints) {
                mapping[SizeF(w.toFloat(), h.toFloat())] = builder(w, h)
            }
            return RemoteViews(mapping)
        }
        val (wDp, hDp) = resolveFallbackSizeDp(context, opts, defaultW, defaultH)
        return builder(wDp, hDp)
    }

    private fun resolveFallbackSizeDp(
        context: Context,
        opts: Bundle?,
        defaultW: Int,
        defaultH: Int,
    ): Pair<Int, Int> {
        if (opts == null) return defaultW to defaultH
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val w = if (isLandscape) {
            when {
                maxW > 0 -> maxW
                minW > 0 -> minW
                else -> defaultW
            }
        } else {
            when {
                minW > 0 -> minW
                maxW > 0 -> maxW
                else -> defaultW
            }
        }
        val h = if (isLandscape) {
            when {
                minH > 0 -> minH
                maxH > 0 -> maxH
                else -> defaultH
            }
        } else {
            when {
                maxH > 0 -> maxH
                minH > 0 -> minH
                else -> defaultH
            }
        }
        return w to h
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

    private fun applyStatusDot(
        views: RemoteViews,
        viewId: Int,
        target: TvStore.Tv?,
        color: Int,
    ) {
        if (target == null) {
            views.setViewVisibility(viewId, View.GONE)
            return
        }
        views.setViewVisibility(viewId, View.VISIBLE)
        views.setImageViewResource(viewId, R.drawable.ic_status_dot)
        views.setInt(viewId, "setColorFilter", color)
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
        resolvedTarget: TvStore.Tv? = null,
    ): PendingIntent {
        if (cmd.opensQuickPad) {
            return buildOpenPadPendingIntent(context, requestCode, targetDeviceId, startModeForCommand(cmd))
        }
        if (WidgetCommand.requiresInputOverlay(cmd, resolvedTarget)) {
            return buildOpenPadPendingIntent(
                context,
                requestCode,
                targetDeviceId,
                QuickAccessPrefs.PadStartMode.INPUTS,
            )
        }
        // Bluetooth HID requires foreground importance (AOSP HidDeviceService.registerApp rejects
        // background BroadcastReceivers). Direct getForegroundService() from an AppWidget tap is
        // zero-hop and permanently exempted on Android 12–16 / GrapheneOS.
        if (resolvedTarget != null && TvStore.isBtPc(resolvedTarget) &&
            BluetoothHidClient.isSupported() && BluetoothHidClient.hasConnectPermission(context)
        ) {
            val svcIntent = BluetoothWidgetService.createDeviceCmdIntent(context, targetDeviceId, cmd)
            return PendingIntent.getForegroundService(
                context,
                requestCode,
                svcIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            action = WidgetActionReceiver.ACTION_DEVICE_CMD
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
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
        // Use PendingIntent.getActivity directly (not BroadcastReceiver.startActivity) so Android 14–16
        // Background Activity Launch (BAL) restrictions never silently block tapping Open Remote.
        val intent = Intent(context, com.nic.lgpower.ui.main.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (targetDeviceId.isNotBlank()) {
                putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
            }
        }
        return PendingIntent.getActivity(
            context,
            widgetId * 64 + 62,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildActionPendingIntent(
        context: Context,
        widgetId: Int,
        targetDeviceId: String,
        action: WidgetAction,
        resolvedTarget: TvStore.Tv? = null,
    ): PendingIntent {
        if (action is WidgetAction.OpenRemote) {
            return buildOpenRemotePendingIntent(context, widgetId, targetDeviceId)
        }
        if (action is WidgetAction.DeviceCmd) {
            if (action.command.opensQuickPad) {
                return buildOpenPadPendingIntent(context, widgetId * 64 + 61, targetDeviceId, startModeForCommand(action.command))
            }
            if (WidgetCommand.requiresInputOverlay(action.command, resolvedTarget)) {
                return buildOpenPadPendingIntent(
                    context,
                    widgetId * 64 + 61,
                    targetDeviceId,
                    QuickAccessPrefs.PadStartMode.INPUTS,
                )
            }
            if (resolvedTarget != null && TvStore.isBtPc(resolvedTarget) &&
            BluetoothHidClient.isSupported() && BluetoothHidClient.hasConnectPermission(context)
        ) {
                val svcIntent = BluetoothWidgetService.createDeviceCmdIntent(context, targetDeviceId, action.command)
                return PendingIntent.getForegroundService(
                    context,
                    widgetId * 64 + 61,
                    svcIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
        }
        if (action is WidgetAction.PcKeyShortcut &&
            resolvedTarget != null &&
            TvStore.isBtPc(resolvedTarget) &&
            BluetoothHidClient.isSupported() &&
                BluetoothHidClient.hasConnectPermission(context) &&
            PcShortcutStore.SystemAction.fromSpec(action.spec) != PcShortcutStore.SystemAction.WAKE_ON_LAN
        ) {
            val svcIntent = BluetoothWidgetService.createPcShortcutIntent(
                context,
                targetDeviceId,
                action.spec,
                action.shortcutLabel,
            )
            return PendingIntent.getForegroundService(
                context,
                widgetId * 64 + 61,
                svcIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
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
                WidgetAction.OpenRemote -> Unit
            }
        }
        return PendingIntent.getBroadcast(
            context,
            widgetId * 64 + 61,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
