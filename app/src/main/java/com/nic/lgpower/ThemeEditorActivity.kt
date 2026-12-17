package com.nic.lgpower

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Streamlined custom theme creator. Users pick a 1-tap mood preset, Dark/Light
 * background tone, and accent swatch with a live mini-remote preview — no manual
 * RGB tuning required (individual color fine-tuning stays tucked inside an
 * optional collapsible Advanced section).
 */
class ThemeEditorActivity : AppCompatActivity() {

    companion object {
        /** Theme id to copy seed colors from when creating a new theme. */
        const val EXTRA_BASE_ID = "base_id"
        /** Id of an existing custom theme to edit in place (optional). */
        const val EXTRA_EDIT_ID = "edit_id"
        /** Optional saved device id to assign the saved theme to instead of changing the global theme. */
        const val EXTRA_ASSIGN_DEVICE_ID = "assign_device_id"
    }

    private data class TonePreset(
        val name: String,
        val bg: Int,
        val surface: Int,
        val text: Int,
        val secondary: Int,
    )

    private data class StylePreset(
        val name: String,
        val light: Boolean,
        val toneIndex: Int,
        val accent: Int,
    )

    private val darkTones = listOf(
        TonePreset("Black",    0xFF000000.toInt(), 0xFF1A1A1A.toInt(), 0xFFFFFFFF.toInt(), 0xFF8E8E93.toInt()),
        TonePreset("Graphite", 0xFF141518.toInt(), 0xFF22242A.toInt(), 0xFFF5F6F8.toInt(), 0xFF989CA6.toInt()),
        TonePreset("Slate",    0xFF0F172A.toInt(), 0xFF1E293B.toInt(), 0xFFF1F5F9.toInt(), 0xFF94A3B8.toInt()),
        TonePreset("Forest",   0xFF0D1914.toInt(), 0xFF182A22.toInt(), 0xFFECFDF5.toInt(), 0xFF86A89B.toInt()),
        TonePreset("Plum",     0xFF181124.toInt(), 0xFF271D38.toInt(), 0xFFF5F0FF.toInt(), 0xFFA495BC.toInt()),
        TonePreset("Espresso", 0xFF1A1412.toInt(), 0xFF2A211E.toInt(), 0xFFFAF3EE.toInt(), 0xFFA8998F.toInt()),
    )

    private val lightTones = listOf(
        TonePreset("White",    0xFFF7F7F9.toInt(), 0xFFFFFFFF.toInt(), 0xFF141416.toInt(), 0xFF6B6E75.toInt()),
        TonePreset("Silver",   0xFFECEEF2.toInt(), 0xFFFFFFFF.toInt(), 0xFF181A1F.toInt(), 0xFF636875.toInt()),
        TonePreset("Cool",     0xFFEDF3F9.toInt(), 0xFFFFFFFF.toInt(), 0xFF102033.toInt(), 0xFF5D728A.toInt()),
        TonePreset("Cream",    0xFFF8F4EC.toInt(), 0xFFFFFDF9.toInt(), 0xFF2B2118.toInt(), 0xFF7B6B5C.toInt()),
        TonePreset("Sage",     0xFFEEF5F1.toInt(), 0xFFFAFDFA.toInt(), 0xFF13261C.toInt(), 0xFF597365.toInt()),
        TonePreset("Blush",    0xFFF9EFF3.toInt(), 0xFFFFFBFC.toInt(), 0xFF2B1420.toInt(), 0xFF7D5C6C.toInt()),
    )

    private val stylePresets = listOf(
        StylePreset("Midnight",   light = false, toneIndex = 0, accent = 0xFFE63946.toInt()),
        StylePreset("Cobalt",     light = false, toneIndex = 2, accent = 0xFF2979FF.toInt()),
        StylePreset("Emerald",    light = false, toneIndex = 3, accent = 0xFF76B900.toInt()),
        StylePreset("Ocean",      light = false, toneIndex = 2, accent = 0xFF00BFA5.toInt()),
        StylePreset("Velvet",     light = false, toneIndex = 4, accent = 0xFF7C4DFF.toInt()),
        StylePreset("Espresso",   light = false, toneIndex = 5, accent = 0xFFF59E0B.toInt()),
        StylePreset("Snow",       light = true,  toneIndex = 0, accent = 0xFF2979FF.toInt()),
        StylePreset("Warm Paper", light = true,  toneIndex = 3, accent = 0xFFFF6B35.toInt()),
    )

