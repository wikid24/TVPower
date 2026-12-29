package com.nic.lgpower.ui.pc

import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import java.util.Locale

/**
 * Multi-choice dialog to show/hide PC shortcut categories (built-in and user-created).
 */
fun Activity.showPcCategoryVisibilityDialog(
    prefs: SharedPreferences,
    onChanged: () -> Unit,
) {
    val cats = PcShortcutStore.allCategories(prefs).toTypedArray()
    val labels = cats.map {
        val locLabel = it.localizedLabel(this)
        if (it.key == PcShortcutStore.Category.CUSTOM.key) getString(R.string.pc_cat_uncheck_more_fmt, locLabel) else locLabel
    }.toTypedArray()
    val checked = BooleanArray(cats.size) { i -> PcShortcutStore.isCategoryVisible(prefs, cats[i].key) }

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 22,
        defaultHeightFraction = 0.52f,
    )
    val root = sheet.sheetRoot
    val titleView = TextView(this).apply {
        text = getString(R.string.pc_categories_show_hide)
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12) }
    }
    root.addView(titleView)

    val listCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14f * d
            setStroke(dp(1), theme.divider)
        }
        clipToOutline = true
    }
    cats.forEachIndexed { i, _ ->
        if (i > 0) {
            listCard.addView(View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    .also { it.marginStart = dp(14) }
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
        }
        row.addView(TextView(this).apply {
            text = labels[i]
            textSize = 15f
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .also { it.marginEnd = dp(10) }
        })
        val sw = android.widget.Switch(this).apply {
            isChecked = checked[i]
            ThemeManager.styleSwitch(this, theme)
            setOnCheckedChangeListener { _, isChecked -> checked[i] = isChecked }
        }
        row.addView(sw)
        row.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sw.toggle()
        }
        listCard.addView(row)
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(listCard)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    root.addView(scroll)
    root.addView(TextView(this).apply {
        text = getString(R.string.common_done)
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ColorUtil.contrastText(accent))
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(accent)
            cornerRadius = 12f * d
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(46),
        ).also { it.topMargin = dp(14) }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            cats.forEachIndexed { i, cat ->
                PcShortcutStore.setCategoryVisible(prefs, cat.key, checked[i])
            }
            onChanged()
            sheet.dialog.dismiss()
        }
    })
    sheet.bindScrollableContent(scroll, titleView)
    sheet.show()
}

/**
 * Applies a clean monochrome Material vector icon matching the app's theme to media shortcut
 * chips (Prev, Play/Pause, Next, Stop, Mute, Vol+, Vol-) and strips any legacy emoji glyphs.
 */
fun TextView.applyPcShortcutMediaIcon(
    spec: String,
    rawLabel: String,
    iconSizePx: Int,
    tintColor: Int,
) {
    val cleanLabel = PcShortcutStore.stripLegacyMediaEmoji(spec, rawLabel)
    text = cleanLabel
    val sys = PcShortcutStore.SystemAction.fromSpec(spec)
    val iconRes = when {
        sys == PcShortcutStore.SystemAction.SHARE -> R.drawable.ic_share
        else -> when (HidProtocol.parseShortcut(spec)) {
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PREV_TRACK) -> R.drawable.ic_skip_previous
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PLAY_PAUSE) -> R.drawable.ic_play_pause
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_NEXT_TRACK) -> R.drawable.ic_skip_next
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_STOP) -> R.drawable.ic_media_stop
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_MUTE) -> R.drawable.ic_android_mute
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_UP) -> R.drawable.ic_volume_up
            HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_DOWN) -> R.drawable.ic_volume_down
            else -> null
        }
    }
    if (iconRes != null) {
        val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
        if (icon != null) {
            icon.setBounds(0, 0, iconSizePx, iconSizePx)
            DrawableCompat.setTint(icon, tintColor)
            setCompoundDrawablesRelative(icon, null, null, null)
            compoundDrawablePadding = (5 * resources.displayMetrics.density).toInt()
            gravity = Gravity.CENTER_VERTICAL
            return
        }
    }
    setCompoundDrawablesRelative(null, null, null, null)
}

