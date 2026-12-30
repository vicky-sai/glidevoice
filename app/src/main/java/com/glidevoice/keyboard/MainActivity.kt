package com.glidevoice.keyboard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Clean 1-screen setup, live test sandbox, and minimal settings for GlideVoice.
 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_REQUEST_MIC = "request_mic"
        private const val REQ_MIC = 101
    }

    private lateinit var prefs: Prefs
    private lateinit var customDict: CustomDictionary
    private lateinit var step1Btn: Button
    private lateinit var step2Btn: Button
    private lateinit var step3Btn: Button
    private lateinit var status1: TextView
    private lateinit var status2: TextView
    private lateinit var status3: TextView
    private lateinit var heightBtn: Button
    private lateinit var langBtn: Button
    private lateinit var beamBtn: Button
    private lateinit var dictCountLabel: TextView
    private lateinit var dictChipsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        customDict = CustomDictionary(this)
        setContentView(buildUi())

        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC, false) == true) {
            requestMicIfNeeded()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC, false) == true) {
            requestMicIfNeeded()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        refreshCustomDictChips()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            refreshStatuses()
        }
    }

    private fun requestMicIfNeeded() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    private fun isImeEnabled(): Boolean {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == packageName }
    }

    private fun isImeSelected(): Boolean {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return current?.startsWith("$packageName/") == true
    }

    private fun refreshStatuses() {
        val enabled = isImeEnabled()
        val selected = isImeSelected()
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        applyStepState(status1, step1Btn, enabled, "Enabled ✓", "Enable")
        applyStepState(status2, step2Btn, selected, "Active ✓", "Select")
        applyStepState(status3, step3Btn, mic, "Granted ✓", "Allow Mic")
    }

    private fun applyStepState(label: TextView, btn: Button, done: Boolean, doneText: String, actionText: String) {
        label.text = if (done) doneText else "Required"
        label.setTextColor(getColor(if (done) R.color.accent else R.color.text_secondary))
        btn.text = if (done) "Done" else actionText
        btn.alpha = if (done) 0.55f else 1.0f
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg_surface))
            fitsSystemWindows = true
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(20f).toInt()
            setPadding(p, dp(24f).toInt(), p, dp(32f).toInt())
        }

        // Header
        col.addView(TextView(this).apply {
            text = "GlideVoice"
            textSize = 28f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(getColor(R.color.text_primary))
        })
        col.addView(TextView(this).apply {
            text = "Ultra-light keyboard with glide typing & offline Telegram TinyASR"
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(4f).toInt(), 0, dp(20f).toInt())
        })

        // Setup Card
        val setupCard = makeCard()
        setupCard.addView(makeSectionTitle("Setup"))

        val (r1, s1, b1) = makeStepRow("1. Enable keyboard", "Open Input Method settings") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        status1 = s1; step1Btn = b1
        setupCard.addView(r1)

        val (r2, s2, b2) = makeStepRow("2. Switch to GlideVoice", "Set as active keyboard") {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        status2 = s2; step2Btn = b2
        setupCard.addView(r2)

        val (r3, s3, b3) = makeStepRow("3. Microphone access", "For on-device TinyASR dictation") {
            requestMicIfNeeded()
        }
        status3 = s3; step3Btn = b3
        setupCard.addView(r3)
        col.addView(setupCard)

        // Live Sandbox Card
        val testCard = makeCard().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16f).toInt()
        }
        testCard.addView(makeSectionTitle("Try it right here"))
        val edit = EditText(this).apply {
            hint = "Tap here to type, glide, or tap the mic…"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bg_surface))
                cornerRadius = dp(10f)
            }
            val ep = dp(12f).toInt()
            setPadding(ep, ep, ep, ep)
        }
        testCard.addView(edit)
        col.addView(testCard)

        // Minimal Settings Card
        val settingsCard = makeCard().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16f).toInt()
        }
        settingsCard.addView(makeSectionTitle("Settings"))
        settingsCard.addView(makeToggleRow("Glide typing", prefs.glideEnabled) {
            prefs.glideEnabled = it
        })
        settingsCard.addView(makeToggleRow("Number row", prefs.numberRowEnabled) {
            prefs.numberRowEnabled = it
        })
        settingsCard.addView(makeToggleRow("Haptic feedback", prefs.hapticsEnabled) {
            prefs.hapticsEnabled = it
        })
        settingsCard.addView(makeToggleRow("Auto-capitalize first word", prefs.autoCapEnabled) {
            prefs.autoCapEnabled = it
        })
        settingsCard.addView(makeToggleRow("Spell check & auto-correct", prefs.spellCheckEnabled) {
            prefs.spellCheckEnabled = it
        })
        settingsCard.addView(makeToggleRow("Double-space for period", prefs.doubleSpacePeriod) {
            prefs.doubleSpacePeriod = it
        })

        heightBtn = makeCycleRow(settingsCard, "Keyboard height", heightLabel(prefs.heightScale)) {
            prefs.heightScale = when {
                prefs.heightScale < 0.95f -> 1.0f
                prefs.heightScale < 1.08f -> 1.14f
                else -> 0.90f
            }
            heightBtn.text = heightLabel(prefs.heightScale)
        }

        langBtn = makeCycleRow(settingsCard, "Voice language", langLabel(prefs.voiceLang)) {
            val langs = listOf("en", "es", "it", "pt")
            val next = langs[(langs.indexOf(prefs.voiceLang) + 1) % langs.size]
            prefs.voiceLang = next
            langBtn.text = langLabel(next)
        }

        beamBtn = makeCycleRow(settingsCard, "Voice accuracy", if (prefs.asrBeam >= 4) "Balanced (beam 4)" else "Fast (greedy)") {
            prefs.asrBeam = if (prefs.asrBeam >= 4) 1 else 4
            beamBtn.text = if (prefs.asrBeam >= 4) "Balanced (beam 4)" else "Fast (greedy)"
        }
        col.addView(settingsCard)

        // Custom Dictionary Card
        val dictCard = makeCard().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16f).toInt()
        }
        dictCard.addView(makeSectionTitle("Custom Dictionary"))
        dictCountLabel = TextView(this).apply {
            textSize = 12.5f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, 0, 0, dp(10f).toInt())
        }
        dictCard.addView(dictCountLabel)

        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12f).toInt())
        }
        val wordInput = EditText(this).apply {
            hint = "Add word (e.g. Manni, Anna)"
            isSingleLine = true
            textSize = 14.5f
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bg_surface))
                cornerRadius = dp(10f)
            }
            val hp = dp(12f).toInt()
            val vp = dp(9f).toInt()
            setPadding(hp, vp, hp, vp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f).toInt()
            }
        }
        val addBtn = Button(this).apply {
            text = "Add"
            isAllCaps = false
            textSize = 13.5f
            setTextColor(0xFF0B1117.toInt())
            background = GradientDrawable().apply {
                setColor(getColor(R.color.accent))
                cornerRadius = dp(10f)
            }
            setPadding(dp(16f).toInt(), dp(9f).toInt(), dp(16f).toInt(), dp(9f).toInt())
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val raw = wordInput.text?.toString().orEmpty()
                if (raw.isNotBlank()) {
                    customDict.add(raw, prefs)
                    wordInput.text?.clear()
                    refreshCustomDictChips()
                }
            }
        }
        addRow.addView(wordInput)
        addRow.addView(addBtn)
        dictCard.addView(addRow)

        dictChipsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        dictCard.addView(dictChipsContainer)
        col.addView(dictCard)

        refreshCustomDictChips()

        // Footer
        col.addView(TextView(this).apply {
            text = "v1.3.0 • 100% Offline • No Internet Permission • TinyASR"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(22f).toInt(), 0, 0)
        })

        scroll.addView(col)
        return scroll
    }

    private fun refreshCustomDictChips() {
        if (!::dictChipsContainer.isInitialized || !::dictCountLabel.isInitialized) return
        val words = customDict.load()
        dictChipsContainer.removeAllViews()
        if (words.isEmpty()) {
            dictCountLabel.text = "Add names or local words so auto-correct leaves them alone (you can also tap them in the suggestion bar to save)."
            return
        }
        dictCountLabel.text = "${words.size} saved ${if (words.size == 1) "word" else "words"} — never auto-corrected & ready for glide typing"

        // Simple wrapping rows of chips (3 chips per row max, zero extra dependencies)
        var row: LinearLayout? = null
        var rowChars = 0
        for (word in words) {
            if (row == null || rowChars + word.length > 26) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(8f).toInt()
                    }
                }
                dictChipsContainer.addView(row)
                rowChars = 0
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(getColor(R.color.accent_soft))
                    cornerRadius = dp(18f)
                }
                setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(10f).toInt(), dp(6f).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(8f).toInt()
                }
                addView(TextView(this@MainActivity).apply {
                    text = word
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(getColor(R.color.text_primary))
                })
                addView(TextView(this@MainActivity).apply {
                    text = "  ×"
                    textSize = 14f
                    setTextColor(getColor(R.color.text_secondary))
                })
                setOnClickListener {
                    customDict.remove(word, prefs)
                    refreshCustomDictChips()
                }
            }
            row.addView(chip)
            rowChars += word.length + 5
        }
    }

    private fun heightLabel(scale: Float): String = when {
        scale < 0.95f -> "Compact"
        scale > 1.08f -> "Tall"
        else -> "Normal"
    }

    private fun langLabel(code: String): String = when (code) {
        "es" -> "Spanish"
        "it" -> "Italian"
        "pt" -> "Portuguese"
        else -> "English"
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(getColor(R.color.card_bg))
            cornerRadius = dp(16f)
        }
        val p = dp(16f).toInt()
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun makeSectionTitle(title: String): TextView = TextView(this).apply {
        text = title.uppercase()
        textSize = 12f
        letterSpacing = 0.08f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.accent))
        setPadding(0, 0, 0, dp(10f).toInt())
    }

    private fun makeStepRow(
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Triple<LinearLayout, TextView, Button> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.text_primary))
        })
        val status = TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(getColor(R.color.text_secondary))
        }
        textCol.addView(status)

        val btn = Button(this).apply {
            text = "Open"
            isAllCaps = false
            textSize = 13.5f
            setTextColor(0xFF0B1117.toInt())
            background = GradientDrawable().apply {
                setColor(getColor(R.color.accent))
                cornerRadius = dp(10f)
            }
            val hp = dp(14f).toInt()
            val vp = dp(6f).toInt()
            setPadding(hp, vp, hp, vp)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { onClick() }
        }
        row.addView(textCol)
        row.addView(btn)
        return Triple(row, status, btn)
    }

    private fun makeToggleRow(title: String, initial: Boolean, onToggle: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7f).toInt(), 0, dp(7f).toInt())
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(getColor(R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = Switch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        }
        row.addView(sw)
        return row
    }

    private fun makeCycleRow(parent: LinearLayout, title: String, value: String, onClick: () -> Unit): Button {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7f).toInt(), 0, dp(7f).toInt())
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(getColor(R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val btn = Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 13f
            setTextColor(getColor(R.color.accent))
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bg_surface))
                cornerRadius = dp(8f)
            }
            setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { onClick() }
        }
        row.addView(btn)
        parent.addView(row)
        return btn
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
