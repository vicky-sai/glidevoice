package com.glidevoice.keyboard

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * Lightweight Android InputMethodService pairing:
 * 1. Fast Canvas tap + glide typing (25k English frequency dictionary + Gboard-style spatial/kinematic model)
 * 2. Offline Telegram TinyASR live voice dictation (English & Tamil, zero network permission)
 */
class GlideVoiceIME : InputMethodService(), KeyboardView.Listener {

    private lateinit var prefs: Prefs
    private lateinit var glideDecoder: GlideDecoder
    private lateinit var customDict: CustomDictionary
    private lateinit var predictor: NextWordPredictor
    private lateinit var asrEngine: TinyAsrEngine
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val touchOffsetsFile: File
        get() = File(filesDir, "touch_offsets.txt")
    @Volatile
    private var loadedCustomDictVersion = -1

    private lateinit var keyboardContainer: FrameLayout
    private lateinit var keyboardView: KeyboardView
    private var emojiPickerView: EmojiPickerView? = null
    private lateinit var normalBar: LinearLayout
    private lateinit var chipsContainer: LinearLayout
    private lateinit var startActionsBar: LinearLayout
    private lateinit var stripClipboardBtn: ImageView
    private lateinit var voiceBar: LinearLayout
    private lateinit var suggestionViews: Array<TextView>
    private lateinit var micButton: ImageView
    private lateinit var voiceStopButton: ImageView
    private lateinit var voiceStatusText: TextView
    private lateinit var waveformView: WaveformView

    private var lastSpaceTime = 0L
    private var lastGlidedText: String? = null
    private var lastGlidedLength = 0
    private var lastAutoCorrectedOrig: String? = null
    private var lastAutoCorrectedInserted: String? = null
    private var lastUnknownWordInStrip: String? = null
    private val currentWordTapX = ArrayList<Float>(24)
    private val currentWordTapY = ArrayList<Float>(24)
    private var isVoiceActive = false
    private var voiceCommittedLen = 0
    private var voiceAddedLeadingSpace = false
    private var currentVoicePartial = ""
    private var isPasswordField = false
    private var isEmailOrUriField = false
    private var pulseAnimator: ValueAnimator? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        glideDecoder = GlideDecoder()
        customDict = CustomDictionary(this)
        predictor = NextWordPredictor(this)
        asrEngine = TinyAsrEngine(this)