/**
 * Applies a subtle monochrome vector icon next to built-in PC shortcut category headers
 * (`Top Bar`, `PC Apps & Games`, `Media`, `Miscellaneous`, `Display`, `Power`) for instant
 * visual scanning across the More sheet, Organize Shortcuts editor, and Landscape pane.
 */
fun TextView.applyPcCategoryHeaderIcon(
    categoryKey: String,
    tintColor: Int,
    iconSizeDp: Int = 14,
) {
    val iconRes = when (categoryKey) {
        PcShortcutStore.Category.CUSTOM.key -> R.drawable.ic_android_keyboard
        PcShortcutStore.PC_APPS_CATEGORY_KEY -> R.drawable.ic_apps
        PcShortcutStore.Category.MEDIA.key -> R.drawable.ic_media
        PcShortcutStore.Category.MISC.key -> R.drawable.ic_tune
        PcShortcutStore.Category.DISPLAY.key -> R.drawable.ic_display
        PcShortcutStore.Category.POWER.key -> R.drawable.ic_power
        else -> null
    }
    if (iconRes != null) {
        val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
        if (icon != null) {
            val d = resources.displayMetrics.density
            val px = (iconSizeDp * d).toInt()
            icon.setBounds(0, 0, px, px)
            DrawableCompat.setTint(icon, tintColor)
            setCompoundDrawablesRelative(icon, null, null, null)
            compoundDrawablePadding = (6 * d).toInt()
            gravity = Gravity.CENTER_VERTICAL
            return
        }
    }
    setCompoundDrawablesRelative(null, null, null, null)
}

private val PC_MOD_ALIASES: Map<String, Set<String>> = linkedMapOf(
    "Ctrl" to setOf("ctrl", "control", "lctrl"),
    "Shift" to setOf("shift", "lshift"),
    "Alt" to setOf("alt", "opt", "option", "lalt"),
    "Win" to setOf("win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui"),
)
private val PC_ALL_MOD_ALIASES: Set<String> = PC_MOD_ALIASES.values.flatten().toSet() +
    setOf("rctrl", "rshift", "ralt", "altgr", "rwin", "rgui")

private fun Activity.styledDialogInput(
    theme: ThemeConfig,
    hintText: String,
    initial: String,
): EditText {
    val d = resources.displayMetrics.density
    val dp12 = (12 * d).toInt()
    val dp10 = (10 * d).toInt()
    return EditText(this).apply {
        hint = hintText
        setText(initial)
        setSingleLine()
        textSize = 15f
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            cornerRadius = 10f * d
            setStroke((1 * d).toInt(), theme.btnGhostBorder)
        }
        setPadding(dp12, dp10, dp12, dp10)
    }
}

private fun TextView.styleToggleChip(theme: ThemeConfig, density: Float, active: Boolean) {
    background = GradientDrawable().apply {
        cornerRadius = 8f * density
        setColor(if (active) theme.btnAccentBg else theme.circleBtnBg)
        if (!active) setStroke((1 * density).toInt(), theme.btnGhostBorder)
    }
    setTextColor(if (active) theme.btnAccentText else theme.primaryText)
}

/**
 * Dialog to create, rename, or delete a user-defined PC shortcut category.
 */
