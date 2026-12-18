package com.nic.lgpower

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
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator

/**
 * Multi-choice dialog to show/hide PC shortcut categories (built-in and user-created).
 */
fun Activity.showPcCategoryVisibilityDialog(
    prefs: SharedPreferences,
    onChanged: () -> Unit,
) {
    val cats = PcShortcutStore.allCategories(prefs).toTypedArray()
    val labels = cats.map {
        if (it.key == PcShortcutStore.Category.CUSTOM.key) "${it.label} (uncheck → More ▾)" else it.label
    }.toTypedArray()
    val checked = BooleanArray(cats.size) { i -> PcShortcutStore.isCategoryVisible(prefs, cats[i].key) }

    AlertDialog.Builder(this)
        .setTitle("Show / Hide Categories")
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
    val iconRes = when (HidProtocol.parseShortcut(spec)) {
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PREV_TRACK) -> R.drawable.ic_skip_previous
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PLAY_PAUSE) -> R.drawable.ic_play_pause
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_NEXT_TRACK) -> R.drawable.ic_skip_next
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_STOP) -> R.drawable.ic_media_stop
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_MUTE) -> R.drawable.ic_android_mute
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_UP) -> R.drawable.ic_volume_up
        HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_DOWN) -> R.drawable.ic_volume_down
        else -> null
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
 * Lightweight, zero-dependency bottom sheet container with a free-dragging top grab handle:
 * drag up or down to resize smoothly to any height (stays where released without snapping to
 * half-screen or full-screen), or pull down past minimum height to swipe-dismiss.
 */
