package com.nic.lgpower.ui.smarthome

import android.app.Activity
import android.app.Dialog
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.devices.smarthome.HomeAssistantDriver
import com.nic.lgpower.devices.smarthome.HomeAssistantProto
import com.nic.lgpower.devices.smarthome.SmartDeviceKind
import com.nic.lgpower.devices.smarthome.SmartDiscoveredDevice
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.isAlive
import java.util.Locale

/**
 * Interactive Home Assistant LAN connection + entity import dialog.
 *
 * 1. Scans `_home-assistant._tcp.` via mDNS and offers 1-tap hub chips.
 * 2. Accepts a LAN URL/IP (`192.168.1.50:8123` / `homeassistant.local:8123`) and Long-Lived Access Token.
 * 3. Fetches `/api/states`, lets the user filter & multi-select lights, switches, plugs, blinds, and scenes,
 *    and imports them cleanly into [SmartHomeStore] with live initial states.
 */
fun SmartHomeUi.showHomeAssistantConnectDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    controller: SmartHomeController? = null,
    initialServerUrl: String? = null,
    onSaved: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(activity)
    val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
    val accentFg = ColorUtil.contrastText(accent)
    val d = activity.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scroll = ScrollView(activity).apply { isFillViewport = true }
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
    }
    scroll.addView(root)

    root.addView(TextView(activity).apply {
        text = activity.getString(R.string.ha_dialog_title)
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
    })
    root.addView(TextView(activity).apply {
        text = activity.getString(R.string.ha_dialog_sub)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setLineSpacing(dp(2f).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also {
            it.topMargin = dp(6f)
            it.bottomMargin = dp(12f)
        }
    })

    // Discovered LAN Hubs bar
    val hubsStatusRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8f) }
    }
    val hubsSpinner = ProgressBar(activity).apply {
        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).also { it.marginEnd = dp(8f) }
    }
    val hubsStatusLabel = TextView(activity).apply {
        text = activity.getString(R.string.ha_hubs_scanning)
        textSize = 12f
        setTextColor(theme.secondaryText)
    }
    hubsStatusRow.addView(hubsSpinner)
    hubsStatusRow.addView(hubsStatusLabel)
    root.addView(hubsStatusRow)

    val hubsChipsBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10f) }
    }
    root.addView(hubsChipsBox)

    fun styledField(hintText: String, prefill: String, inputTypeFlags: Int): EditText = EditText(activity).apply {
        hint = hintText
        setText(prefill)
        inputType = inputTypeFlags
        setSingleLine()
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.windowBg)
            setStroke(dp(1f), theme.btnGhostBorder)
        }
    }

    val defaultUrl = initialServerUrl?.trim()?.takeIf { it.isNotEmpty() }
        ?: HomeAssistantDriver.getLastServerUrl(prefs).orEmpty()
    val urlField = styledField(
        hintText = activity.getString(R.string.ha_server_url_hint),
        prefill = defaultUrl,
        inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.bottomMargin = dp(8f) }
    }
    root.addView(urlField)

    val savedToken = HomeAssistantProto.parseEndpoint(defaultUrl)?.let { HomeAssistantDriver.getToken(prefs, it) }.orEmpty()
    var tokenVisible = false
    val tokenRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10f) }
    }
    val tokenField = styledField(
        hintText = activity.getString(R.string.ha_token_hint),
        prefill = savedToken,
        inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).also { it.marginEnd = dp(8f) }
    }
    val toggleTokenBtn = TextView(activity).apply {
        text = activity.getString(R.string.ha_show_token)
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
        isClickable = true
        isFocusable = true
        setOnClickListener {
            tokenVisible = !tokenVisible
            val sel = tokenField.selectionEnd.coerceAtLeast(0)
            tokenField.inputType = if (tokenVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            tokenField.setSelection(sel.coerceAtMost(tokenField.text.length))
            text = activity.getString(if (tokenVisible) R.string.ha_hide_token else R.string.ha_show_token)
        }
    }
    tokenRow.addView(tokenField)
    tokenRow.addView(toggleTokenBtn)
    root.addView(tokenRow)

    val connectBtn = Button(activity).apply {
        text = activity.getString(R.string.ha_connect_action)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        )
    }
    root.addView(connectBtn)

    val connectStatus = TextView(activity).apply {
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(10f) }
    }
    root.addView(connectStatus)

    // Entity Picker section (revealed after successful connection)
    val pickerSection = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(12f) }
    }
    val searchField = styledField(
        hintText = activity.getString(R.string.ha_search_entities_hint),
        prefill = "",
        inputTypeFlags = InputType.TYPE_CLASS_TEXT,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40f),
        ).also { it.bottomMargin = dp(8f) }
    }
    pickerSection.addView(searchField)

    var activeFilter = "all"
    val filterRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val filterScroll = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(filterRow)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8f) }
    }
    pickerSection.addView(filterScroll)

    val bulkRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(6f) }
    }
    val selectAllBtn = TextView(activity).apply {
        text = activity.getString(R.string.ha_select_all_visible)
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        setPadding(dp(4f), dp(4f), dp(12f), dp(4f))
        isClickable = true
        isFocusable = true
    }
    val clearSelBtn = TextView(activity).apply {
        text = activity.getString(R.string.ha_clear_selection)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setPadding(dp(4f), dp(4f), dp(8f), dp(4f))
        isClickable = true
        isFocusable = true
    }
    bulkRow.addView(selectAllBtn)
    bulkRow.addView(clearSelBtn)
    pickerSection.addView(bulkRow)

    val entityListBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
    }
    pickerSection.addView(entityListBox)

    val addSelectedBtn = Button(activity).apply {
        text = activity.getString(R.string.ha_add_selected_fmt, 0)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        isEnabled = false
        alpha = 0.45f
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.topMargin = dp(12f) }
    }
    pickerSection.addView(addSelectedBtn)
    root.addView(pickerSection)

    root.addView(Button(activity).apply {
        text = activity.getString(R.string.common_close)
        isAllCaps = false
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.topMargin = dp(12f) }
        setOnClickListener { dialog.dismiss() }
    })

    // Entity selection state
    var fetchedEntities: List<SmartDiscoveredDevice> = emptyList()
    var existingIds: Set<String> = emptySet()
    val selectedIds = LinkedHashSet<String>()

    fun updateAddButton() {
        val count = selectedIds.size
        addSelectedBtn.text = activity.getString(R.string.ha_add_selected_fmt, count)
        addSelectedBtn.isEnabled = count > 0
        addSelectedBtn.alpha = if (count > 0) 1f else 0.45f
    }

    fun kindLabel(item: SmartDiscoveredDevice): String = when (item.device.model) {
        "scene" -> activity.getString(R.string.ha_kind_scene)
        "script" -> activity.getString(R.string.ha_kind_script)
        else -> when (item.device.kind) {
            SmartDeviceKind.LIGHT -> activity.getString(R.string.ha_kind_light)
            SmartDeviceKind.PLUG -> activity.getString(R.string.ha_kind_plug)
            SmartDeviceKind.SWITCH -> activity.getString(R.string.ha_kind_switch)
            SmartDeviceKind.BLIND -> activity.getString(R.string.ha_kind_blind)
            SmartDeviceKind.FAN -> activity.getString(R.string.ha_kind_fan)
            SmartDeviceKind.CLIMATE -> activity.getString(R.string.ha_kind_climate)
            SmartDeviceKind.SCENE -> activity.getString(R.string.ha_kind_scene)
            else -> activity.getString(R.string.ha_kind_other)
        }
    }

    fun visibleEntities(): List<SmartDiscoveredDevice> {
        val q = searchField.text.toString().trim().lowercase(Locale.US)
        return fetchedEntities.filter { item ->
            val matchesFilter = when (activeFilter) {
                "lights" -> item.device.kind == SmartDeviceKind.LIGHT
                "switches" -> item.device.kind == SmartDeviceKind.SWITCH || item.device.kind == SmartDeviceKind.PLUG
                "climate" -> item.device.kind == SmartDeviceKind.CLIMATE || item.device.kind == SmartDeviceKind.FAN
                "other" -> item.device.kind != SmartDeviceKind.LIGHT &&
                    item.device.kind != SmartDeviceKind.SWITCH &&
                    item.device.kind != SmartDeviceKind.PLUG &&
                    item.device.kind != SmartDeviceKind.CLIMATE &&
                    item.device.kind != SmartDeviceKind.FAN
                else -> true
            }
            if (!matchesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            val entityId = item.device.extra[HomeAssistantProto.EXTRA_ENTITY_ID].orEmpty().lowercase(Locale.US)
            item.device.name.lowercase(Locale.US).contains(q) || entityId.contains(q)
        }
    }

    fun renderEntityList() {
        entityListBox.removeAllViews()
        val items = visibleEntities()
        items.forEachIndexed { idx, item ->
            val dev = item.device
            val already = dev.id in existingIds
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(theme.windowBg)
                    setStroke(dp(1f), theme.divider)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (idx > 0) it.topMargin = dp(6f) }
            }
            val cb = CheckBox(activity).apply {
                buttonTintList = ColorStateList.valueOf(accent)
                isChecked = dev.id in selectedIds
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(dev.id) else selectedIds.remove(dev.id)
                    updateAddButton()
                }
            }
            val info = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .also { it.marginStart = dp(4f) }
            }
            info.addView(TextView(activity).apply {
                text = dev.name
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
            })
            val entityId = dev.extra[HomeAssistantProto.EXTRA_ENTITY_ID].orEmpty()
            info.addView(TextView(activity).apply {
                text = "${kindLabel(item)} · $entityId"
                textSize = 11.5f
                setTextColor(theme.secondaryText)
            })
            row.addView(cb)
            row.addView(info)
            if (already) {
                row.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_added_badge)
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.secondaryText)
                    setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                    background = GradientDrawable().apply {
                        cornerRadius = 8f * d
                        setColor(ColorUtil.withAlpha(theme.secondaryText, 0x22))
                    }
                })
            }
            row.setOnClickListener { cb.toggle() }
            entityListBox.addView(row)
        }
        updateAddButton()
    }

    val filterSpecs = listOf(
        "all" to R.string.ha_filter_all,
        "lights" to R.string.ha_filter_lights,
        "switches" to R.string.ha_filter_switches,
        "climate" to R.string.ha_filter_climate,
        "other" to R.string.ha_filter_other,
    )
    val filterViews = ArrayList<Pair<String, TextView>>()
    fun refreshFilterChips() {
        filterViews.forEach { (key, tv) ->
            val active = key == activeFilter
            tv.setTextColor(if (active) accentFg else theme.secondaryText)
            tv.background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(if (active) accent else ColorUtil.withAlpha(theme.windowBg, 0xCC))
                if (!active) setStroke(dp(1f), theme.btnGhostBorder)
            }
        }
    }
    filterSpecs.forEachIndexed { idx, (key, resId) ->
        val chip = TextView(activity).apply {
            text = activity.getString(resId)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { if (idx > 0) it.marginStart = dp(6f) }
            setOnClickListener {
                activeFilter = key
                refreshFilterChips()
                renderEntityList()
            }
        }
        filterViews.add(key to chip)
        filterRow.addView(chip)
    }
    refreshFilterChips()

    searchField.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { renderEntityList() }
    })

    selectAllBtn.setOnClickListener {
        visibleEntities().forEach { selectedIds.add(it.device.id) }
        renderEntityList()
    }
    clearSelBtn.setOnClickListener {
        selectedIds.clear()
        renderEntityList()
    }

    addSelectedBtn.setOnClickListener {
        val chosen = fetchedEntities.filter { it.device.id in selectedIds }
        if (chosen.isEmpty()) return@setOnClickListener
        SmartHomeStore.upsertDevices(prefs, profileId, chosen.map { it.device })
        chosen.forEach { item ->
            item.initialState?.let { controller?.seedState(item.device.id, it) }
        }
        onSaved()
        Toast.makeText(
            activity,
            activity.resources.getQuantityString(R.plurals.lights_added_count, chosen.size, chosen.size),
            Toast.LENGTH_SHORT,
        ).show()
        dialog.dismiss()
    }

    connectBtn.setOnClickListener {
        val rawUrl = urlField.text.toString().trim()
        val endpoint = HomeAssistantProto.parseEndpoint(rawUrl)
        if (endpoint == null) {
            urlField.error = activity.getString(R.string.ha_err_invalid_url)
            return@setOnClickListener
        }
        val token = tokenField.text.toString().trim()
        if (token.isEmpty()) {
            tokenField.error = activity.getString(R.string.ha_err_token_required)
            return@setOnClickListener
        }
        urlField.error = null
        tokenField.error = null
        connectBtn.isEnabled = false
        connectBtn.text = activity.getString(R.string.ha_connecting)
        connectStatus.visibility = View.GONE

        AppExecutors.io {
            val res = HomeAssistantDriver.fetchEntities(activity, endpoint, token)
            val hubInfo = if (res is HomeAssistantProto.FetchResult.Success) {
                HomeAssistantDriver.fetchConfig(activity, endpoint, token)
            } else null

            activity.runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                connectBtn.isEnabled = true
                connectBtn.text = activity.getString(R.string.ha_connect_action)
                connectStatus.visibility = View.VISIBLE
                when (res) {
                    is HomeAssistantProto.FetchResult.Unauthorized -> {
                        connectStatus.setTextColor(ColorUtil.dangerText(theme.surfaceBg))
                        connectStatus.text = activity.getString(R.string.ha_err_unauthorized)
                        pickerSection.visibility = View.GONE
                    }
                    is HomeAssistantProto.FetchResult.Error -> {
                        connectStatus.setTextColor(ColorUtil.dangerText(theme.surfaceBg))
                        connectStatus.text = activity.getString(R.string.ha_err_connect_fmt, res.message)
                        pickerSection.visibility = View.GONE
                    }
                    is HomeAssistantProto.FetchResult.Success -> {
                        HomeAssistantDriver.saveServerCredentials(prefs, endpoint, token)
                        fetchedEntities = res.devices
                        existingIds = SmartHomeStore.loadDevices(prefs, profileId).map { it.id }.toSet()
                        selectedIds.clear()
                        // Pre-select unadded lights so 1-tap import is effortless
                        val unaddedLights = fetchedEntities.filter {
                            it.device.kind == SmartDeviceKind.LIGHT && it.device.id !in existingIds
                        }
                        if (unaddedLights.isNotEmpty() && unaddedLights.size <= 16) {
                            unaddedLights.forEach { selectedIds.add(it.device.id) }
                        }
                        val hubLabel = hubInfo?.name ?: endpoint.hostPort
                        connectStatus.setTextColor(theme.primaryText)
                        if (fetchedEntities.isEmpty()) {
                            connectStatus.text = activity.getString(R.string.ha_no_entities_found)
                            pickerSection.visibility = View.GONE
                        } else {
                            connectStatus.text = activity.getString(R.string.ha_connected_fmt, hubLabel, fetchedEntities.size)
                            pickerSection.visibility = View.VISIBLE
                            renderEntityList()
                        }
                    }
                }
            }
        }
    }

    // Background mDNS scan for local Home Assistant hubs
    AppExecutors.io {
        val hubs = HomeAssistantDriver.discoverHubs(activity, timeoutMs = 2000L)
        activity.runOnUiThread {
            if (!dialog.isShowing) return@runOnUiThread
            hubsStatusRow.visibility = View.GONE
            if (hubs.isEmpty()) return@runOnUiThread
            hubsChipsBox.visibility = View.VISIBLE
            hubsChipsBox.removeAllViews()
            hubsChipsBox.addView(TextView(activity).apply {
                text = activity.getString(R.string.ha_hubs_found_label)
                textSize = 10.5f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(6f) }
            })
            hubs.forEachIndexed { idx, hub ->
                hubsChipsBox.addView(TextView(activity).apply {
                    text = "${hub.name} · ${hub.endpoint.hostPort}"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.primaryText)
                    setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.14f))
                        setStroke(dp(1f), ColorUtil.mix(theme.surfaceBg, accent, 0.45f))
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.topMargin = dp(6f) }
                    setOnClickListener {
                        urlField.setText(hub.endpoint.baseUrl)
                        urlField.error = null
                        val existingTok = HomeAssistantDriver.getToken(prefs, hub.endpoint)
                        if (!existingTok.isNullOrEmpty() && tokenField.text.isNullOrBlank()) {
                            tokenField.setText(existingTok)
                        }
                    }
                })
            }
            if (urlField.text.isNullOrBlank()) {
                val first = hubs.first()
                urlField.setText(first.endpoint.baseUrl)
                HomeAssistantDriver.getToken(prefs, first.endpoint)?.let { tok ->
                    if (tokenField.text.isNullOrBlank()) tokenField.setText(tok)
                }
            }
        }
    }

    dialog.setContentView(scroll)
    dialog.window?.apply {
        setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
        setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    if (activity.isAlive()) {
        UiKit.bindDestroyAutoDismiss(dialog)
        dialog.show()
    }
}