fun Activity.showCustomCategoryDialog(
    prefs: SharedPreferences,
    editing: PcShortcutStore.CategoryInfo? = null,
    onChanged: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
    }

    val nameField = styledDialogInput(theme, getString(R.string.pc_cat_name_hint), editing?.label ?: "")
    val errView = TextView(this).apply {
        textSize = 12f
        setTextColor(0xFFE05555.toInt())
        visibility = View.GONE
        setPadding(dp(2), dp(4), 0, 0)
    }
    nameField.doAfterTextChanged { errView.visibility = View.GONE }
    root.addView(nameField)
    root.addView(errView)

    val builder = AlertDialog.Builder(this)
        .setTitle(if (editing == null) R.string.pc_category_add_title else R.string.pc_category_edit_title)
        .setView(root)
        .setPositiveButton(if (editing == null) R.string.common_add else R.string.common_save, null)
        .setNegativeButton(R.string.common_cancel, null)

    if (editing != null && !editing.isBuiltIn) {
        builder.setNeutralButton(R.string.common_delete) { _, _ ->
            val count = PcShortcutStore.listForCategoryKey(prefs, editing.key).size
            val msg = if (count > 0) {
                resources.getQuantityString(R.plurals.pc_cat_delete_with_count, count, editing.label, count)
            } else {
                getString(R.string.pc_cat_delete_empty_fmt, editing.label)
            }
            val delDialog = AlertDialog.Builder(this)
                .setTitle(R.string.pc_category_delete_title)
                .setMessage(msg)
                .setPositiveButton(R.string.common_delete) { _, _ ->
                    PcShortcutStore.removeCustomCategory(prefs, editing.key)
                    onChanged()
                }
                .setNegativeButton(R.string.common_cancel, null)
                .create()
            if (isFinishing || isDestroyed) return@setNeutralButton
            com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(delDialog)
            delDialog.show()
            com.nic.lgpower.ui.views.UiKit.styleAlertDialog(delDialog, theme)
        }
    }

    val dialog = builder.create()
    dialog.setOnShowListener {
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val clean = nameField.text.toString().trim()
            if (clean.isEmpty()) {
                errView.text = getString(R.string.pc_category_enter_name)
                errView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val duplicate = PcShortcutStore.allCategories(prefs).any {
                (it.label.equals(clean, ignoreCase = true) ||
                    it.localizedLabel(this).equals(clean, ignoreCase = true)) &&
                    it.key != editing?.key
            }
            if (duplicate) {
                errView.text = getString(R.string.pc_category_exists_fmt, clean)
                errView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (editing == null) {
                PcShortcutStore.addCustomCategory(prefs, clean)
            } else {
                PcShortcutStore.renameCustomCategory(prefs, editing.key, clean)
            }
            dialog.dismiss()
            onChanged()
        }
    }
    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
}

/**
 * Shared Add / Edit / Remove dialog for categorized PC keyboard shortcuts & system actions
 * (Keyboard combos, Media controls, Display presets, and Power / Wake-on-LAN actions).
 */