class DraggableBottomSheet(
    val dialog: Dialog,
    val sheetRoot: LinearLayout,
    val handleZone: FrameLayout,
    private val compactHeightPx: Int,
    val defaultHeightPx: Int,
    private val expandedHeightPx: Int,
) {
    private var boundContent: View? = null
    private var naturalDefaultHeightPx: Int? = null

    fun bindScrollableContent(content: View, vararg extraDragViews: View) {
        boundContent = content
        content.post {
            if (naturalDefaultHeightPx == null && content.height > 0) {
                naturalDefaultHeightPx = content.height.coerceIn(compactHeightPx, defaultHeightPx)
            }
        }
        attachDragTouch(handleZone)
        extraDragViews.forEach { attachDragTouch(it) }
    }

    private fun restingDefaultHeight(): Int = naturalDefaultHeightPx ?: defaultHeightPx

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragTouch(target: View) {
        val d = sheetRoot.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        var downRawY = 0f
        var prevRawY = 0f
        var lastDy = 0f
        var startH = defaultHeightPx

        target.setOnTouchListener { _, event ->
            val content = boundContent ?: return@setOnTouchListener false
            val baseDefaultH = restingDefaultHeight()
            val minDragH = minOf(compactHeightPx, baseDefaultH)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetRoot.animate().cancel()
                    downRawY = event.rawY
                    prevRawY = downRawY
                    lastDy = 0f
                    startH = content.height.takeIf { it > 0 } ?: baseDefaultH
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDy = event.rawY - downRawY
                    lastDy = event.rawY - prevRawY
                    prevRawY = event.rawY

                    val desiredH = startH - totalDy.toInt()
                    if (desiredH >= minDragH) {
                        if (sheetRoot.translationY != 0f) sheetRoot.translationY = 0f
                        setContentHeight(content, desiredH.coerceAtMost(expandedHeightPx))
                    } else {
                        setContentHeight(content, minDragH)
                        sheetRoot.translationY = (minDragH - desiredH).toFloat()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (sheetRoot.translationY > dp(72) || (sheetRoot.translationY > dp(18) && lastDy > dp(5))) {
                        sheetRoot.animate()
                            .translationY(sheetRoot.height.toFloat().coerceAtLeast(dp(300).toFloat()))
                            .setDuration(150)
                            .withEndAction { dialog.dismiss() }
                            .start()
                    } else if (sheetRoot.translationY != 0f) {
                        sheetRoot.animate().translationY(0f).setDuration(160).start()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setContentHeight(content: View, heightPx: Int) {
        val lp = content.layoutParams ?: return
        if (lp.height != heightPx) {
            lp.height = heightPx
            content.layoutParams = lp
        }
    }

    fun show() {
        dialog.show()
    }
}

fun Activity.createDraggableBottomSheet(
    theme: ThemeConfig,
    horizontalPaddingDp: Int = 18,
    bottomPaddingDp: Int = 22,
    defaultHeightFraction: Float = 0.48f,
): DraggableBottomSheet {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val screenH = resources.displayMetrics.heightPixels

    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scrim = FrameLayout(this).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        setOnClickListener { dialog.dismiss() }
    }

    val sheetRoot = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setPadding(dp(horizontalPaddingDp), dp(4), dp(horizontalPaddingDp), dp(bottomPaddingDp))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            val r = 22f * d
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        )
    }

    // Generous touch target around the visible grab pill so dragging/tapping feels effortless
    val handleZone = FrameLayout(this).apply {
        contentDescription = "Drag to expand, contract, or close"
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(28),
        )
        addView(View(this@createDraggableBottomSheet).apply {
            background = GradientDrawable().apply {
                cornerRadius = 3f * d
                setColor(ColorUtil.withAlpha(theme.secondaryText, 0x66))
            }
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(4), Gravity.CENTER)
        })
    }
    sheetRoot.addView(handleZone)
    scrim.addView(sheetRoot)

    dialog.setContentView(scrim)
    // Configure window layout AFTER setContentView so MATCH_PARENT width/height is honored
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }

    return DraggableBottomSheet(
        dialog = dialog,
        sheetRoot = sheetRoot,
        handleZone = handleZone,
        compactHeightPx = (screenH * 0.28f).toInt(),
        defaultHeightPx = (screenH * defaultHeightFraction).toInt(),
        expandedHeightPx = (screenH * 0.84f).toInt(),
    )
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

    val nameField = styledDialogInput(theme, "e.g. Gaming, Work, Browser", editing?.label ?: "")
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
        textSize = 11f
        letterSpacing = 0.06f
        setTextColor(theme.sectionLabel)
        setPadding(0, dp(10), 0, dp(6))
    }

    var selectedCategoryKey = initialCategoryKey

    val specField = styledDialogInput(theme, "e.g. Alt+F4, Next, Prev, or pick a preset below", editing?.spec ?: "")
    val labelField = styledDialogInput(theme, "Optional short label (auto from action)", editing?.label ?: "")
    val errorView = TextView(this).apply {
        textSize = 12f
        setTextColor(0xFFE05555.toInt())
        visibility = View.GONE
        setPadding(dp(2), dp(4), 0, 0)
    }

    // Location selector pills (Top Bar + More ▾ categories)
    root.addView(sectionLabel("LOCATION (TOP BAR OR MORE ▾)"))
    val catRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val allCats = PcShortcutStore.allCategories(prefs)
    val catViews = LinkedHashMap<String, TextView>()
    fun refreshCatChips() {
        catViews.forEach { (catKey, tv) -> tv.styleToggleChip(theme, d, catKey == selectedCategoryKey) }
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

    // Quick modifier toggles (Ctrl, Shift, Alt, Win)
    root.addView(sectionLabel("MODIFIERS"))
    val modRow = WrapLayout(this).apply {
        hGapPx = dp(6)
        vGapPx = dp(6)
    }
    val modViews = LinkedHashMap<String, TextView>()

    fun splitCurrentTokens(): MutableList<String> =
        specField.text.toString().split("+").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun refreshModChips() {
        val toks = splitCurrentTokens().map { it.lowercase() }.toSet()
        PC_MOD_ALIASES.forEach { (name, aliases) ->
            modViews[name]?.styleToggleChip(theme, d, toks.any { it in aliases })
        }
    }

    PC_MOD_ALIASES.forEach { (name, aliases) ->
        val chip = TextView(this).apply {
            text = name
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                val toks = if (specField.text.toString().startsWith("action:")) mutableListOf() else splitCurrentTokens()
                val had = toks.removeAll { it.lowercase() in aliases }
                if (!had) {
                    val insertAt = toks.indexOfFirst { it.lowercase() !in PC_ALL_MOD_ALIASES }
                        .let { if (it < 0) toks.size else it }
                    toks.add(insertAt, name)
                }
                val onlyModifiers = toks.isNotEmpty() && toks.all { it.lowercase() in PC_ALL_MOD_ALIASES }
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
                val modsOnly = base.filter { it.lowercase() in PC_ALL_MOD_ALIASES }.toMutableList()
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

    // Categorized 1-tap Presets (Media, Miscellaneous, Display, Power, Keyboard)
    root.addView(sectionLabel("QUICK PRESETS"))
    val presetGroups = listOf(
        PcShortcutStore.Category.MEDIA to "Media",
        PcShortcutStore.Category.MISC to "Miscellaneous",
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
                textSize = 12f
                setTextColor(theme.primaryText)
                applyPcShortcutMediaIcon(
                    spec = preset.spec,
                    rawLabel = preset.label,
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
                    labelField.setText(preset.label)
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
    @Suppress("DEPRECATION")
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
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
    dialog.show()
}

/**
 * Full-width "Drag to Move" organizer sheet allowing the user to drag shortcuts directly between
 * the Top Bar and every More Actions category (Media, Display, Power, and custom categories),
 * reorder within categories, reorder More Actions categories, toggle visibility, or add/edit items.
 */
fun Activity.showPcOrganizeShortcutsSheet(
    prefs: SharedPreferences,
    onChanged: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(this)
    val accentColor = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 16,
        bottomPaddingDp = 18,
        defaultHeightFraction = 0.68f,
    )
    val dialog = sheet.dialog
    val root = sheet.sheetRoot

    // Header: title + "+ Category" + "Done"
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(4) }
    }
    val titleView = TextView(this).apply {
        text = "Organize Shortcuts"
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(titleView)

    val addCatBtn = TextView(this).apply {
        text = "+ Category"
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.secondaryText)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
    }
    val doneBtn = TextView(this).apply {
        text = "Done"
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ColorUtil.contrastText(accentColor))
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(accentColor)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            dialog.dismiss()
        }
    }
    header.addView(addCatBtn)
    header.addView(doneBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).also { it.marginStart = dp(8) })
    root.addView(header)

    val subtitleView = TextView(this).apply {
        text = "Drag ≡ to move shortcuts between Top Bar and all More Actions categories"
        textSize = 12f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10) }
    }
    root.addView(subtitleView)

    val recycler = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@showPcOrganizeShortcutsSheet)
        isVerticalScrollBarEnabled = true
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            sheet.defaultHeightPx,
        )
    }

    lateinit var dragHelper: ItemTouchHelper
    lateinit var adapter: PcShortcutSettingsAdapter
    fun reload() {
        adapter.setData(
            orderedCategories = PcShortcutStore.allCategories(prefs),
            hiddenCategoryKeys = PcShortcutStore.getHiddenCategoryKeys(prefs),
            shortcuts = PcShortcutStore.list(prefs),
            activeTheme = theme,
        )
    }

    adapter = PcShortcutSettingsAdapter(
        onStartDrag = { vh -> dragHelper.startDrag(vh) },
        onCategoryOrderCommitted = { orderedKeys ->
            PcShortcutStore.setCategoryOrderKeys(prefs, orderedKeys)
            reload()
            onChanged()
        },
        onShortcutsCommitted = { updated ->
            PcShortcutStore.save(prefs, updated)
            reload()
            onChanged()
        },
        onToggleCategoryVisible = { catKey, visible ->
            PcShortcutStore.setCategoryVisible(prefs, catKey, visible)
            reload()
            onChanged()
        },
        onAddShortcutToCategory = { catKey ->
            adapter.expandCategory(catKey)
            showPcShortcutDialog(prefs, initialCategoryKey = catKey) {
                reload()
                onChanged()
            }
        },
        onEditCustomCategory = { catInfo ->
            showCustomCategoryDialog(prefs, editing = catInfo) {
                reload()
                onChanged()
            }
        },
        onEditShortcut = { item ->
            showPcShortcutDialog(prefs, editing = item) {
                reload()
                onChanged()
            }
        },
        expandAllInitially = true,
    )
    recycler.adapter = adapter
    dragHelper = adapter.attachDragHelper(recycler)

    addCatBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showCustomCategoryDialog(prefs) {
            reload()
            onChanged()
        }
    }

    reload()
    root.addView(recycler)
    sheet.bindScrollableContent(recycler, titleView, subtitleView)
    sheet.show()
}
