package com.nic.lgpower.ui.pc

import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Searchable picker dialog for selecting up to 8 installed PC Apps & Steam Games
 * fetched live from `pc-server` over Wi-Fi.
 */
@Suppress("DEPRECATION")
fun showPcAppPickerDialog(
    activity: android.app.Activity,
    wifiPc: WifiPcClient,
    initialSelection: List<DeviceApp>? = null,
    preloadedApps: List<DeviceApp>? = null,
    accentOverride: Int? = null,
    onConfirmSelection: ((List<DeviceApp>) -> Unit)? = null,
    onSaved: () -> Unit = {},
) {
    val theme = ThemeManager.getActiveTheme(activity)
    val accent = accentOverride ?: ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
    val accentFg = ColorUtil.contrastText(accent)
    val d = activity.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    val dialog = android.app.Dialog(activity)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

    val root = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(dp(20f), dp(18f), dp(20f), dp(18f))
    }
    val titleTv = android.widget.TextView(activity).apply {
        text = activity.getString(R.string.settings_pc_apps_games)
        textSize = 19f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(theme.primaryText)
    }
    val subtitleTv = android.widget.TextView(activity).apply {
        text = activity.getString(R.string.pc_apps_picker_subtitle)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also {
            it.topMargin = dp(4f)
            it.bottomMargin = dp(12f)
        }
    }
    root.addView(titleTv)
    root.addView(subtitleTv)

    val searchField = android.widget.EditText(activity).apply {
        hint = activity.getString(R.string.pc_apps_filter_hint)
        setSingleLine()
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.windowBg)
            setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42f),
        ).also { it.bottomMargin = dp(10f) }
    }
    root.addView(searchField)

    val statusRow = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8f) }
    }
    val spinner = android.widget.ProgressBar(activity).apply {
        layoutParams = android.widget.LinearLayout.LayoutParams(dp(18f), dp(18f)).also { it.marginEnd = dp(8f) }
    }
    val statusText = android.widget.TextView(activity).apply {
        text = activity.getString(R.string.pc_apps_loading)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
    }
    statusRow.addView(spinner)
    statusRow.addView(statusText)
    root.addView(statusRow)

    val scroll = android.widget.ScrollView(activity).apply {
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            dp(320f),
        )
    }
    val listBox = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.VERTICAL
    }
    scroll.addView(listBox)
    root.addView(scroll)

    val chosen = ArrayList<DeviceApp>(initialSelection ?: wifiPc.loadShortcuts())
    var allApps: List<DeviceApp> = run {
        val merged = LinkedHashMap<String, DeviceApp>()
        chosen.forEach { merged[it.id] = it }
        preloadedApps?.forEach { merged[it.id] = it }
        merged.values.toList()
    }

    fun refreshList(query: String) {
        listBox.removeAllViews()
        val q = query.trim().lowercase()
        val filtered = allApps.filter { q.isEmpty() || it.title.lowercase().contains(q) }
        if (filtered.isEmpty()) {
            listBox.addView(android.widget.TextView(activity).apply {
                text = if (allApps.isEmpty()) activity.getString(R.string.pc_apps_empty) else activity.getString(R.string.pc_apps_no_matches_fmt, query)
                textSize = 13f
                setTextColor(theme.secondaryText)
                setPadding(dp(4f), dp(12f), dp(4f), dp(12f))
            })
            return
        }
        filtered.forEach { app ->
            val isSelected = chosen.any { it.id == app.id }
            val badge = activity.getString(if (app.id.startsWith("steam:")) R.string.pc_badge_steam else R.string.action_app_short)
            val cb = android.widget.CheckBox(activity).apply {
                text = "${app.title}  ·  $badge"
                textSize = 14f
                setTextColor(theme.primaryText)
                buttonTintList = android.content.res.ColorStateList.valueOf(accent)
                isChecked = isSelected
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                setOnCheckedChangeListener { buttonView, checked ->
                    if (checked) {
                        if (chosen.size >= 8 && chosen.none { it.id == app.id }) {
                            buttonView.isChecked = false
                            android.widget.Toast.makeText(activity, activity.getString(R.string.pc_apps_max_8), android.widget.Toast.LENGTH_SHORT).show()
                            return@setOnCheckedChangeListener
                        }
                        if (chosen.none { it.id == app.id }) chosen.add(app)
                    } else {
                        chosen.removeAll { it.id == app.id }
                    }
                    subtitleTv.text = activity.getString(R.string.pc_apps_pinned_hint_fmt, chosen.size)
                }
            }
            listBox.addView(cb)
        }
    }

    searchField.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) {
            refreshList(s?.toString().orEmpty())
        }
    })

    val btnRow = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(12f) }
    }
    btnRow.addView(android.widget.Button(activity).apply {
        text = activity.getString(R.string.common_cancel)
        isAllCaps = false
        setTextColor(theme.secondaryText)
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
        setOnClickListener { dialog.dismiss() }
    })
    btnRow.addView(android.widget.Button(activity).apply {
        text = activity.getString(R.string.common_save)
        isAllCaps = false
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(accentFg)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(42f), 1f)
        setOnClickListener {
            if (onConfirmSelection != null) {
                onConfirmSelection(chosen.toList())
            } else {
                wifiPc.saveShortcuts(chosen)
                onSaved()
            }
            dialog.dismiss()
        }
    })
    root.addView(btnRow)

    dialog.setContentView(root)
    dialog.window?.apply {
        setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 18f * d; setColor(theme.surfaceBg)
        })
        setLayout(com.nic.lgpower.ui.views.UiKit.modalDialogWidthPx(activity), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    val retryBtn = android.widget.Button(activity).apply {
        text = activity.getString(R.string.pc_apps_reconnect_retry)
        isAllCaps = false
        textSize = 12.5f
        setTextColor(accentFg)
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 8f * d; setColor(accent)
        }
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(34f),
        ).also { it.bottomMargin = dp(8f) }
        visibility = android.view.View.GONE
    }
    root.addView(retryBtn, root.indexOfChild(statusRow) + 1)

    fun loadFromPc(forceReconnect: Boolean) {
        spinner.visibility = android.view.View.VISIBLE
        retryBtn.visibility = android.view.View.GONE
        statusText.text = activity.getString(if (forceReconnect) R.string.pc_apps_reconnecting else R.string.pc_apps_loading)
        AppExecutors.io {
            if (forceReconnect) {
                wifiPc.reconnectNow()
                runCatching { Thread.sleep(450L) }
            }
            val res = wifiPc.fetchApps(timeoutMs = 7000L)
            activity.runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                spinner.visibility = android.view.View.GONE
                res.onSuccess { fetched ->
                    // Merge any already-pinned items first so user never loses pinned entries
                    val merged = LinkedHashMap<String, DeviceApp>()
                    chosen.forEach { merged[it.id] = it }
                    fetched.forEach { merged[it.id] = it }
                    allApps = merged.values.toList()
                    val steamCount = fetched.count { it.id.startsWith("steam:") }
                    val appCount = fetched.size - steamCount
                    statusText.text = activity.getString(R.string.pc_apps_found_fmt, steamCount, appCount)
                    retryBtn.visibility = android.view.View.GONE
                    refreshList(searchField.text.toString())
                }.onFailure { err ->
                    statusText.text = err.message ?: activity.getString(R.string.pc_apps_connect_wifi_err)
                    retryBtn.visibility = android.view.View.VISIBLE
                }
            }
        }
    }

    retryBtn.setOnClickListener { loadFromPc(forceReconnect = true) }

    if (activity.isFinishing || activity.isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    subtitleTv.text = activity.getString(R.string.pc_apps_pinned_hint_fmt, chosen.size)
    val isDemoPc = com.nic.lgpower.core.DemoMode.isDemoDevice(
        com.nic.lgpower.core.TvStore.active(com.nic.lgpower.core.AppPrefs.get(activity))
    )
    if (!preloadedApps.isNullOrEmpty()) {
        spinner.visibility = android.view.View.GONE
        val steamCount = preloadedApps.count { it.id.startsWith("steam:") }
        val appCount = preloadedApps.size - steamCount
        statusText.text = activity.getString(R.string.pc_apps_found_fmt, steamCount, appCount)
        refreshList("")
    } else if (isDemoPc) {
        val demoApps = com.nic.lgpower.core.DemoMode.demoPcApps()
        val merged = LinkedHashMap<String, DeviceApp>()
        chosen.forEach { merged[it.id] = it }
        demoApps.forEach { merged[it.id] = it }
        allApps = merged.values.toList()
        spinner.visibility = android.view.View.GONE
        val steamCount = demoApps.count { it.id.startsWith("steam:") }
        val appCount = demoApps.size - steamCount
        statusText.text = activity.getString(R.string.pc_apps_found_fmt, steamCount, appCount)
        refreshList("")
    } else {
        refreshList("")
        loadFromPc(forceReconnect = false)
    }
}