fun Activity.showPcShortcutDialog(
    prefs: SharedPreferences,
    editing: PcShortcutStore.Shortcut? = null,
    initialCategoryKey: String = editing?.categoryKey ?: PcShortcutStore.Category.CUSTOM.key,
    onChanged: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(10), dp(20), dp(14))
    }

    fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text
        isAllCaps = true
        textSize = 11f
        letterSpacing = 0.06f
        setTextColor(theme.sectionLabel)
        setPadding(0, dp(10), 0, dp(6))
    }

    val hostOs = PcModePrefs.getHostOs(prefs)
    val isMac = hostOs.isMacOs
    val allCats = PcShortcutStore.allCategories(prefs)
    var selectedCategoryKey = if (allCats.any { it.key == initialCategoryKey }) {
        initialCategoryKey
    } else {
        PcShortcutStore.Category.CUSTOM.key
    }

    val specHintRes = if (isMac) R.string.pc_shortcut_spec_hint_macos else R.string.pc_shortcut_spec_hint
    val specField = styledDialogInput(theme, getString(specHintRes), editing?.spec ?: "")
    val labelField = styledDialogInput(theme, getString(R.string.pc_shortcut_label_hint), editing?.label ?: "")
    val errorView = TextView(this).apply {
        textSize = 12f
        setTextColor(0xFFE05555.toInt())
        visibility = View.GONE
        setPadding(dp(2), dp(4), 0, 0)
    }

    // Location selector pills (Top Bar + More ▾ categories)
    root.addView(sectionLabel(getString(R.string.pc_shortcut_sec_location)))
    val catRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val catViews = LinkedHashMap<String, TextView>()
    fun refreshCatChips() {
        catViews.forEach { (catKey, tv) -> tv.styleToggleChip(theme, d, catKey == selectedCategoryKey) }
    }
    allCats.forEach { cat ->
        val tv = TextView(this).apply {
            text = cat.localizedLabel(this@showPcShortcutDialog)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener {
                selectedCategoryKey = cat.key
                refreshCatChips()
            }
        }
        catViews[cat.key] = tv
        catRow.addView(tv)
    }
    refreshCatChips()
    root.addView(catRow)

    // Quick modifier toggles (Ctrl, Shift, Alt/⌥ Opt, Win/⌘ Cmd)
    root.addView(sectionLabel(getString(R.string.pc_shortcut_sec_modifiers)))
    val modRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val modViews = LinkedHashMap<String, TextView>()

    fun splitCurrentTokens(): MutableList<String> =
        specField.text.toString().split("+").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun refreshModChips() {
        val toks = splitCurrentTokens().map { it.lowercase(Locale.ROOT) }.toSet()
        PC_MOD_ALIASES.forEach { (name, aliases) ->
            modViews[name]?.styleToggleChip(theme, d, toks.any { it in aliases })
        }
    }

    PC_MOD_ALIASES.forEach { (name, aliases) ->
        val displayLabel = when {
            isMac && name == "Alt" -> "⌥ Opt"
            isMac && name == "Win" -> "⌘ Cmd"
            else -> name
        }
        val insertToken = when {
            isMac && name == "Alt" -> "Opt"
            isMac && name == "Win" -> "Cmd"
            else -> name
        }
        val chip = TextView(this).apply {
            text = displayLabel
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                val toks = if (specField.text.toString().startsWith("action:")) mutableListOf() else splitCurrentTokens()
                val had = toks.removeAll { it.lowercase(Locale.ROOT) in aliases }
                if (!had) {
                    val insertAt = toks.indexOfFirst { it.lowercase(Locale.ROOT) !in PC_ALL_MOD_ALIASES }
                        .let { if (it < 0) toks.size else it }
                    toks.add(insertAt, insertToken)
                }
                val onlyModifiers = toks.isNotEmpty() && toks.all { it.lowercase(Locale.ROOT) in PC_ALL_MOD_ALIASES }
                val next = if (onlyModifiers) toks.joinToString("+") + "+" else toks.joinToString("+")
                specField.setText(next)
                specField.setSelection(next.length)
                refreshModChips()
            }
        }
        modViews[name] = chip
        modRow.addView(chip)
    }
    root.addView(modRow)

    // Collapsible special-key picker (Arrows, Nav/System, F1-F12) for 1-tap shortcut building
    val specialKeysWrap = WrapLayout(this).apply {
        hGapPx = dp(5)
        vGapPx = dp(5)
        visibility = View.GONE
    }
    val specialToggle = TextView(this).apply {
        text = context.getString(R.string.pc_insert_special_key)
        textSize = 12f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(theme.btnAccentBg)
        setPadding(0, dp(10), 0, dp(6))
        setOnClickListener {
            val open = specialKeysWrap.visibility != View.VISIBLE
            specialKeysWrap.visibility = if (open) View.VISIBLE else View.GONE
            text = context.getString(if (open) R.string.pc_hide_special_keys else R.string.pc_insert_special_key)
        }
    }
    val pickerKeys: List<Pair<String, String>> = listOf(
        "←" to "Left",
        "↑" to "Up",
        "↓" to "Down",
        "→" to "Right",
        "Tab" to "Tab",
        "Esc" to "Esc",
        "Enter" to "Enter",
        "Bksp" to "Backspace",
        "Del" to "Del",
        "Space" to "Space",
    ) + HidProtocol.NAV_SPECIAL_KEYS.map { it.label to it.token } +
        HidProtocol.FUNCTION_KEYS.map { it.label to it.token }

    pickerKeys.forEach { (chipLabel, token) ->
        val chip = TextView(this).apply {
            text = chipLabel
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = 7f * d
                setColor(theme.circleBtnBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setOnClickListener {
                val base = if (specField.text.toString().startsWith("action:")) mutableListOf() else splitCurrentTokens()
                val modsOnly = base.filter { it.lowercase(Locale.ROOT) in PC_ALL_MOD_ALIASES }.toMutableList()
                modsOnly.add(token)
                val next = modsOnly.joinToString("+")
                specField.setText(next)
                specField.setSelection(next.length)
                refreshModChips()
            }
        }
        specialKeysWrap.addView(chip)
    }
    root.addView(specialToggle)
    root.addView(specialKeysWrap)

    root.addView(sectionLabel(getString(R.string.pc_shortcut_sec_keys)))
    root.addView(specField)
    root.addView(errorView)

    root.addView(sectionLabel(getString(R.string.pc_shortcut_sec_label)))
    root.addView(labelField)

    // Categorized 1-tap Presets (Media, Miscellaneous, Display, Power, Keyboard)
    root.addView(sectionLabel(getString(R.string.pc_shortcut_sec_presets)))
    val presetGroups = listOf(
        PcShortcutStore.Category.MEDIA to getString(R.string.remote_media),
        PcShortcutStore.Category.MISC to getString(R.string.pc_preset_cat_misc),
        PcShortcutStore.Category.DISPLAY to getString(R.string.pc_preset_cat_display_wifi),
        PcShortcutStore.Category.POWER to getString(R.string.pc_preset_cat_power),
        PcShortcutStore.Category.CUSTOM to getString(R.string.remote_keyboard),
    )
    val activePresets = PcShortcutStore.presetsFor(hostOs)
    presetGroups.forEach { (cat, heading) ->
        val groupItems = activePresets.filter { it.category == cat }
        if (groupItems.isEmpty()) return@forEach
        root.addView(TextView(this).apply {
            text = heading
            textSize = 11f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(6), 0, dp(4))
        })
        val wrap = WrapLayout(this).apply {
            hGapPx = dp(6)
            vGapPx = dp(6)
        }
        groupItems.forEach { preset ->
            val localizedPresetLabel = PcShortcutStore.SystemAction.fromSpec(preset.spec)
                ?.localizedLabel(this)
                ?: preset.label
            val chip = TextView(this).apply {
                textSize = 12f
                setTextColor(theme.primaryText)
                applyPcShortcutMediaIcon(
                    spec = preset.spec,
                    rawLabel = localizedPresetLabel,
                    iconSizePx = dp(15),
                    tintColor = theme.primaryText,
                )
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(theme.circleBtnBg)
                    setStroke(dp(1), theme.btnGhostBorder)
                }
                setOnClickListener {
                    specField.setText(preset.spec)
                    specField.setSelection(preset.spec.length)
                    labelField.setText(localizedPresetLabel)
                    refreshModChips()
                }
            }
            wrap.addView(chip)
        }
        root.addView(wrap)
    }

    specField.doAfterTextChanged {
        errorView.visibility = View.GONE
        refreshModChips()
    }
    refreshModChips()

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(20))
        addView(root)
    }

    val builder = AlertDialog.Builder(this)
        .setTitle(if (editing == null) R.string.pc_shortcut_add_title else R.string.pc_shortcut_edit_title)
        .setView(scroll)
        .setPositiveButton(R.string.common_save, null)
        .setNegativeButton(R.string.common_cancel, null)

    if (editing != null) {
        builder.setNeutralButton(R.string.common_remove) { _, _ ->
            PcShortcutStore.remove(prefs, editing.id)
            onChanged()
        }
    }

    val dialog = builder.create()
    @Suppress("DEPRECATION")
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.setOnShowListener {
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val rawSpec = specField.text.toString().trim()
            if (!PcShortcutStore.isValidSpec(rawSpec)) {
                errorView.text = getString(R.string.pc_shortcut_unrecognized)
                errorView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val cleanLabel = labelField.text.toString().trim().ifBlank {
                PcShortcutStore.SystemAction.fromSpec(rawSpec)?.localizedLabel(this)
                    ?: PcShortcutStore.defaultLabelFor(rawSpec, hostOs)
            }
            if (editing == null) {
                PcShortcutStore.add(prefs, cleanLabel, rawSpec, selectedCategoryKey)
            } else {
                val updated = PcShortcutStore.list(prefs).map {
                    if (it.id == editing.id) {
                        it.copy(
                            label = cleanLabel,
                            spec = rawSpec,
                            categoryKey = selectedCategoryKey,
                        )
                    } else {
                        it
                    }
                }
                PcShortcutStore.save(prefs, updated)
            }
            dialog.dismiss()
            onChanged()
        }
    }
    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
}

/**
 * Visual drag-and-drop shortcuts editor sheet using the exact same live button chips and category
 * cards shown on the PC remote screen.
 */
fun Activity.showPcOrganizeShortcutsSheet(
    prefs: SharedPreferences,
    onChanged: () -> Unit,
) {
    PcShortcutsVisualEditor.showEditorSheet(this, prefs, onChanged)
}