        // Load tiny 25k English dictionary, custom words, learned bigrams, and personal touch offsets
        decodeExecutor.execute {
            val savedWords = customDict.load()
            loadedCustomDictVersion = prefs.customDictVersion
            predictor.load()
            glideDecoder.loadTouchOffsets(touchOffsetsFile)
            glideDecoder.setCustomWords(savedWords)
            glideDecoder.loadFromAssets(this)
        }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.kb_bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Slim 46dp top strip (switches cleanly between suggestions and live TinyASR waveform)
        val stripContainer = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.strip_bg))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46f).toInt()
            )
        }

        // Normal suggestion bar (Gboard-style: subtle Settings gear | 3 suggestions | Mic)
        normalBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f).toInt(), 0, dp(8f).toInt(), 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val settingsButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt())
            setColorFilter(getColor(R.color.text_secondary))
            contentDescription = "Settings"
            layoutParams = LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply {
                marginEnd = dp(2f).toInt()
            }
            setOnClickListener {
                startActivity(Intent(this@GlideVoiceIME, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
        }
        normalBar.addView(settingsButton)

        chipsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        suggestionViews = Array(3) { idx ->
            TextView(this).apply {
                textSize = 14.5f
                setTextColor(getColor(R.color.text_primary))
                typeface = Typeface.create("sans-serif", if (idx == 0) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    val chosen = text?.toString().orEmpty()
                    if (chosen.isNotEmpty()) {
                        onSuggestionPicked(chosen)
                    }
                }
            }
        }
        suggestionViews.forEach { chipsContainer.addView(it) }
        normalBar.addView(chipsContainer)

        // Start-of-typing quick strip: Emoji + Clipboard (hidden as soon as typing/predictions start)
        startActionsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val stripEmojiBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_emoji)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt())
            setColorFilter(getColor(R.color.text_secondary))
            contentDescription = "Emojis"
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bg_surface))
                cornerRadius = dp(17f)
            }
            layoutParams = LinearLayout.LayoutParams(dp(42f).toInt(), dp(34f).toInt()).apply {
                marginEnd = dp(14f).toInt()
            }
            setOnClickListener { onEmojiClicked() }
        }

        stripClipboardBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_clipboard)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt())
            setColorFilter(getColor(R.color.text_secondary))
            contentDescription = "Paste from clipboard"
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bg_surface))
                cornerRadius = dp(17f)
            }
            layoutParams = LinearLayout.LayoutParams(dp(42f).toInt(), dp(34f).toInt())
            setOnClickListener { pasteFromClipboard() }
        }

        startActionsBar.addView(stripEmojiBtn)
        startActionsBar.addView(stripClipboardBtn)
        normalBar.addView(startActionsBar)

        micButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(getColor(R.color.accent))
            }
            setColorFilter(0xFF0B1117.toInt())
            contentDescription = "Voice typing"
            layoutParams = LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply {
                marginStart = dp(6f).toInt()
            }
            setOnClickListener { startVoiceInput() }
        }
        normalBar.addView(micButton)

        // Voice dictation bar
        voiceBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(10f).toInt(), 0, dp(8f).toInt(), 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        waveformView = WaveformView(this, getColor(R.color.accent)).apply {
            layoutParams = LinearLayout.LayoutParams(dp(58f).toInt(), dp(26f).toInt()).apply {
                marginEnd = dp(8f).toInt()
            }
        }
        voiceBar.addView(waveformView)

        voiceStatusText = TextView(this).apply {
            text = "Listening…"
            textSize = 14f
            setTextColor(getColor(R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        voiceBar.addView(voiceStatusText)

        voiceStopButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_stop)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(getColor(R.color.mic_active))
            }
            contentDescription = "Stop voice typing"
            layoutParams = LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()).apply {
                marginStart = dp(8f).toInt()
            }
            setOnClickListener { stopVoiceInput() }
        }
        voiceBar.addView(voiceStopButton)

        stripContainer.addView(normalBar)
        stripContainer.addView(voiceBar)

        val divider = View(this).apply {
            setBackgroundColor(getColor(R.color.divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(0.75f).toInt())
            )
        }

        keyboardView = KeyboardView(this).apply {
            listener = this@GlideVoiceIME
            glideEnabled = prefs.glideEnabled
            hapticsEnabled = prefs.hapticsEnabled
            numberRowEnabled = prefs.numberRowEnabled
            spaceLabel = voiceLangDisplayName(prefs.voiceLang)
            heightScale = prefs.heightScale
        }

        val navSpacer = View(this).apply {
            setBackgroundColor(getColor(R.color.kb_bg))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0
            )
        }
        this.navSpacerView = navSpacer

        keyboardContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        keyboardContainer.addView(keyboardView)

        root.addView(stripContainer)
        root.addView(divider)
        root.addView(keyboardContainer)
        root.addView(navSpacer)

        // Full-height transparent overlay drawn ABOVE the suggestions bar so top-row key previews
        // and long-press accent/digit popups never clip behind the suggestions strip.
        val popupOverlay = object : View(this) {
            override fun onDraw(canvas: Canvas) {
                if (::keyboardView.isInitialized && ::keyboardContainer.isInitialized) {
                    keyboardView.drawPopupsOnOverlay(canvas, keyboardContainer.top.toFloat())
                }
            }
        }.apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        keyboardView.popupOverlay = popupOverlay

        // Wrap strictly to root's exact measured height (never let a match_parent overlay inflate the IME to full screen!)
        val rootFrame = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                root.measure(widthMeasureSpec, heightMeasureSpec)
                val w = root.measuredWidth
                val h = root.measuredHeight
                popupOverlay.measure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
                )
                setMeasuredDimension(w, h)
            }
        }.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            )
            addView(
                popupOverlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            )
        }

        // Guarantee clearance above both 3-button navigation bars and gesture pills (Android 15–17 + OEM skins)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rootFrame.setOnApplyWindowInsetsListener { v, insets ->
                val nav = insets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.navigationBars()
                ).bottom
                val tap = insets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.tappableElement()
                ).bottom
                val bottom = maxOf(nav, tap)
                if (bottom > 0) {
                    setNavSpacerHeight(bottom)
                } else {
                    v.post { applyFallbackNavClearance(v) }
                }
                insets
            }
            rootFrame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.requestApplyInsets()
                    v.post { applyFallbackNavClearance(v) }
                }
                override fun onViewDetachedFromWindow(v: View) {}
            })
        }

        this.imeRootView = rootFrame
        updateDefaultHint()
        return rootFrame
    }

    private var imeRootView: View? = null
    private var navSpacerView: View? = null

    private fun setNavSpacerHeight(px: Int) {
        val spacer = navSpacerView ?: return
        val lp = spacer.layoutParams ?: return
        if (lp.height != px) {
            lp.height = px
            spacer.layoutParams = lp
        }
    }

    private fun applyFallbackNavClearance(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val spacer = navSpacerView ?: return
        val wi = root.rootWindowInsets
        if (wi != null) {
            val nav = wi.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars()).bottom
            val tap = wi.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.tappableElement()).bottom
            val exact = maxOf(nav, tap)
            if (exact > 0) {
                setNavSpacerHeight(exact)
                return
            }
        }
        // Fallback only if OEM skin reported 0 inset while IME still covers the bottom screen edge
        if (spacer.height > 0 || root.height == 0) return
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val wm = getSystemService(android.view.WindowManager::class.java) ?: return
        val screenH = wm.currentWindowMetrics.bounds.height()
        if (loc[1] + root.height >= screenH - dp(2f).toInt()) {
            val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) {
                val h = resources.getDimensionPixelSize(resId)
                if (h > 0) setNavSpacerHeight(h)
            }
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        styleNavBar()
        imeRootView?.let { r ->
            r.requestApplyInsets()
            r.post { applyFallbackNavClearance(r) }
        }
    }

    private fun styleNavBar() {
        val w = window?.window ?: return
        val bg = getColor(R.color.kb_bg)
        @Suppress("DEPRECATION")
        w.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            w.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val isLightBg = (android.graphics.Color.luminance(bg) > 0.5f)
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            w.insetsController?.setSystemBarsAppearance(if (isLightBg) mask else 0, mask)
        }
    }

    private fun voiceLangDisplayName(code: String): String =
        if (code == "ta") "தமிழ்" else "English"

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!::keyboardView.isInitialized) return

        keyboardView.glideEnabled = prefs.glideEnabled
        keyboardView.hapticsEnabled = prefs.hapticsEnabled
        keyboardView.numberRowEnabled = prefs.numberRowEnabled
        keyboardView.spaceLabel = voiceLangDisplayName(prefs.voiceLang)
        keyboardView.heightScale = prefs.heightScale

        val inputType = info?.inputType ?: 0
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        isPasswordField = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        isEmailOrUriField = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_URI

        // Always open in Alphabets mode regardless of the state left previously
        closeEmojiPicker(switchToAlpha = true)
        keyboardView.actionLabel = resolveActionLabel(info)
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null
        lastUnknownWordInStrip = null
        clearTapBuffer()
        syncCustomDictionaryIfChanged()
        styleNavBar()
        imeRootView?.let { r ->
            r.requestApplyInsets()
            r.post { applyFallbackNavClearance(r) }
        }
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onWindowHidden() {
        closeEmojiPicker(switchToAlpha = true)
        super.onWindowHidden()
    }

    private fun syncCustomDictionaryIfChanged() {
        val currentVersion = prefs.customDictVersion
        if (currentVersion != loadedCustomDictVersion) {
            decodeExecutor.execute {
                val words = customDict.load()
                loadedCustomDictVersion = prefs.customDictVersion
                glideDecoder.setCustomWords(words)
            }
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!::keyboardView.isInitialized || isVoiceActive) return
        // Ensures auto-cap triggers reliably when a message is sent/cleared (cursor jumps to 0)
        // or when user moves the cursor to the start of a sentence.
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (isVoiceActive) {
            stopVoiceInput()
        }
        // Reset mode so the next reopen is guaranteed to start on Alphabets
        closeEmojiPicker(switchToAlpha = true)
        decodeExecutor.execute {
            predictor.saveIfDirty()
            glideDecoder.saveTouchOffsetsIfDirty(touchOffsetsFile)
        }
        super.onFinishInputView(finishingInput)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && !asrEngine.isRecording) {
            // Keep memory tiny while keyboard is idle in background
            asrEngine.unload()
        }
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        predictor.saveIfDirty()
        glideDecoder.saveTouchOffsetsIfDirty(touchOffsetsFile)
        asrEngine.shutdown()
        decodeExecutor.shutdown()
        super.onDestroy()
    }

    private fun resolveActionLabel(info: EditorInfo?): String {
        val opts = info?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "↵"
        return when (action) {
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "↵"
        }
    }

    // ---- KeyboardView.Listener ----

    private fun clearTapBuffer() {
        currentWordTapX.clear()
        currentWordTapY.clear()
    }

    private fun popLastTap() {
        if (currentWordTapX.isNotEmpty()) currentWordTapX.removeAt(currentWordTapX.lastIndex)
        if (currentWordTapY.isNotEmpty()) currentWordTapY.removeAt(currentWordTapY.lastIndex)
    }

    override fun onAlphaTap(ch: String, normX: Float, normY: Float) {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null

        val before = ic.getTextBeforeCursor(8, 0)?.toString().orEmpty()
        var out = ch
        if (out.length == 1 && out[0] in 'a'..'z' && shouldAutoCap(before)) {
            out = out.uppercase()
        }
        if (currentWordTapX.size < 24) {
            currentWordTapX.add(normX)
            currentWordTapY.add(normY)
        }
        ic.commitText(out, 1)
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onKeyChar(ch: String) {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null

        val before = ic.getTextBeforeCursor(8, 0)?.toString().orEmpty()
        var out = ch
        // Smart spacing cleanup + optional auto-correct on sentence punctuation
        if (out.length == 1 && out[0] in charArrayOf('.', ',', '!', '?', ';', ':')) {
            if (before.endsWith(" ")) {
                ic.deleteSurroundingText(1, 0)
            } else {
                maybeAutoCorrectBeforeDelimiter(ic, out)
            }
            clearTapBuffer()
        } else if (out.length == 1 && out[0] in 'a'..'z' && shouldAutoCap(before)) {
            out = out.uppercase()
            clearTapBuffer()
        } else {
            clearTapBuffer()
        }
        ic.commitText(out, 1)
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onBackspace() {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            clearTapBuffer()
        } else if (lastAutoCorrectedInserted != null && lastAutoCorrectedOrig != null) {
            val ins = lastAutoCorrectedInserted!!
            val orig = lastAutoCorrectedOrig!!
            val before = ic.getTextBeforeCursor(ins.length, 0)?.toString()
            if (before == ins) {
                // Classic Gboard undo: single Backspace reverts auto-correct AND learns the word in Custom Dictionary!
                ic.deleteSurroundingText(ins.length, 0)
                ic.commitText(orig, 1)
                if (!isPasswordField && !isEmailOrUriField) {
                    decodeExecutor.execute {
                        val added = customDict.add(orig, prefs)
                        if (added.isNotEmpty()) {
                            loadedCustomDictVersion = prefs.customDictVersion
                            glideDecoder.setCustomWords(customDict.getAll())
                        }
                    }
                }
                lastAutoCorrectedOrig = null
                lastAutoCorrectedInserted = null
                clearTapBuffer()
                updateAutoShift()
                updateSuggestionsForCursor()
                return
            } else {
                deleteOneCodePoint(ic)
                popLastTap()
            }
        } else if (lastGlidedLength > 0 && lastGlidedText != null) {
            // Classic pro touch: single Backspace removes entire just-glided word cleanly
            val before = ic.getTextBeforeCursor(lastGlidedLength, 0)?.toString()
            if (before == lastGlidedText) {
                ic.deleteSurroundingText(lastGlidedLength, 0)
            } else {
                deleteOneCodePoint(ic)
            }
            clearTapBuffer()
        } else {
            deleteOneCodePoint(ic)
            popLastTap()
        }
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    private fun deleteOneCodePoint(ic: android.view.inputmethod.InputConnection) {
        val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (before.isEmpty()) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            return
        }
        val cp = before.codePointBefore(before.length)
        val count = Character.charCount(cp)
        ic.deleteSurroundingText(count, 0)
    }

    override fun onDeleteWord() {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null
        clearTapBuffer()
        val before = ic.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        var i = before.length
        while (i > 0 && before[i - 1].isWhitespace()) i--
        while (i > 0 && !before[i - 1].isWhitespace()) i--
        val del = before.length - i
        if (del > 0) ic.deleteSurroundingText(del, 0)
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onSpace() {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        lastGlidedText = null
        lastGlidedLength = 0
        val now = System.currentTimeMillis()
        if (prefs.doubleSpacePeriod && now - lastSpaceTime < 360L) {
            val before = ic.getTextBeforeCursor(3, 0)?.toString().orEmpty()
            if (before.length >= 2 && before.endsWith(" ") && before[before.length - 2].isLetterOrDigit()) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceTime = 0L
                lastAutoCorrectedOrig = null
                lastAutoCorrectedInserted = null
                clearTapBuffer()
                updateAutoShift()
                updateSuggestionsForCursor()
                return
            }
        }
        val typedWord = getCurrentWordPrefix()
        val tapXSnap = if (currentWordTapX.size == typedWord.length) currentWordTapX.toFloatArray() else null
        val tapYSnap = if (currentWordTapY.size == typedWord.length) currentWordTapY.toFloatArray() else null
        val correctedWord = maybeAutoCorrectBeforeDelimiter(ic, " ")
        val finalWord = correctedWord ?: typedWord
        if (!isPasswordField && !isEmailOrUriField && finalWord.isNotEmpty()) {
            val prev = getPreviousCompletedWord(ic, skipTrailingWordLen = finalWord.length)
            decodeExecutor.execute {
                predictor.learn(prev, finalWord)
                // Adapt personalized Gaussian touch offsets only on clean, confirmed taps
                if (correctedWord == null && tapXSnap != null && tapYSnap != null &&
                    glideDecoder.isKnownWord(finalWord)
                ) {
                    for (k in finalWord.indices) {
                        glideDecoder.recordConfirmedTap(finalWord[k], tapXSnap[k], tapYSnap[k])
                    }
                }
            }
        }
        clearTapBuffer()
        ic.commitText(" ", 1)
        if (correctedWord == null) {
            lastAutoCorrectedOrig = null
            lastAutoCorrectedInserted = null
        }
        lastSpaceTime = now
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    private fun maybeAutoCorrectBeforeDelimiter(
        ic: android.view.inputmethod.InputConnection,
        delimiter: String
    ): String? {
        if (!prefs.spellCheckEnabled || isPasswordField || isEmailOrUriField || !glideDecoder.isLoaded) {
            return null
        }
        val word = getCurrentWordPrefix()
        if (word.length < 2) return null
        val beforeWord = ic.getTextBeforeCursor(word.length + 6, 0)?.toString().orEmpty().dropLast(word.length)
        val isSentenceStart = beforeWord.trimEnd().let {
            it.isEmpty() || it.endsWith(".") || it.endsWith("!") || it.endsWith("?") || beforeWord.endsWith("\n")
        }
        val prevWord = if (!isSentenceStart) getPreviousCompletedWord(ic, skipTrailingWordLen = word.length) else null
        val tapX = if (currentWordTapX.size == word.length) currentWordTapX.toFloatArray() else null
        val tapY = if (currentWordTapY.size == word.length) currentWordTapY.toFloatArray() else null
        val fixed = glideDecoder.autoCorrect(
            word = word,
            isStartOfSentence = isSentenceStart,
            tapX = tapX,
            tapY = tapY,
            contextScorer = if (prevWord != null) { cand -> predictor.contextBonus(prevWord, cand) } else null
        ) ?: return null
        if (fixed == word) return null
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(fixed, 1)
        lastAutoCorrectedOrig = word
        lastAutoCorrectedInserted = "$fixed$delimiter"
        return fixed
    }

    override fun onEnter() {
        if (isVoiceActive) stopVoiceInput()
        val ic = currentInputConnection ?: return
        lastGlidedText = null
        lastGlidedLength = 0
        clearTapBuffer()
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
        updateAutoShift()
        updateDefaultHint()
    }

    override fun onMoveCursor(delta: Int) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(200, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(200, 0)?.toString().orEmpty()
        val key = if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        if ((delta < 0 && before.isNotEmpty()) || (delta > 0 && after.isNotEmpty())) {
            clearTapBuffer()
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        }
    }

    override fun onGlideStart() {
        if (isVoiceActive) stopVoiceInput()
        clearTapBuffer()
    }

    override fun onGlideFinished(points: FloatArray, times: LongArray, width: Float, height: Float) {
        if (isVoiceActive || isPasswordField) return
        val prevWord = currentInputConnection?.let { getPreviousCompletedWord(it, skipTrailingWordLen = 0) }
        decodeExecutor.execute {
            if (!glideDecoder.isLoaded) glideDecoder.loadFromAssets(this)
            val candidates = glideDecoder.decodeGlide(
                rawPoints = points,
                width = width,
                height = height,
                limit = 3,
                rawTimes = times,
                contextScorer = if (prevWord != null) { cand -> predictor.contextBonus(prevWord, cand) } else null
            )
            if (candidates.isEmpty()) return@execute

            keyboardView.post {
                val ic = currentInputConnection ?: return@post
                val before = ic.getTextBeforeCursor(4, 0)?.toString().orEmpty()
                val shouldCap = keyboardView.shiftState != KeyboardView.ShiftState.OFF || shouldAutoCap(before)
                val formatted = candidates.mapIndexed { idx, w ->
                    when {
                        w == "i" -> "I"
                        idx == 0 && shouldCap -> w.replaceFirstChar { it.uppercaseChar() }
                        shouldCap -> w.replaceFirstChar { it.uppercaseChar() }
                        else -> w
                    }
                }
                val top = formatted[0]
                val leading = if (before.isNotEmpty() && !before.last().isWhitespace() &&
                    before.last() !in charArrayOf('(', '[', '{', '"', '\'')
                ) " " else ""

                val inserted = "$leading$top "
                ic.commitText(inserted, 1)
                lastGlidedText = inserted
                lastGlidedLength = inserted.length
                if (keyboardView.shiftState == KeyboardView.ShiftState.ON) {
                    keyboardView.shiftState = KeyboardView.ShiftState.OFF
                }
                showSuggestions(formatted)
                updateAutoShift()
            }
        }
    }

    override fun onShiftChanged(state: KeyboardView.ShiftState) {
        // Handled visually inside KeyboardView
    }

    override fun onSwitchVoiceLang() {
        val next = if (prefs.voiceLang == "ta") "en" else "ta"
        prefs.voiceLang = next
        keyboardView.spaceLabel = voiceLangDisplayName(next)
    }

    override fun onEmojiClicked() {
        if (isVoiceActive) stopVoiceInput()
        if (emojiPickerView?.visibility == View.VISIBLE) {
            closeEmojiPicker(switchToAlpha = true)
            return
        }
        val targetH = keyboardView.height.takeIf { it > 0 } ?: dp(248f).toInt()
        var picker = emojiPickerView
        if (picker == null) {
            picker = EmojiPickerView(this, object : EmojiPickerView.Listener {
                override fun onEmojiSelected(emoji: String) {
                    val ic = currentInputConnection ?: return
                    ic.commitText(emoji, 1)
                    lastGlidedText = null
                    lastGlidedLength = 0
                    lastAutoCorrectedOrig = null
                    lastAutoCorrectedInserted = null
                    clearTapBuffer()
                }

                override fun onBackspace() {
                    this@GlideVoiceIME.onBackspace()
                }

                override fun onClose() {
                    closeEmojiPicker(switchToAlpha = true)
                }
            })
            emojiPickerView = picker
            keyboardContainer.addView(
                picker,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetH)
            )
        } else {
            picker.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetH)
        }
        keyboardView.visibility = View.INVISIBLE
        picker.visibility = View.VISIBLE
    }

    private fun closeEmojiPicker(switchToAlpha: Boolean) {
        emojiPickerView?.visibility = View.GONE
        if (::keyboardView.isInitialized) {
            keyboardView.visibility = View.VISIBLE
            if (switchToAlpha) keyboardView.switchToAlpha()
        }
    }

    private fun clipboardHasText(): Boolean {
        val cm = getSystemService(ClipboardManager::class.java) ?: return false
        if (!cm.hasPrimaryClip()) return false
        // Checking primaryClipDescription avoids Android 12+ "pasted from clipboard" system toast
        val desc = cm.primaryClipDescription ?: return false
        return desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
    }

    private fun pasteFromClipboard() {
        if (isVoiceActive) stopVoiceInput()
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount <= 0) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        lastGlidedText = null
        lastGlidedLength = 0
        lastAutoCorrectedOrig = null
        lastAutoCorrectedInserted = null
        clearTapBuffer()
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    override fun onAlphaLayoutReady(centers: Map<Char, PointF>, width: Float, height: Float) {
        decodeExecutor.execute {
            glideDecoder.updateKeyLayout(centers, width, height)
        }
    }

    // ---- Suggestions ----

    private fun onSuggestionPicked(chosen: String) {
        val ic = currentInputConnection ?: return
        if (lastGlidedLength > 0 && lastGlidedText != null) {
            val before = ic.getTextBeforeCursor(lastGlidedLength, 0)?.toString()
            if (before != null && before == lastGlidedText) {
                val leading = if (before.startsWith(" ")) " " else ""
                val replacement = "$leading$chosen "
                ic.deleteSurroundingText(lastGlidedLength, 0)
                ic.commitText(replacement, 1)
                lastGlidedText = replacement
                lastGlidedLength = replacement.length
                updateAutoShift()
                return
            }
        }
        // Prefix replacement OR next-word insertion
        val prefix = getCurrentWordPrefix()
        val prevWord = if (prefix.isNotEmpty()) {
            getPreviousCompletedWord(ic, skipTrailingWordLen = prefix.length)
        } else {
            getPreviousCompletedWord(ic, skipTrailingWordLen = 0)
        }
        val tapXSnap = if (currentWordTapX.size == prefix.length) currentWordTapX.toFloatArray() else null
        val tapYSnap = if (currentWordTapY.size == prefix.length) currentWordTapY.toFloatArray() else null
        val committedWord: String
        if (prefix.isNotEmpty()) {
            // If user tapped their exact unknown word (e.g. "Manni"), save it to Custom Dictionary!
            val tappedExactUnknown = lastUnknownWordInStrip != null && chosen == lastUnknownWordInStrip
            ic.deleteSurroundingText(prefix.length, 0)
            committedWord = if (tappedExactUnknown) {
                chosen
            } else if (prefix[0].isUpperCase()) {
                chosen.replaceFirstChar { it.uppercaseChar() }
            } else {
                chosen
            }
            ic.commitText("$committedWord ", 1)
            if (tappedExactUnknown && !isPasswordField && !isEmailOrUriField) {
                decodeExecutor.execute {
                    val added = customDict.add(committedWord, prefs)
                    if (added.isNotEmpty()) {
                        loadedCustomDictVersion = prefs.customDictVersion
                        glideDecoder.setCustomWords(customDict.getAll())
                    }
                }
            } else if (!isPasswordField && !isEmailOrUriField &&
                tapXSnap != null && tapYSnap != null && committedWord.length == tapXSnap.size
            ) {
                // Learn user's real thumb skew from corrected/picked words of matching length
                decodeExecutor.execute {
                    for (k in committedWord.indices) {
                        glideDecoder.recordConfirmedTap(committedWord[k], tapXSnap[k], tapYSnap[k])
                    }
                }
            }
        } else {
            committedWord = chosen
            ic.commitText("$committedWord ", 1)
        }

        if (!isPasswordField && !isEmailOrUriField && committedWord.isNotEmpty()) {
            decodeExecutor.execute {
                predictor.learn(prevWord, committedWord)
            }
        }

        clearTapBuffer()
        lastGlidedText = null
        lastGlidedLength = 0
        lastUnknownWordInStrip = null
        updateAutoShift()
        updateSuggestionsForCursor()
    }

    private fun getCurrentWordPrefix(): String {
        val ic = currentInputConnection ?: return ""
        val before = ic.getTextBeforeCursor(28, 0)?.toString().orEmpty()
        var i = before.length
        while (i > 0 && before[i - 1].isLetter()) i--
        return before.substring(i)
    }

    private fun getPreviousCompletedWord(
        ic: android.view.inputmethod.InputConnection,
        skipTrailingWordLen: Int
    ): String? {
        val raw = ic.getTextBeforeCursor(skipTrailingWordLen + 48, 0)?.toString().orEmpty()
        if (raw.length <= skipTrailingWordLen) return null
        val before = raw.dropLast(skipTrailingWordLen)
        var end = before.length
        while (end > 0 && before[end - 1].isWhitespace()) end--
        if (end == 0) return null
        // Stop at sentence boundary (no cross-sentence prediction)
        if (before[end - 1] in charArrayOf('.', '!', '?', '\n')) return null
        var start = end
        while (start > 0 && (before[start - 1].isLetter() || before[start - 1] == '\'')) start--
        return if (start < end) before.substring(start, end) else null
    }

    private fun updateSuggestionsForCursor() {
        if (isPasswordField || isVoiceActive) {
            clearSuggestions()
            return
        }
        if (lastGlidedText != null) return
        val ic = currentInputConnection ?: return
        val prefix = getCurrentWordPrefix()
        if (prefix.isEmpty()) {
            clearTapBuffer()
            lastUnknownWordInStrip = null
            val prevWord = getPreviousCompletedWord(ic, skipTrailingWordLen = 0)
            if (prevWord != null) {
                decodeExecutor.execute {
                    val preds = predictor.predictNext(prevWord, 3)
                    keyboardView.post {
                        if (getCurrentWordPrefix().isEmpty() && lastGlidedText == null && !isVoiceActive) {
                            if (preds.isEmpty()) updateDefaultHint() else showSuggestions(preds, highlightFirst = true)
                        }
                    }
                }
            } else {
                updateDefaultHint()
            }
            return
        }
        val prevWord = getPreviousCompletedWord(ic, skipTrailingWordLen = prefix.length)
        val tapX = if (currentWordTapX.size == prefix.length) currentWordTapX.toFloatArray() else null
        val tapY = if (currentWordTapY.size == prefix.length) currentWordTapY.toFloatArray() else null
        decodeExecutor.execute {
            if (!glideDecoder.isLoaded) glideDecoder.loadFromAssets(this)
            val (list, isUnknownFirst) = glideDecoder.suggestForTyping(
                prefix = prefix,
                spellCheck = prefs.spellCheckEnabled,
                limit = 3,
                tapX = tapX,
                tapY = tapY,
                contextScorer = if (prevWord != null) { cand -> predictor.contextBonus(prevWord, cand) } else null
            )
            keyboardView.post {
                if (getCurrentWordPrefix() == prefix && lastGlidedText == null) {
                    lastUnknownWordInStrip = if (isUnknownFirst) list.firstOrNull() else null
                    if (list.isEmpty()) clearSuggestions() else showSuggestions(list, highlightFirst = true)
                }
            }
        }
    }

    private fun showSuggestions(items: List<String>, highlightFirst: Boolean = true) {
        if (!::suggestionViews.isInitialized) return
        if (::startActionsBar.isInitialized) startActionsBar.visibility = View.GONE
        if (::chipsContainer.isInitialized) chipsContainer.visibility = View.VISIBLE
        for (i in suggestionViews.indices) {
            suggestionViews[i].text = items.getOrElse(i) { "" }
            suggestionViews[i].setTextColor(
                getColor(if (i == 0 && highlightFirst) R.color.accent else R.color.text_primary)
            )
        }
    }

    private fun clearSuggestions() {
        if (!::suggestionViews.isInitialized) return
        if (::startActionsBar.isInitialized) startActionsBar.visibility = View.GONE
        if (::chipsContainer.isInitialized) chipsContainer.visibility = View.VISIBLE
        suggestionViews.forEach { it.text = "" }
    }

    private fun updateDefaultHint() {
        if (!::startActionsBar.isInitialized || !::chipsContainer.isInitialized) return
        if (isPasswordField || isVoiceActive) {
            clearSuggestions()
            return
        }
        // Show Emoji + Clipboard quick icons right at the start of typing
        chipsContainer.visibility = View.GONE
        startActionsBar.visibility = View.VISIBLE
        if (::stripClipboardBtn.isInitialized) {
            val hasText = clipboardHasText()
            stripClipboardBtn.setColorFilter(
                getColor(if (hasText) R.color.accent else R.color.text_secondary)
            )
            stripClipboardBtn.alpha = if (hasText) 1.0f else 0.72f
        }
    }

    private fun shouldAutoCap(before: String): Boolean {
        if (!prefs.autoCapEnabled || isPasswordField || isEmailOrUriField) return false
        val trimmed = before.trimEnd()
        if (trimmed.isEmpty()) return true
        return trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?") || before.endsWith("\n")
    }

    private fun updateAutoShift() {
        if (!::keyboardView.isInitialized || keyboardView.shiftState == KeyboardView.ShiftState.LOCKED) return
        val before = currentInputConnection?.getTextBeforeCursor(8, 0)?.toString().orEmpty()
        if (prefs.autoCapEnabled && !isPasswordField && !isEmailOrUriField && shouldAutoCap(before)) {
            keyboardView.shiftState = KeyboardView.ShiftState.ON
        } else if (keyboardView.shiftState == KeyboardView.ShiftState.ON && before.isNotEmpty() && !before.last().isWhitespace()) {
            keyboardView.shiftState = KeyboardView.ShiftState.OFF
        }
    }

    // ---- TinyASR Voice Dictation ----

    private fun hasMicPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun startVoiceInput() {
        if (isVoiceActive) {
            stopVoiceInput()
            return
        }
        if (!hasMicPermission()) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_REQUEST_MIC, true)
            }
            startActivity(intent)
            return
        }

        val ic = currentInputConnection
        val before = ic?.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        voiceAddedLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace()
        voiceCommittedLen = 0
        currentVoicePartial = ""
        lastGlidedText = null
        lastGlidedLength = 0

        closeEmojiPicker(switchToAlpha = true)
        isVoiceActive = true
        normalBar.visibility = View.GONE
        voiceBar.visibility = View.VISIBLE
        voiceStatusText.text = "Preparing…"
        startStopPulse()

        asrEngine.startListening(
            lang = prefs.voiceLang,
            beam = prefs.asrBeam,
            listener = object : TinyAsrEngine.Listener {
                override fun onStatus(message: String) {
                    voiceStatusText.text = message
                }

                override fun onLevel(level: Float) {
                    waveformView.pushLevel(level)
                }

                override fun onPartial(text: String) {
                    currentVoicePartial = text
                    voiceStatusText.text = if (text.isNotEmpty()) text else "Listening…"
                    val conn = currentInputConnection ?: return
                    val lead = if (voiceCommittedLen == 0 && voiceAddedLeadingSpace) " " else if (voiceCommittedLen > 0) " " else ""
                    conn.setComposingText("$lead$text", 1)
                }

                override fun onCommit(text: String) {
                    currentVoicePartial = ""
                    val conn = currentInputConnection ?: return
                    val lead = if (voiceCommittedLen == 0 && voiceAddedLeadingSpace) " " else if (voiceCommittedLen > 0) " " else ""
                    val out = "$lead$text"
                    conn.commitText(out, 1)
                    voiceCommittedLen += out.length
                    voiceStatusText.text = text
                }

                override fun onReplace(text: String) {
                    currentVoicePartial = ""
                    val conn = currentInputConnection ?: return
                    conn.finishComposingText()
                    if (voiceCommittedLen > 0) {
                        conn.deleteSurroundingText(voiceCommittedLen, 0)
                    }
                    val lead = if (voiceAddedLeadingSpace) " " else ""
                    val out = "$lead$text"
                    conn.commitText(out, 1)
                    voiceCommittedLen = out.length
                }

                override fun onError(message: String) {
                    voiceStatusText.text = message
                    currentInputConnection?.finishComposingText()
                }

                override fun onStopped() {
                    val conn = currentInputConnection
                    if (currentVoicePartial.isNotEmpty() && conn != null) {
                        conn.finishComposingText()
                        currentVoicePartial = ""
                    } else {
                        conn?.finishComposingText()
                    }
                    stopPulse()
                    isVoiceActive = false
                    voiceBar.visibility = View.GONE
                    normalBar.visibility = View.VISIBLE
                    updateAutoShift()
                    updateSuggestionsForCursor()
                }
            }
        )
    }

    private fun stopVoiceInput() {
        asrEngine.stopListening()
        voiceStatusText.text = "Finalizing…"
    }

    private fun startStopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(1f, 0.88f, 1f).apply {
            duration = 950L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val s = it.animatedValue as Float
                voiceStopButton.scaleX = s
                voiceStopButton.scaleY = s
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        voiceStopButton.scaleX = 1f
        voiceStopButton.scaleY = 1f
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /** Minimal 9-bar animated microphone waveform view. */
    private class WaveformView(context: android.content.Context, color: Int) : View(context) {
        private val bars = FloatArray(9) { 0.14f }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val rect = RectF()

        fun pushLevel(level: Float) {
            for (i in 0 until bars.lastIndex) {
                bars[i] = bars[i + 1]
            }
            val jitter = 0.72f + (System.nanoTime() % 35) / 100f
            bars[bars.lastIndex] = (0.14f + level * 0.86f * jitter).coerceIn(0.14f, 1f)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val gap = w / bars.size
            val bw = gap * 0.55f
            for (i in bars.indices) {
                val bh = (bars[i] * h).coerceAtLeast(bw)
                val cx = i * gap + gap * 0.5f
                val top = (h - bh) * 0.5f
                rect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh)
                canvas.drawRoundRect(rect, bw * 0.5f, bw * 0.5f, paint)
            }
        }
    }
}