    private val d get() = resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    private lateinit var active: ThemeConfig
    private var editingId: String? = null
    private var userTypedName = false
    private var suppressNameWatch = false
    private var advancedExpanded = false

    // Working seed state
    private var name = "My Theme"
    private var light = false
    private var seedBg = 0
    private var seedSurface = 0
    private var seedText = 0
    private var seedSecondary = 0
    private var seedAccent = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_theme_editor)
        SystemBars.applyTo(this, findViewById(R.id.editor_root), ThemeManager.getActiveTheme(this).windowBg)
        active = ThemeManager.getActiveTheme(this)

        editingId = intent.getStringExtra(EXTRA_EDIT_ID)
        val baseId = editingId ?: intent.getStringExtra(EXTRA_BASE_ID) ?: ThemeManager.getActiveThemeId(this)
        val base = runCatching { ThemeManager.listThemes(this).first { it.id == baseId } }
            .getOrElse { active }

        seedBg = base.seedBg
        seedSurface = base.seedSurface
        seedText = base.seedText
        seedSecondary = base.seedSecondary
        seedAccent = base.seedAccent
        light = base.statusBarLightIcons
        name = if (editingId != null) base.name else "${base.name} Copy"
        userTypedName = editingId != null

        styleChrome()
        findViewById<TextView>(R.id.editor_title).text = if (editingId != null) "Edit Theme" else "New Theme"

        findViewById<EditText>(R.id.edit_theme_name).apply {
            suppressNameWatch = true
            setText(name)
            setSelection(text.length)
            suppressNameWatch = false
            addTextChangedListener(SimpleWatcher {
                name = it
                if (!suppressNameWatch) userTypedName = it.isNotBlank()
            })
        }

        findViewById<View>(R.id.row_advanced_toggle).setOnClickListener {
            advancedExpanded = !advancedExpanded
            findViewById<View>(R.id.colors_group).visibility = if (advancedExpanded) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.tv_advanced_chevron).text = if (advancedExpanded) "Hide ▴" else "Show ▾"
        }

        rebuildControls()
        refreshPreview()

        findViewById<Button>(R.id.btn_save_theme).setOnClickListener { save() }
        findViewById<Button>(R.id.btn_cancel_theme).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_delete_theme).apply {
            visibility = if (editingId != null) View.VISIBLE else View.GONE
            setOnClickListener { confirmDelete() }
        }
    }

    private fun rebuildControls() {
        buildPresets()
        buildSegment()
        buildToneSwatches()
        buildAccentGrid()
        buildAdvancedColorRows()
    }

    // ── Editor chrome ──────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    private fun styleChrome() {
        val root = findViewById<View>(R.id.editor_root)
        root.setBackgroundColor(active.windowBg)
        ThemeManager.applyToRoot(root, active)
        window.statusBarColor = active.windowBg
        window.navigationBarColor = active.windowBg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = if (active.statusBarLightIcons)
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
        findViewById<EditText>(R.id.edit_theme_name).apply {
            setTextColor(active.primaryText)
            setHintTextColor(ColorUtil.withAlpha(active.secondaryText, 0x66))
        }
        findViewById<Button>(R.id.btn_save_theme).apply {
            background = roundRect(active.btnAccentBg, 12f)
            setTextColor(active.btnAccentText)
        }
        findViewById<Button>(R.id.btn_cancel_theme).setTextColor(active.secondaryText)
    }

    // ── 1-Tap Quick Presets ────────────────────────────────────────────────────

    private fun buildPresets() {
        val strip = findViewById<LinearLayout>(R.id.presets_strip)
        strip.removeAllViews()
        stylePresets.forEachIndexed { i, preset ->
            val tone = (if (preset.light) lightTones else darkTones)[preset.toneIndex]
            val selected = light == preset.light && seedBg == tone.bg && seedAccent == preset.accent

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(10f), dp(10f), dp(10f), dp(8f))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * d
                    setColor(active.surfaceBg)
                    setStroke(
                        dp(if (selected) 2f else 1f),
                        if (selected) preset.accent else active.btnGhostBorder,
                    )
                }
                layoutParams = LinearLayout.LayoutParams(dp(84f), LinearLayout.LayoutParams.WRAP_CONTENT).also {
                    if (i > 0) it.marginStart = dp(8f)
                }
            }

            // Miniature swatch card showing bg + surface + accent dot
            val mini = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * d
                    setColor(tone.bg)
                    setStroke(dp(0.8f), ColorUtil.withAlpha(tone.text, 0x26))
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40f))
            }
            val miniBar = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 6f * d
                    setColor(tone.surface)
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, dp(16f), Gravity.BOTTOM
                ).also { it.setMargins(dp(6f), 0, dp(6f), dp(6f)) }
            }
            val accentDot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(preset.accent)
                }
                layoutParams = FrameLayout.LayoutParams(dp(12f), dp(12f), Gravity.TOP or Gravity.END).also {
                    it.setMargins(0, dp(6f), dp(6f), 0)
                }
            }
            mini.addView(miniBar)
            mini.addView(accentDot)
            card.addView(mini)

            card.addView(TextView(this).apply {
                text = preset.name
                textSize = 11.5f
                maxLines = 1
                gravity = Gravity.CENTER
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) active.primaryText else active.secondaryText)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(6f) }
            })

            card.setOnClickListener {
                applyStylePreset(preset)
            }
            strip.addView(card)
        }
    }

    private fun applyStylePreset(preset: StylePreset) {
        light = preset.light
        val tone = (if (preset.light) lightTones else darkTones)[preset.toneIndex]
        seedBg = tone.bg
        seedSurface = tone.surface
        seedText = tone.text
        seedSecondary = tone.secondary
        seedAccent = preset.accent
        if (!userTypedName) {
            name = preset.name
            findViewById<EditText>(R.id.edit_theme_name).apply {
                suppressNameWatch = true
                setText(name)
                setSelection(text.length)
                suppressNameWatch = false
            }
        }
        rebuildControls()
        refreshPreview()
    }

    // ── Dark / Light Segment & Background Tones ────────────────────────────────

    private fun buildSegment() {
        val seg = findViewById<LinearLayout>(R.id.appearance_segment)
        seg.removeAllViews()
        seg.background = roundRect(ColorUtil.mix(active.surfaceBg, active.primaryText, 0.08f), 10f)
        seg.setPadding(dp(3f), dp(3f), dp(3f), dp(3f))

        fun half(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            if (selected) {
                background = roundRect(active.btnAccentBg, 8f)
                setTextColor(active.btnAccentText)
            } else {
                setTextColor(active.secondaryText)
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        seg.addView(half("Dark", !light) { if (light) switchMode(light = false) })
        seg.addView(half("Light", light) { if (!light) switchMode(light = true) })
    }

    private fun switchMode(light: Boolean) {
        this.light = light
        val tone = (if (light) lightTones else darkTones).first()
        seedBg = tone.bg
        seedSurface = tone.surface
        seedText = tone.text
        seedSecondary = tone.secondary
        rebuildControls()
        refreshPreview()
    }

    private fun buildToneSwatches() {
        val row = findViewById<LinearLayout>(R.id.tone_swatches_row)
        row.removeAllViews()
        val tones = if (light) lightTones else darkTones
        tones.forEach { tone ->
            val selected = seedBg == tone.bg && seedSurface == tone.surface
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val circle = TextView(this).apply {
                text = if (selected) "✓" else ""
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(ColorUtil.contrastText(tone.bg))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(tone.bg)
                    setStroke(
                        dp(if (selected) 2.5f else 1f),
                        if (selected) seedAccent else ColorUtil.withAlpha(active.primaryText, 0x33),
                    )
                }
                layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
            }
            val lbl = TextView(this).apply {
                text = tone.name
                textSize = 10.5f
                maxLines = 1
                gravity = Gravity.CENTER
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) active.primaryText else active.secondaryText)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(5f) }
            }
            col.addView(circle)
            col.addView(lbl)
            col.setOnClickListener {
                seedBg = tone.bg
                seedSurface = tone.surface
                seedText = tone.text
                seedSecondary = tone.secondary
                rebuildControls()
                refreshPreview()
            }
            row.addView(col)
        }
    }

    // ── Accent Swatches (2 rows of 5 + Custom button) ──────────────────────────

    private fun buildAccentGrid() {
        val grid = findViewById<LinearLayout>(R.id.accent_swatches_grid)
        grid.removeAllViews()
        val swatches = TvStore.ACCENT_SWATCHES
        val isPresetAccent = swatches.any { it.second == seedAccent }

        swatches.chunked(5).forEachIndexed { rowIdx, chunk ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { if (rowIdx > 0) it.topMargin = dp(12f) }
            }
            chunk.forEach { (label, color) ->
                val selected = seedAccent == color
                val cell = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
                    isClickable = true
                    isFocusable = true
                    contentDescription = label
                }
                val dot = TextView(this).apply {
                    text = if (selected) "✓" else ""
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setTextColor(ColorUtil.contrastText(color))
                    setTypeface(null, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                        if (selected) {
                            setStroke(dp(2.5f), active.primaryText)
                        }
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(38f), dp(38f), Gravity.CENTER)
                }
                cell.addView(dot)
                cell.setOnClickListener {
                    seedAccent = color
                    rebuildControls()
                    refreshPreview()
                }
                row.addView(cell)
            }
            grid.addView(row)
        }

        // Compact optional "Custom color…" pill for users who want an exact shade
        val customRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * d
                setColor(ColorUtil.mix(active.surfaceBg, active.primaryText, 0.06f))
                if (!isPresetAccent) setStroke(dp(1.5f), seedAccent)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = dp(14f) }
        }
        val previewDot = View(this).apply {
            background = swatchDrawable(seedAccent)
            layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
        }
        val customLabel = TextView(this).apply {
            text = if (!isPresetAccent) "Custom accent (${ColorUtil.toHex(seedAccent)})" else "Pick a custom accent color…"
            textSize = 13f
            setTextColor(if (!isPresetAccent) active.primaryText else active.secondaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                it.marginStart = dp(10f)
            }
        }
        customRow.addView(previewDot)
        customRow.addView(customLabel)
        customRow.setOnClickListener {
            showColorPicker("Custom Accent", seedAccent) { picked ->
                seedAccent = picked or 0xFF000000.toInt()
                rebuildControls()
                refreshPreview()
            }
        }
        grid.addView(customRow)
    }

    // ── Optional Advanced Fine-Tuning (collapsed by default) ───────────────────

    private data class ColorRow(val label: String, val get: () -> Int, val set: (Int) -> Unit)

    private fun buildAdvancedColorRows() {
        val group = findViewById<LinearLayout>(R.id.colors_group)
        group.removeAllViews()
        val rows = listOf(
            ColorRow("Background",     { seedBg },        { seedBg = it }),
            ColorRow("Surface",        { seedSurface },   { seedSurface = it }),
            ColorRow("Text",           { seedText },      { seedText = it }),
            ColorRow("Secondary Text", { seedSecondary }, { seedSecondary = it }),
            ColorRow("Accent",         { seedAccent },    { seedAccent = it }),
        )
        rows.forEach { row ->
            group.addView(View(this).apply {
                setBackgroundColor(active.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    .also { it.marginStart = dp(16f) }
            })
            group.addView(colorRowView(row))
        }
    }

    private fun colorRowView(row: ColorRow): View {
        val swatch = View(this).apply {
            background = swatchDrawable(row.get())
            layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
        }
        val hex = TextView(this).apply {
            text = ColorUtil.toHex(row.get())
            textSize = 13f
            setTextColor(active.secondaryText)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .also { it.marginEnd = dp(10f) }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setPadding(dp(16f), 0, dp(16f), 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f))
            addView(TextView(context).apply {
                text = row.label
                textSize = 14f
                setTextColor(active.primaryText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(hex)
            addView(swatch)
            setOnClickListener {
                showColorPicker(row.label, row.get()) { picked ->
                    row.set(picked or 0xFF000000.toInt())
                    rebuildControls()
                    refreshPreview()
                }
            }
        }
    }

    // ── Live Preview ───────────────────────────────────────────────────────────

    private fun currentTheme(): ThemeConfig = ThemeConfig.derived(
        id = editingId ?: "preview", name = name, light = light,
        bg = seedBg, surface = seedSurface, text = seedText,
        secondary = seedSecondary, accent = seedAccent,
    )

    private fun refreshPreview() {
        val t = currentTheme()
        val frame = findViewById<View>(R.id.preview_frame)
        frame.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * d
            setColor(t.windowBg)
            setStroke(dp(1f), active.btnGhostBorder)
        }
        frame.clipToOutline = true
        ThemeManager.applyToRoot(frame, t)

        // Subtle ambient glow in the preview matching the real remote
        val topAlpha = if (t.statusBarLightIcons) 0x24 else 0x36
        findViewById<View>(R.id.preview_glow).background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ColorUtil.withAlpha(t.btnAccentBg, topAlpha), Color.TRANSPARENT),
        )

        findViewById<TextView>(R.id.preview_chip_active).apply {
            background = roundRect(t.btnAccentBg, 12f)
            setTextColor(t.btnAccentText)
        }
        findViewById<TextView>(R.id.preview_chip_inactive).apply {
            background = roundRect(t.surfaceBg, 12f)
            setTextColor(t.secondaryText)
        }
        findViewById<TextView>(R.id.preview_ok).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtil.mix(t.dpadOkBg, t.btnAccentBg, 0.14f))
                setStroke(dp(1.5f), ColorUtil.withAlpha(t.btnAccentBg, 0xCC))
            }
            setTextColor(t.primaryText)
        }
        findViewById<Button>(R.id.preview_accent).apply {
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(ColorUtil.withAlpha(t.btnAccentText, 0x33)),
                roundRect(t.btnAccentBg, 10f), null,
            )
            setTextColor(t.btnAccentText)
            setOnClickListener { this@ThemeEditorActivity.findViewById<Switch>(R.id.preview_switch).toggle() }
        }
        wirePreviewPill(t)
        findViewById<ImageView>(R.id.preview_icon_power).setColorFilter(Color.WHITE)
        findViewById<ImageView>(R.id.preview_icon_home).setColorFilter(t.circleBtnIconTint)
        findViewById<Switch>(R.id.preview_switch).apply {
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(t.switchTrackOn, t.switchTrackOff),
            )
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(t.switchThumbOn, t.switchThumbOff),
            )
        }
    }

    private var previewLevel = 36
    private fun wirePreviewPill(t: ThemeConfig) {
        val pill = findViewById<View>(R.id.preview_pill)
        val fill = findViewById<View>(R.id.preview_pill_fill)
        val value = findViewById<TextView>(R.id.preview_pill_value)
        pill.clipToOutline = true
        fill.setBackgroundColor(ColorUtil.withAlpha(t.btnAccentBg, 0x44))
        fun render() {
            value.text = previewLevel.toString()
            fill.post {
                fill.layoutParams = fill.layoutParams.also { it.width = (pill.width * previewLevel / 100f).toInt() }
                fill.requestLayout()
            }
        }
        render()
        pill.setOnTouchListener { v, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    previewLevel = (e.x / v.width * 100).toInt().coerceIn(0, 100)
                    render(); true
                }
                android.view.MotionEvent.ACTION_UP -> { v.performClick(); true }
                else -> false
            }
        }
    }

    // ── Persistence ───────────────────────────────────────────────────────────

    private fun save() {
        val finalName = name.trim().ifEmpty { "My Theme" }
        val id = editingId ?: ThemeManager.newCustomId(this)
        val theme = ThemeConfig.derived(
            id = id, name = finalName, light = light,
            bg = seedBg, surface = seedSurface, text = seedText,
            secondary = seedSecondary, accent = seedAccent,
        )
        ThemeManager.saveCustom(this, theme)
        val assignDeviceId = intent.getStringExtra(EXTRA_ASSIGN_DEVICE_ID)
        if (!assignDeviceId.isNullOrBlank()) {
            val prefs = getSharedPreferences("webos", MODE_PRIVATE)
            val dev = TvStore.list(prefs).firstOrNull { it.id == assignDeviceId }
            TvStore.updateAppearance(prefs, assignDeviceId, dev?.accentColor, id)
        } else {
            ThemeManager.setActiveThemeId(this, id)
        }
        Toast.makeText(this, "\"$finalName\" saved", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete \"$name\"?")
            .setMessage("This custom theme will be removed.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                editingId?.let { ThemeManager.deleteCustom(this, it) }
                finish()
            }
            .show()
    }

    private fun roundRect(color: Int, radius: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius * d
        setColor(color)
    }

    private fun swatchDrawable(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(1f), ColorUtil.withAlpha(active.primaryText, 0x33))
    }

    private class SimpleWatcher(val onChange: (String) -> Unit) : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString() ?: "") }
    }
}
