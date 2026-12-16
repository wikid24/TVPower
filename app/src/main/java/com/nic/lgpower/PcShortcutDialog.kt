package com.nic.lgpower

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged

/**
 * Multi-choice dialog to show/hide PC shortcut categories (built-in and user-created).
 */
fun Activity.showPcCategoryVisibilityDialog(
    prefs: SharedPreferences,
    onChanged: () -> Unit,
) {
    val cats = PcShortcutStore.allCategories(prefs).toTypedArray()
    val labels = cats.map { it.label }.toTypedArray()
    val checked = BooleanArray(cats.size) { i -> PcShortcutStore.isCategoryVisible(prefs, cats[i].key) }

    AlertDialog.Builder(this)
        .setTitle("Visible Shortcut Categories")
        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
            checked[which] = isChecked
        }
        .setPositiveButton("Done") { _, _ ->
            cats.forEachIndexed { i, cat ->
                PcShortcutStore.setCategoryVisible(prefs, cat.key, checked[i])
            }
            onChanged()
        }
        .setNegativeButton("Cancel", null)
        .show()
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

    val nameField = EditText(this).apply {
        hint = "e.g. Gaming, Work, Browser"
        setText(editing?.label ?: "")
        setSingleLine()
        textSize = 15f
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            cornerRadius = 10f * d
            setStroke(dp(1), theme.btnGhostBorder)
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }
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
        .setTitle(if (editing == null) "Add Custom Category" else "Edit Category")
        .setView(root)
        .setPositiveButton(if (editing == null) "Add" else "Save", null)
        .setNegativeButton("Cancel", null)

    if (editing != null && !editing.isBuiltIn) {
        builder.setNeutralButton("Delete") { _, _ ->
            val count = PcShortcutStore.listForCategoryKey(prefs, editing.key).size
            val msg = if (count > 0) {
                "Delete \"${editing.label}\" and its $count shortcut${if (count == 1) "" else "s"}?"
            } else {
                "Delete category \"${editing.label}\"?"
            }
            AlertDialog.Builder(this)
                .setTitle("Delete Category")
                .setMessage(msg)
                .setPositiveButton("Delete") { _, _ ->
                    PcShortcutStore.removeCustomCategory(prefs, editing.key)
                    onChanged()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    val dialog = builder.create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val clean = nameField.text.toString().trim()
            if (clean.isEmpty()) {
                errView.text = "Please enter a category name."
                errView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val duplicate = PcShortcutStore.allCategories(prefs).any {
                it.label.equals(clean, ignoreCase = true) && it.key != editing?.key
            }
            if (duplicate) {
                errView.text = "A category named \"$clean\" already exists."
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
    dialog.show()
}

/**
 * Shared Add / Edit / Remove dialog for categorized PC keyboard shortcuts & system actions
 * (Keyboard combos, Media controls, Display presets, Power / Wake-on-LAN actions, and colors).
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
        setPadding(dp(20), dp(10), dp(20), dp(4))
    }

    fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 11f
        letterSpacing = 0.06f
        setTextColor(theme.sectionLabel)
        setPadding(0, dp(10), 0, dp(6))
    }

    fun styledInput(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        setSingleLine()
        textSize = 15f
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            cornerRadius = 10f * d
            setStroke(dp(1), theme.btnGhostBorder)
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    var selectedCategoryKey = initialCategoryKey
    var selectedColor: Int? = editing?.color

    val specField = styledInput("e.g. Alt+F4, Next, Prev, or pick a preset below", editing?.spec ?: "")
    val labelField = styledInput("Optional short label (auto from action)", editing?.label ?: "")
    val errorView = TextView(this).apply {
        textSize = 12f
        setTextColor(0xFFE05555.toInt())
        visibility = View.GONE
        setPadding(dp(2), dp(4), 0, 0)
    }

    // Category selector pills (built-in + custom)
    root.addView(sectionLabel("CATEGORY"))
    val catRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val allCats = PcShortcutStore.allCategories(prefs)
    val catViews = LinkedHashMap<String, TextView>()
    fun refreshCatChips() {
        catViews.forEach { (catKey, tv) ->
            val active = catKey == selectedCategoryKey
            tv.background = GradientDrawable().apply {
                cornerRadius = 8f * d
                setColor(if (active) theme.btnAccentBg else theme.circleBtnBg)
                if (!active) setStroke(dp(1), theme.btnGhostBorder)
            }
            tv.setTextColor(if (active) theme.btnAccentText else theme.primaryText)
        }
    }
    allCats.forEach { cat ->
        val tv = TextView(this).apply {
            text = cat.label
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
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

    // Shortcut color swatches
    root.addView(sectionLabel("COLOR"))
    val colorRow = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
    }
    val swatchViews = LinkedHashMap<Int?, View>()
    fun refreshColorSwatches() {
        swatchViews.forEach { (col, view) ->
            val active = col == selectedColor
            if (col == null) {
                val tv = view as TextView
                tv.setTextColor(if (active) theme.btnAccentText else theme.secondaryText)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(if (active) theme.btnAccentBg else theme.circleBtnBg)
                    if (!active) setStroke(dp(1), theme.btnGhostBorder)
                }
            } else {
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(col)
                    if (active) {
                        setStroke(dp(3), theme.primaryText)
                    } else {
                        setStroke(dp(1), ColorUtil.withAlpha(theme.primaryText, 0x33))
                    }
                }
                view.scaleX = if (active) 1.12f else 1f
                view.scaleY = if (active) 1.12f else 1f
            }
        }
    }
    val defaultSwatch = TextView(this).apply {
        text = "Default"
        textSize = 11.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(5), dp(10), dp(5))
        setOnClickListener {
            selectedColor = null
            refreshColorSwatches()
        }
    }
    swatchViews[null] = defaultSwatch
    colorRow.addView(defaultSwatch)

    PcShortcutStore.COLOR_PALETTE.forEach { (name, argb) ->
        val dot = View(this).apply {
            contentDescription = name
            layoutParams = ViewGroup.LayoutParams(dp(26), dp(26))
            setOnClickListener {
                selectedColor = argb
                refreshColorSwatches()
            }
        }
        swatchViews[argb] = dot
        colorRow.addView(dot)
    }
    refreshColorSwatches()
    root.addView(colorRow)

    // Quick modifier toggles (Ctrl, Shift, Alt, Win)
    root.addView(sectionLabel("MODIFIERS"))
    val modRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val modNames = listOf("Ctrl", "Shift", "Alt", "Win")
    val modViews = LinkedHashMap<String, TextView>()

    fun splitCurrentTokens(): MutableList<String> =
        specField.text.toString().split("+").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun styleModChip(tv: TextView, active: Boolean) {
        tv.background = GradientDrawable().apply {
            cornerRadius = 8f * d
            setColor(if (active) theme.btnAccentBg else theme.circleBtnBg)
            if (!active) setStroke(dp(1), theme.btnGhostBorder)
        }
        tv.setTextColor(if (active) theme.btnAccentText else theme.primaryText)
    }

    fun refreshModChips() {
        val toks = splitCurrentTokens().map { it.lowercase() }.toSet()
        modNames.forEach { name ->
            val active = when (name) {
                "Ctrl" -> toks.any { it in setOf("ctrl", "control", "lctrl") }
                "Shift" -> toks.any { it in setOf("shift", "lshift") }
                "Alt" -> toks.any { it in setOf("alt", "opt", "option", "lalt") }
                "Win" -> toks.any { it in setOf("win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui") }
                else -> false
            }
            modViews[name]?.let { styleModChip(it, active) }
        }
    }

    val allModAliases = setOf(
        "ctrl", "control", "lctrl", "rctrl",
        "shift", "lshift", "rshift",
        "alt", "opt", "option", "lalt", "ralt", "altgr",
        "win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui", "rwin", "rgui",
    )

    modNames.forEach { name ->
        val chip = TextView(this).apply {
            text = name
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                val aliases = when (name) {
                    "Ctrl" -> setOf("ctrl", "control", "lctrl")
                    "Shift" -> setOf("shift", "lshift")
                    "Alt" -> setOf("alt", "opt", "option", "lalt")
                    "Win" -> setOf("win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui")
                    else -> emptySet()
                }
                val toks = if (specField.text.toString().startsWith("action:")) mutableListOf() else splitCurrentTokens()
                val had = toks.removeAll { it.lowercase() in aliases }
                if (!had) {
                    val insertAt = toks.indexOfFirst { it.lowercase() !in allModAliases }
                        .let { if (it < 0) toks.size else it }
                    toks.add(insertAt, name)
                }
                val onlyModifiers = toks.isNotEmpty() && toks.all { it.lowercase() in allModAliases }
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
        text = "Insert special key (Arrows, F1–F12, Nav…) ▾"
        textSize = 12f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(theme.btnAccentBg)
        setPadding(0, dp(10), 0, dp(6))
        setOnClickListener {
            val open = specialKeysWrap.visibility != View.VISIBLE
            specialKeysWrap.visibility = if (open) View.VISIBLE else View.GONE
            text = if (open) "Hide special keys ▴" else "Insert special key (Arrows, F1–F12, Nav…) ▾"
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
                val modsOnly = base.filter { it.lowercase() in allModAliases }.toMutableList()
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

    root.addView(sectionLabel("KEYS OR ACTION"))
    root.addView(specField)
    root.addView(errorView)

    root.addView(sectionLabel("BUTTON LABEL"))
    root.addView(labelField)

    // Categorized 1-tap Presets (Media, Display, Power, Keyboard)
    root.addView(sectionLabel("QUICK PRESETS"))
    val presetGroups = listOf(
        PcShortcutStore.Category.MEDIA to "Media",
        PcShortcutStore.Category.DISPLAY to "Display (Wi-Fi PC)",
        PcShortcutStore.Category.POWER to "Power & System",
        PcShortcutStore.Category.CUSTOM to "Keyboard",
    )
    presetGroups.forEach { (cat, heading) ->
        val groupItems = PcShortcutStore.PRESETS.filter { it.category == cat }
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
            val chip = TextView(this).apply {
                text = preset.label
                textSize = 12f
                setTextColor(theme.primaryText)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(theme.circleBtnBg)
                    setStroke(dp(1), theme.btnGhostBorder)
                }
                setOnClickListener {
                    specField.setText(preset.spec)
                    specField.setSelection(preset.spec.length)
                    labelField.setText(preset.label)
                    // Keep user's custom category if they opened Add from a custom category
                    if (PcShortcutStore.Category.entries.any { it.key == selectedCategoryKey }) {
                        selectedCategoryKey = preset.category.key
                        refreshCatChips()
                    }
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

    val scroll = ScrollView(this).apply { addView(root) }

    val builder = AlertDialog.Builder(this)
        .setTitle(if (editing == null) "Add PC Shortcut" else "Edit PC Shortcut")
        .setView(scroll)
        .setPositiveButton("Save", null)
        .setNegativeButton("Cancel", null)

    if (editing != null) {
        builder.setNeutralButton("Remove") { _, _ ->
            PcShortcutStore.remove(prefs, editing.id)
            onChanged()
        }
    }

    val dialog = builder.create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val rawSpec = specField.text.toString().trim()
            if (!PcShortcutStore.isValidSpec(rawSpec)) {
                errorView.text = "Unrecognized key or action. Try e.g. Alt+F4, Next, Prev, or pick a preset."
                errorView.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val cleanLabel = labelField.text.toString().trim()
                .ifBlank { PcShortcutStore.defaultLabelFor(rawSpec) }
            if (editing == null) {
                PcShortcutStore.add(prefs, cleanLabel, rawSpec, selectedCategoryKey, selectedColor)
            } else {
                val updated = PcShortcutStore.list(prefs).map {
                    if (it.id == editing.id) {
                        it.copy(
                            label = cleanLabel,
                            spec = rawSpec,
                            categoryKey = selectedCategoryKey,
                            color = selectedColor,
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
    dialog.show()
}
