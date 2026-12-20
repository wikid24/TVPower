package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Per-PC extended features:
 * - Graduated (standard): Linked TV + HDMI Input auto-switch, and PC Apps & Steam Games picker.
 * - Experimental (opt-in): Shield-style Couch Remote layout toggle for PCs.
 */
object PcExperimental {

    private const val PREF_EXP_ENABLED = "exp_pc_enabled_"
    private const val PREF_COUCH_MODE = "exp_pc_couch_mode_"
    private const val PREF_LINKED_TV_ID = "exp_pc_linked_tv_"
    private const val PREF_LINKED_HDMI = "exp_pc_linked_hdmi_"
    private const val PREF_AUTO_HDMI = "exp_pc_auto_hdmi_"

    val DEFAULT_HDMI_INPUTS: List<Pair<String, String>> = listOf(
        "HDMI_1" to "HDMI 1",
        "HDMI_2" to "HDMI 2",
        "HDMI_3" to "HDMI 3",
        "HDMI_4" to "HDMI 4",
    )

    fun isExperimentalEnabled(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_EXP_ENABLED$id", false)
    }

    fun setExperimentalEnabled(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_EXP_ENABLED$pcId", enabled).apply()
    }

    fun isCouchMode(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        if (!isExperimentalEnabled(prefs, id)) return false
        return prefs.getBoolean("$PREF_COUCH_MODE$id", false)
    }

    fun setCouchMode(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_COUCH_MODE$pcId", enabled).apply()
    }

    fun getLinkedTvId(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): String? {
        val id = pcId ?: return null
        return prefs.getString("$PREF_LINKED_TV_ID$id", null)?.takeIf { it.isNotBlank() }
    }

    fun setLinkedTvId(prefs: SharedPreferences, pcId: String, tvId: String?) {
        val ed = prefs.edit()
        if (tvId.isNullOrBlank()) ed.remove("$PREF_LINKED_TV_ID$pcId")
        else ed.putString("$PREF_LINKED_TV_ID$pcId", tvId)
        ed.apply()
    }

    fun getLinkedHdmiInput(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): String {
        val id = pcId ?: return "HDMI_1"
        return prefs.getString("$PREF_LINKED_HDMI$id", null)?.takeIf { it.isNotBlank() } ?: "HDMI_1"
    }

    fun setLinkedHdmiInput(prefs: SharedPreferences, pcId: String, hdmiId: String) {
        prefs.edit().putString("$PREF_LINKED_HDMI$pcId", hdmiId).apply()
    }

    fun isAutoSwitchHdmi(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_AUTO_HDMI$id", false)
    }

    fun setAutoSwitchHdmi(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_AUTO_HDMI$pcId", enabled).apply()
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit()
            .remove("$PREF_EXP_ENABLED$deviceId")
            .remove("$PREF_COUCH_MODE$deviceId")
            .remove("$PREF_LINKED_TV_ID$deviceId")
            .remove("$PREF_LINKED_HDMI$deviceId")
            .remove("$PREF_AUTO_HDMI$deviceId")
            .apply()
    }

    /** Returns all saved TVs that can be linked as a PC's display target. */
    fun linkableTvs(prefs: SharedPreferences): List<TvStore.Tv> =
        TvStore.list(prefs).filter { com.nic.lgpower.core.DeviceCapabilities.forDevice(it).supportsAutoHdmiTarget }

    /** Returns input choices for [tv], using LG webOS cached custom labels when available. */
    fun inputChoicesForTv(context: Context, tv: TvStore.Tv?): List<Pair<String, String>> {
        if (tv != null && TvStore.isLgTv(tv)) {
            val cached = WebOsClient(context).cachedInputsForTv(tv.id)
            if (cached.isNotEmpty()) {
                return cached.map { it.id to if (it.label == it.id) it.label else "${it.id.replace('_', ' ')} · ${it.label}" }
            }
        }
        return DEFAULT_HDMI_INPUTS
    }

    fun hdmiLabel(inputId: String): String =
        inputId.replace("_", " ").replaceFirstChar { it.uppercase() }

    /**
     * Switches the linked TV for [pcId] to its configured HDMI input on a background thread.
     * On LG webOS, checks the active input first and skips switching if already on that HDMI port.
     * [onDone] receives `(ok, switched, message)` where `switched == false` with `ok == true`
     * means the TV was already on that HDMI input.
     */
    fun switchLinkedTvIfConfigured(
        context: Context,
        prefs: SharedPreferences,
        pcId: String?,
        onDone: ((ok: Boolean, switched: Boolean, message: String) -> Unit)? = null,
    ) {
        val id = pcId ?: return
        val linkedTvId = getLinkedTvId(prefs, id) ?: return
        val linkedTv = TvStore.list(prefs).firstOrNull { it.id == linkedTvId } ?: return
        val hdmiId = getLinkedHdmiInput(prefs, id)
        val appCtx = context.applicationContext

        AppExecutors.io {
            val (ok, switched, msg) = when {
                TvStore.isLgTv(linkedTv) -> {
                    val (res, alreadyOn) = WebOsClient(appCtx).switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                    when (res) {
                        is WebOsClient.Result.Success ->
                            if (alreadyOn) Triple(true, false, "${linkedTv.name} is already on ${hdmiLabel(hdmiId)}")
                            else Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is WebOsClient.Result.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs pairing")
                        is WebOsClient.Result.Error -> Triple(false, false, res.message)
                    }
                }
                TvStore.isSamsung(linkedTv) -> {
                    val key = when (hdmiId.uppercase()) {
                        "HDMI_1" -> "KEY_HDMI1"
                        "HDMI_2" -> "KEY_HDMI2"
                        "HDMI_3" -> "KEY_HDMI3"
                        "HDMI_4" -> "KEY_HDMI4"
                        else -> "KEY_HDMI"
                    }
                    // Best-effort Samsung discrete HDMI switch via WebSocket
                    val okSend = SamsungTvClient(appCtx).sendKeyToTarget(linkedTv.ip, linkedTv.clientKey, key)
                    if (okSend) Triple(true, true, "Sent ${hdmiLabel(hdmiId)} to ${linkedTv.name}")
                    else Triple(false, false, "Could not reach ${linkedTv.name}")
                }
                TvStore.isAndroidTv(linkedTv) -> {
                    val keyCode = when (hdmiId.uppercase()) {
                        "HDMI_1" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_1
                        "HDMI_2" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_2
                        "HDMI_3" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_3
                        "HDMI_4" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_4
                        else -> ShieldProto.KEYCODE_TV_INPUT
                    }
                    // Best-effort Android TV / Google TV discrete HDMI switch via Remote Protocol v2
                    val okSend = ShieldClient(appCtx).sendKeyToTarget(linkedTv.ip, keyCode)
                    if (okSend) Triple(true, true, "Sent ${hdmiLabel(hdmiId)} to ${linkedTv.name}")
                    else Triple(false, false, "Could not reach ${linkedTv.name}")
                }
                TvStore.isRoku(linkedTv) -> {
                    val (res, alreadyOn) = RokuClient(appCtx).switchInputForLinkedTv(linkedTv.ip, hdmiId)
                    when (res) {
                        is WebOsClient.Result.Success ->
                            if (alreadyOn) Triple(true, false, "${linkedTv.name} is already on ${hdmiLabel(hdmiId)}")
                            else Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is WebOsClient.Result.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs pairing")
                        is WebOsClient.Result.Error -> Triple(false, false, res.message)
                    }
                }
                else -> Triple(false, false, "Auto-switch not supported on ${TvStore.deviceTypeLabel(linkedTv.type)}")
            }
            onDone?.invoke(ok, switched, msg)
        }
    }

    /**
     * Searchable picker dialog for selecting up to 8 installed PC Apps & Steam Games
     * fetched live from `pc-server` over Wi-Fi.
     */
    @Suppress("DEPRECATION")
    fun showPcAppPickerDialog(
        activity: android.app.Activity,
        wifiPc: WifiPcClient,
        onSaved: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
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
            text = "PC Apps & Steam Games"
            textSize = 19f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(theme.primaryText)
        }
        val subtitleTv = android.widget.TextView(activity).apply {
            text = "Pick up to 8 apps or Steam games to pin on your PC Couch Remote."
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
            hint = "Filter apps & Steam games…"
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
            text = "Loading apps & Steam games from PC…"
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

        val chosen = ArrayList<WebOsClient.TvApp>(wifiPc.loadShortcuts())
        var allApps: List<WebOsClient.TvApp> = chosen.toList()

        fun refreshList(query: String) {
            listBox.removeAllViews()
            val q = query.trim().lowercase()
            val filtered = allApps.filter { q.isEmpty() || it.title.lowercase().contains(q) }
            if (filtered.isEmpty()) {
                listBox.addView(android.widget.TextView(activity).apply {
                    text = if (allApps.isEmpty()) "No PC apps or Steam games loaded yet." else "No matches for \"$query\""
                    textSize = 13f
                    setTextColor(theme.secondaryText)
                    setPadding(dp(4f), dp(12f), dp(4f), dp(12f))
                })
                return
            }
            filtered.forEach { app ->
                val isSelected = chosen.any { it.id == app.id }
                val badge = if (app.id.startsWith("steam:")) "Steam" else "App"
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
                                android.widget.Toast.makeText(activity, "Maximum 8 shortcuts", android.widget.Toast.LENGTH_SHORT).show()
                                return@setOnCheckedChangeListener
                            }
                            if (chosen.none { it.id == app.id }) chosen.add(app)
                        } else {
                            chosen.removeAll { it.id == app.id }
                        }
                        subtitleTv.text = "${chosen.size}/8 pinned · Tap to select or unselect"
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
            text = "Cancel"
            isAllCaps = false
            setTextColor(theme.secondaryText)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener { dialog.dismiss() }
        })
        btnRow.addView(android.widget.Button(activity).apply {
            text = "Save"
            isAllCaps = false
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(accentFg)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(42f), 1f)
            setOnClickListener {
                wifiPc.saveShortcuts(chosen)
                onSaved()
                dialog.dismiss()
            }
        })
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18f * d; setColor(theme.surfaceBg)
            })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val retryBtn = android.widget.Button(activity).apply {
            text = "Reconnect & Retry"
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
            statusText.text = if (forceReconnect) "Reconnecting to PC…" else "Loading apps & Steam games from PC…"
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
                        val merged = LinkedHashMap<String, WebOsClient.TvApp>()
                        chosen.forEach { merged[it.id] = it }
                        fetched.forEach { merged[it.id] = it }
                        allApps = merged.values.toList()
                        val steamCount = fetched.count { it.id.startsWith("steam:") }
                        val appCount = fetched.size - steamCount
                        statusText.text = "Found $steamCount Steam & $appCount PC apps"
                        retryBtn.visibility = android.view.View.GONE
                        refreshList(searchField.text.toString())
                    }.onFailure { err ->
                        statusText.text = err.message ?: "Connect to PC over Wi-Fi to load apps"
                        retryBtn.visibility = android.view.View.VISIBLE
                    }
                }
            }
        }

        retryBtn.setOnClickListener { loadFromPc(forceReconnect = true) }

        dialog.show()
        subtitleTv.text = "${chosen.size}/8 pinned · Tap to select or unselect"
        refreshList("")
        loadFromPc(forceReconnect = false)
    }
}
