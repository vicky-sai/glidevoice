package com.glidevoice.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight pure-Canvas keyboard view supporting:
 * - Fast tap typing with key preview popups, haptics, and smart repeat backspace
 * - Smooth glowing glide/swipe trail feeding normalized coordinates to GlideDecoder
 * - Spacebar horizontal cursor scrubbing
 * - Long-press digit hints on top row & quick punctuation popup on period key
 * - Swipe left from Backspace to delete the previous word
 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { ALPHA, NUM_SYM, ALT_SYM }
    enum class ShiftState { OFF, ON, LOCKED }

    interface Listener {
        fun onKeyChar(ch: String)
        fun onAlphaTap(ch: String, normX: Float, normY: Float)
        fun onBackspace()
        fun onDeleteWord()
        fun onSpace()
        fun onEnter()
        fun onMoveCursor(delta: Int)
        fun onGlideStart()
        fun onGlideFinished(points: FloatArray, times: LongArray, width: Float, height: Float)
        fun onShiftChanged(state: ShiftState)
        fun onEmojiClicked()
        fun onSwitchVoiceLang()
        fun onAlphaLayoutReady(centers: Map<Char, PointF>, width: Float, height: Float)
    }

    private class Key(
        val label: String,
        val code: Int,
        val weight: Float,
        val isFn: Boolean = false,
        val hint: String? = null,
        val longPressItems: Array<String>? = null
    ) {
        val rect = RectF()
        val drawRect = RectF()
    }

    companion object {
        const val CODE_SHIFT = -1
        const val CODE_BACKSPACE = -2
        const val CODE_MODE_NUM = -3
        const val CODE_MODE_ALPHA = -4
        const val CODE_MODE_ALT = -5
        const val CODE_SPACE = 32
        const val CODE_ENTER = -6
        const val CODE_MODE_EMOJI = -7
        const val CODE_CHAR = 1

        private const val LONG_PRESS_MS = 380L
        private const val DOUBLE_TAP_SHIFT_MS = 340L
        private const val REPEAT_START_MS = 400L
        private const val REPEAT_INTERVAL_MS = 55L
        private const val WORD_DELETE_AFTER_MS = 1400L
        private const val FADE_DURATION_MS = 260L
    }

    var listener: Listener? = null
    var glideEnabled: Boolean = true
    var hapticsEnabled: Boolean = true
    var numberRowEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                buildRows()
                requestLayout()
                layoutKeys(width, height)
                invalidate()
            }
        }
    var spaceLabel: String = "English"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var heightScale: Float = 1.0f
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var shiftState: ShiftState = ShiftState.OFF
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var actionLabel: String = "↵"
        set(value) {
            if (field != value) {
                field = value
                buildRows()
                layoutKeys(width, height)
                invalidate()
            }
        }

    private var mode: Mode = Mode.ALPHA
    private val rows = ArrayList<List<Key>>(4)
    private val alphaCenters = HashMap<Char, PointF>(26)

    // Colors from theme-aware resources
    private val colorKbBg = context.getColor(R.color.kb_bg)
    private val colorKeyBg = context.getColor(R.color.key_bg)
    private val colorKeyPressed = context.getColor(R.color.key_bg_pressed)
    private val colorFnBg = context.getColor(R.color.key_fn_bg)
    private val colorFnPressed = context.getColor(R.color.key_fn_pressed)
    private val colorText = context.getColor(R.color.key_text)
    private val colorHint = context.getColor(R.color.key_hint)
    private val colorShadow = context.getColor(R.color.key_shadow)
    private val colorAccent = context.getColor(R.color.accent)

    // Paints
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorShadow }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        color = colorHint
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorKeyBg
        setShadowLayer(dp(6f), 0f, dp(2f), 0x44000000)
    }
    private val popupBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = colorHint
        alpha = 60
    }
    private val trailGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = colorAccent
    }
    private val trailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFFFFF.toInt()
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2.0f)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    // Touch state
    private var activeKey: Key? = null
    private var downKey: Key? = null
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastShiftTapTime = 0L
    private var isGliding = false
    private var isScrubbingSpace = false
    private var spaceScrubAccum = 0f
    private var lastScrubX = 0f
    private var isSwipingBackspace = false
    private var backspaceSwipeAccum = 0f
    private var lastBackspaceX = 0f
    private var alphaAreaTop = 0f
    private var alphaAreaHeight = 0f

    // Long press popup state
    private var popupOptions: Array<String>? = null
    private var popupSelectedIdx = 0
    private var popupAnchor = RectF()

    // Glide trail buffer (+ timestamps for kinematic velocity/dwell scoring)
    private val trailPts = ArrayList<Float>(128)
    private val trailTimes = ArrayList<Long>(64)
    private val fadePts = ArrayList<Float>(128)
    private var fadeStartMs = 0L
    private val trailPath = Path()

    private val longPressRunnable = Runnable {
        val k = downKey ?: return@Runnable
        if (!isGliding && !isScrubbingSpace) {
            if (k.code == CODE_SPACE && mode == Mode.ALPHA) {
                hapticTick(strong = true)
                listener?.onSwitchVoiceLang()
                downKey = null
                activeKey = null
                invalidate()
            } else if (k.longPressItems != null && k.longPressItems.isNotEmpty()) {
                popupOptions = k.longPressItems
                popupSelectedIdx = 0
                popupAnchor.set(k.drawRect)
                hapticTick(strong = true)
                invalidate()
            }
        }
    }

    private val repeatBackspaceRunnable = object : Runnable {
        override fun run() {
            if (downKey?.code != CODE_BACKSPACE || isSwipingBackspace) return
            val held = System.currentTimeMillis() - downTime
            if (held >= WORD_DELETE_AFTER_MS) {
                listener?.onDeleteWord()
                hapticTick()
                handler.postDelayed(this, 130L)
            } else {
                listener?.onBackspace()
                handler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }
    }

    var popupOverlay: View? = null

    init {
        buildRows()
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun buildRows() {
        rows.clear()
        when (mode) {
            Mode.ALPHA -> {
                if (numberRowEnabled) {
                    rows.add("1234567890".map { Key(it.toString(), CODE_CHAR, 1f) })
                }
                val topDigits = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val row0 = "qwertyuiop".mapIndexed { i, c ->
                    val lp = when (c) {
                        'e' -> arrayOf("3", "é", "è", "ê", "ë", "ē")
                        'y' -> arrayOf("6", "ÿ", "ý")
                        'u' -> arrayOf("7", "ù", "û", "ü", "ú", "ū")
                        'i' -> arrayOf("8", "î", "ï", "í", "ì", "ī")
                        'o' -> arrayOf("9", "ô", "œ", "ō", "ö", "ò", "ó", "õ")
                        else -> arrayOf(topDigits[i])
                    }
                    Key(
                        label = c.toString(),
                        code = CODE_CHAR,
                        weight = 1f,
                        hint = if (numberRowEnabled) null else topDigits[i],
                        longPressItems = lp
                    )
                }
                val row1 = "asdfghjkl".map { c ->
                    val (hint, lp) = when (c) {
                        'a' -> "@" to arrayOf("à", "â", "æ", "ā", "á", "ä", "ã", "@")
                        's' -> "#" to arrayOf("ß", "ś", "š", "#")
                        'd' -> "$" to arrayOf("$")
                        'f' -> "_" to arrayOf("_")
                        'g' -> "&" to arrayOf("&")
                        'h' -> "-" to arrayOf("-")
                        'j' -> "+" to arrayOf("+")
                        'k' -> "(" to arrayOf("(")
                        'l' -> ")" to arrayOf("ł", ")")
                        else -> null to null
                    }
                    Key(c.toString(), CODE_CHAR, 1f, hint = hint, longPressItems = lp)
                }
                val row2 = ArrayList<Key>(9).apply {
                    add(Key("⇧", CODE_SHIFT, 1.5f, isFn = true))
                    "zxcvbnm".forEach { c ->
                        val lp = when (c) {
                            'z' -> arrayOf("ž", "ź", "*")
                            'x' -> arrayOf("\"")
                            'c' -> arrayOf("ç", "ć", "č", "'")
                            'v' -> arrayOf(":")
                            'b' -> arrayOf(";")
                            'n' -> arrayOf("ñ", "ń", "!")
                            'm' -> arrayOf("?")
                            else -> null
                        }
                        add(Key(c.toString(), CODE_CHAR, 1f, longPressItems = lp))
                    }
                    add(Key("⌫", CODE_BACKSPACE, 1.5f, isFn = true))
                }
                val row3 = listOf(
                    Key("?123", CODE_MODE_NUM, 1.5f, isFn = true),
                    Key(",", CODE_CHAR, 1.0f, isFn = true, longPressItems = arrayOf(",", ";", ":", "/")),
                    Key(spaceLabel, CODE_SPACE, 4.9f, isFn = false),
                    Key(".", CODE_CHAR, 1.0f, isFn = true, longPressItems = arrayOf(".", "?", "!", "'", "\"", "-", ":")),
                    Key(actionLabel, CODE_ENTER, 1.6f, isFn = true)
                )
                rows.add(row0)
                rows.add(row1)
                rows.add(row2)
                rows.add(row3)
            }
            Mode.NUM_SYM -> {
                rows.add("1234567890".map { Key(it.toString(), CODE_CHAR, 1f) })
                rows.add(listOf("@", "#", "₹", "_", "&", "-", "+", "(", ")", "/").map {
                    Key(it, CODE_CHAR, 1f)
                })
                rows.add(ArrayList<Key>().apply {
                    add(Key("=\\<", CODE_MODE_ALT, 1.5f, isFn = true))
                    listOf("*", "\"", "'", ":", ";", "!", "?").forEach {
                        add(Key(it, CODE_CHAR, 1f))
                    }
                    add(Key("⌫", CODE_BACKSPACE, 1.5f, isFn = true))
                })
                rows.add(listOf(
                    Key("ABC", CODE_MODE_ALPHA, 1.5f, isFn = true),
                    Key("☺", CODE_MODE_EMOJI, 1.0f, isFn = true),
                    Key(" ", CODE_SPACE, 4.9f, isFn = false),
                    Key(".", CODE_CHAR, 1.0f, isFn = true, longPressItems = arrayOf(".", ",", "?", "!")),
                    Key(actionLabel, CODE_ENTER, 1.6f, isFn = true)
                ))
            }
            Mode.ALT_SYM -> {
                rows.add(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ").map {
                    Key(it, CODE_CHAR, 1f)
                })
                rows.add(listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\").map {
                    Key(it, CODE_CHAR, 1f)
                })
                rows.add(ArrayList<Key>().apply {
                    add(Key("?123", CODE_MODE_NUM, 1.5f, isFn = true))
                    listOf("%", "©", "®", "™", "✓", "[", "]").forEach {
                        add(Key(it, CODE_CHAR, 1f))
                    }
                    add(Key("⌫", CODE_BACKSPACE, 1.5f, isFn = true))
                })
                rows.add(listOf(
                    Key("ABC", CODE_MODE_ALPHA, 1.5f, isFn = true),
                    Key("<", CODE_CHAR, 1.0f, isFn = true),
                    Key(" ", CODE_SPACE, 4.9f, isFn = false),
                    Key(">", CODE_CHAR, 1.0f, isFn = true),
                    Key(actionLabel, CODE_ENTER, 1.6f, isFn = true)
                ))
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val baseRowH = dp(54f) * heightScale
        val numRowExtra = if (mode == Mode.ALPHA && numberRowEnabled) baseRowH * 0.76f else 0f
        val totalH = (baseRowH * 4 + numRowExtra + dp(12f)).toInt()
        setMeasuredDimension(w, totalH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys(w, h)
    }

    private fun layoutKeys(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || rows.isEmpty()) return
        val padH = dp(3f)
        val padTop = dp(6f)
        val padBottom = dp(6f)
        val gapX = dp(5f)
        val gapY = dp(8f)
        val availH = h - padTop - padBottom
        val hasNumRow = (mode == Mode.ALPHA && numberRowEnabled && rows.size == 5)
        val rowUnits = if (hasNumRow) 4.76f else rows.size.toFloat()
        val unitH = availH / rowUnits
        val numRowH = if (hasNumRow) unitH * 0.76f else 0f
        alphaAreaTop = padTop + numRowH
        alphaAreaHeight = unitH * 3f
        alphaCenters.clear()

        var curTop = padTop
        for (r in rows.indices) {
            val row = rows[r]
            val rh = if (hasNumRow && r == 0) numRowH else unitH
            val top = curTop
            val bottom = top + rh
            curTop = bottom
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val rowWidth = w - padH * 2f

            // Slightly inset the 9-key home row like Gboard
            val extraInset = if (row.size == 9 && mode != Mode.NUM_SYM && mode != Mode.ALT_SYM) {
                rowWidth * 0.05f
            } else {
                0f
            }
            val usableW = rowWidth - extraInset * 2f
            var curX = padH + extraInset

            for (key in row) {
                val kw = usableW * (key.weight / totalWeight)
                key.rect.set(curX, top, curX + kw, bottom)
                key.drawRect.set(
                    curX + gapX * 0.5f,
                    top + gapY * 0.5f,
                    curX + kw - gapX * 0.5f,
                    bottom - gapY * 0.5f
                )
                if (mode == Mode.ALPHA && key.code == CODE_CHAR && key.label.length == 1) {
                    val ch = key.label[0]
                    if (ch in 'a'..'z') {
                        alphaCenters[ch] = PointF(key.rect.centerX(), key.rect.centerY() - alphaAreaTop)
                    }
                }
                curX += kw
            }
        }

        if (mode == Mode.ALPHA && alphaCenters.size == 26) {
            listener?.onAlphaLayoutReady(alphaCenters, w.toFloat(), alphaAreaHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(colorKbBg)

        val baseRadius = dp(8f)
        val shadowOffset = dp(1.25f)
        val textSizeAlpha = sp(22f)
        val textSizeFn = sp(14f)
        val hintSize = sp(9.5f)

        for (r in rows.indices) {
            val row = rows[r]
            for (k in row) {
                val pressed = (k === activeKey && !isGliding && popupOptions == null)
                val dr = k.drawRect
                val radius = when (k.code) {
                    CODE_ENTER -> dr.height() * 0.5f
                    CODE_SPACE -> dr.height() * 0.34f
                    else -> baseRadius
                }

                // Subtle bottom shadow
                if (!pressed) {
                    shadowPaint.color = colorShadow
                    canvas.drawRoundRect(
                        dr.left, dr.top + shadowOffset, dr.right, dr.bottom + shadowOffset,
                        radius, radius, shadowPaint
                    )
                }

                // Key surface
                keyPaint.color = when {
                    k.code == CODE_ENTER -> if (pressed) colorKeyPressed else colorAccent
                    k.code == CODE_SHIFT && shiftState != ShiftState.OFF -> colorAccent
                    k.isFn -> if (pressed) colorFnPressed else colorFnBg
                    else -> if (pressed) colorKeyPressed else colorKeyBg
                }
                canvas.drawRoundRect(dr, radius, radius, keyPaint)

                // Key content
                val cx = dr.centerX()
                val cy = dr.centerY()
                when (k.code) {
                    CODE_SHIFT -> drawShiftIcon(canvas, cx, cy, shiftState)
                    CODE_BACKSPACE -> drawBackspaceIcon(canvas, cx, cy)
                    CODE_MODE_EMOJI -> drawEmojiIcon(canvas, cx, cy)
                    CODE_SPACE -> {
                        labelPaint.textSize = sp(12f)
                        labelPaint.color = colorHint
                        val label = if (mode == Mode.ALPHA) spaceLabel else "space"
                        val fm = labelPaint.fontMetrics
                        canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) * 0.5f, labelPaint)
                    }
                    else -> {
                        val isAction = k.code == CODE_ENTER
                        val txt = if (k.code == CODE_CHAR && mode == Mode.ALPHA &&
                            shiftState != ShiftState.OFF && k.label.length == 1 && k.label[0] in 'a'..'z'
                        ) {
                            k.label.uppercase()
                        } else {
                            k.label
                        }
                        labelPaint.textSize = when {
                            isAction && txt.length > 2 -> sp(13.5f)
                            k.isFn && txt.length > 1 -> textSizeFn
                            else -> textSizeAlpha
                        }
                        labelPaint.color = if (isAction) 0xFF0B1117.toInt() else colorText
                        labelPaint.typeface = if (isAction || k.isFn) {
                            Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        } else {
                            Typeface.create("sans-serif", Typeface.NORMAL)
                        }
                        val fm = labelPaint.fontMetrics
                        canvas.drawText(txt, cx, cy - (fm.ascent + fm.descent) * 0.5f, labelPaint)
                    }
                }

                // Subtle long-press hint (digits on top row, symbols on home row)
                if (k.hint != null) {
                    hintPaint.textSize = hintSize
                    canvas.drawText(k.hint, dr.right - dp(4.5f), dr.top + dp(11.5f), hintPaint)
                }
            }
        }

        // Draw glide trail (active or fading)
        if (isGliding && trailPts.size >= 4) {
            drawSmoothTrail(canvas, trailPts, 1f)
        } else if (fadePts.size >= 4) {
            val elapsed = System.currentTimeMillis() - fadeStartMs
            if (elapsed < FADE_DURATION_MS) {
                val alpha = 1f - (elapsed.toFloat() / FADE_DURATION_MS)
                drawSmoothTrail(canvas, fadePts, alpha * alpha)
                postInvalidateOnAnimation()
            } else {
                fadePts.clear()
            }
        }

        val overlay = popupOverlay
        if (overlay != null) {
            overlay.invalidate()
        } else {
            drawPopupsOnCanvas(canvas, 0f)
        }
    }

    /**
     * Called by the full-height transparent overlay sitting above both the suggestion strip
     * and the keyboard, so top-row key previews and long-press popups never clip behind the strip.
     */
    fun drawPopupsOnOverlay(canvas: Canvas, offsetY: Float) {
        if (visibility != VISIBLE) return
        val save = canvas.save()
        canvas.translate(0f, offsetY)
        drawPopupsOnCanvas(canvas, offsetY)
        canvas.restoreToCount(save)
    }

    private fun drawPopupsOnCanvas(canvas: Canvas, offsetY: Float) {
        // Draw key preview bubble on tap
        val ak = activeKey
        if (ak != null && !isGliding && !isScrubbingSpace && popupOptions == null &&
            ak.code == CODE_CHAR && ak.label.length == 1
        ) {
            drawKeyPreview(canvas, ak, offsetY)
        }

        // Draw long-press picker popup
        val opts = popupOptions
        if (opts != null && opts.isNotEmpty()) {
            drawLongPressPopup(canvas, opts, offsetY)
        }
    }

    private fun drawSmoothTrail(canvas: Canvas, pts: List<Float>, alphaFactor: Float) {
        val count = pts.size / 2
        if (count < 2) return
        trailPath.reset()
        trailPath.moveTo(pts[0], pts[1])
        if (count == 2) {
            trailPath.lineTo(pts[2], pts[3])
        } else {
            // Smooth Catmull-Rom spline converted to cubic Bézier segments
            for (i in 0 until count - 1) {
                val p0x = pts[max(0, i - 1) * 2]
                val p0y = pts[max(0, i - 1) * 2 + 1]
                val p1x = pts[i * 2]
                val p1y = pts[i * 2 + 1]
                val p2x = pts[(i + 1) * 2]
                val p2y = pts[(i + 1) * 2 + 1]
                val p3x = pts[min(count - 1, i + 2) * 2]
                val p3y = pts[min(count - 1, i + 2) * 2 + 1]
                val c1x = p1x + (p2x - p0x) / 6f
                val c1y = p1y + (p2y - p0y) / 6f
                val c2x = p2x - (p3x - p1x) / 6f
                val c2y = p2y - (p3y - p1y) / 6f
                trailPath.cubicTo(c1x, c1y, c2x, c2y, p2x, p2y)
            }
        }

        // Soft outer glow
        trailGlowPaint.strokeWidth = dp(12f)
        trailGlowPaint.alpha = (66 * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawPath(trailPath, trailGlowPaint)

        // Vivid mid ribbon
        trailGlowPaint.strokeWidth = dp(5.5f)
        trailGlowPaint.alpha = (212 * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawPath(trailPath, trailGlowPaint)

        // Crisp core highlight
        trailCorePaint.strokeWidth = dp(2.2f)
        trailCorePaint.alpha = (185 * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawPath(trailPath, trailCorePaint)
    }

    private fun drawKeyPreview(canvas: Canvas, key: Key, offsetY: Float) {
        val dr = key.drawRect
        val pw = max(dr.width() * 1.18f, dp(42f))
        val ph = dp(50f)
        val left = (dr.centerX() - pw * 0.5f).coerceIn(dp(2f), width - pw - dp(2f))
        val bottom = dr.top - dp(4f)
        val top = max(dp(2f) - offsetY, bottom - ph)
        val box = RectF(left, top, left + pw, max(top + dp(34f), bottom))
        canvas.drawRoundRect(box, dp(10f), dp(10f), popupPaint)
        canvas.drawRoundRect(box, dp(10f), dp(10f), popupBorderPaint)

        val txt = if (mode == Mode.ALPHA && shiftState != ShiftState.OFF && key.label[0] in 'a'..'z') {
            key.label.uppercase()
        } else {
            key.label
        }
        labelPaint.textSize = sp(26f)
        labelPaint.color = colorText
        labelPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val fm = labelPaint.fontMetrics
        canvas.drawText(txt, box.centerX(), box.centerY() - (fm.ascent + fm.descent) * 0.5f, labelPaint)
    }

    private fun popupItemWidth(count: Int): Float {
        if (count <= 0) return dp(38f)
        val maxTotal = (width - dp(12f)).coerceAtLeast(dp(120f))
        return min(dp(38f), maxTotal / count)
    }

    private fun popupDisplayItem(raw: String): String {
        if (mode == Mode.ALPHA && shiftState != ShiftState.OFF && raw.length == 1 && raw != "ß" && raw[0].isLetter()) {
            return raw.uppercase()
        }
        return raw
    }

    private fun drawLongPressPopup(canvas: Canvas, opts: Array<String>, offsetY: Float) {
        val itemW = popupItemWidth(opts.size)
        val itemH = dp(44f)
        val totalW = itemW * opts.size
        val startX = (popupAnchor.centerX() - totalW * 0.5f).coerceIn(dp(4f), width - totalW - dp(4f))
        val bottom = popupAnchor.top - dp(6f)
        val top = max(dp(2f) - offsetY, bottom - itemH)
        val clampedBottom = max(top + dp(34f), bottom)
        val box = RectF(startX, top, startX + totalW, clampedBottom)
        canvas.drawRoundRect(box, dp(10f), dp(10f), popupPaint)
        canvas.drawRoundRect(box, dp(10f), dp(10f), popupBorderPaint)

        for (i in opts.indices) {
            val cell = RectF(startX + i * itemW, top, startX + (i + 1) * itemW, clampedBottom)
            if (i == popupSelectedIdx) {
                keyPaint.color = colorAccent
                canvas.drawRoundRect(cell.left + dp(3f), cell.top + dp(3f), cell.right - dp(3f), cell.bottom - dp(3f), dp(7f), dp(7f), keyPaint)
                labelPaint.color = 0xFF0B1117.toInt()
            } else {
                labelPaint.color = colorText
            }
            labelPaint.textSize = sp(19f)
            val fm = labelPaint.fontMetrics
            val disp = popupDisplayItem(opts[i])
            canvas.drawText(disp, cell.centerX(), cell.centerY() - (fm.ascent + fm.descent) * 0.5f, labelPaint)
        }
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, state: ShiftState) {
        val s = dp(8.5f)
        val p = Path().apply {
            moveTo(cx, cy - s)
            lineTo(cx + s, cy + s * 0.08f)
            lineTo(cx + s * 0.42f, cy + s * 0.08f)
            lineTo(cx + s * 0.42f, cy + s * 0.85f)
            lineTo(cx - s * 0.42f, cy + s * 0.85f)
            lineTo(cx - s * 0.42f, cy + s * 0.08f)
            lineTo(cx - s, cy + s * 0.08f)
            close()
        }
        iconPaint.color = if (state == ShiftState.OFF) colorText else 0xFF0B1117.toInt()
        iconPaint.style = if (state == ShiftState.LOCKED) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.drawPath(p, iconPaint)
        if (state == ShiftState.LOCKED) {
            canvas.drawLine(cx - s * 0.48f, cy + s * 1.18f, cx + s * 0.48f, cy + s * 1.18f, iconPaint)
        }
        iconPaint.style = Paint.Style.STROKE
    }

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float) {
        val w = dp(10.5f)
        val h = dp(7.0f)
        val p = Path().apply {
            moveTo(cx - w, cy)
            lineTo(cx - w * 0.35f, cy - h)
            lineTo(cx + w, cy - h)
            lineTo(cx + w, cy + h)
            lineTo(cx - w * 0.35f, cy + h)
            close()
        }
        iconPaint.color = colorText
        canvas.drawPath(p, iconPaint)
        val xSize = dp(3.1f)
        val xc = cx + dp(2.4f)
        canvas.drawLine(xc - xSize, cy - xSize, xc + xSize, cy + xSize, iconPaint)
        canvas.drawLine(xc + xSize, cy - xSize, xc - xSize, cy + xSize, iconPaint)
    }

    private fun drawEmojiIcon(canvas: Canvas, cx: Float, cy: Float) {
        val r = dp(9.5f)
        iconPaint.color = colorText
        iconPaint.style = Paint.Style.STROKE
        canvas.drawCircle(cx, cy, r, iconPaint)
        // Eyes
        iconPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx - r * 0.34f, cy - r * 0.18f, dp(1.25f), iconPaint)
        canvas.drawCircle(cx + r * 0.34f, cy - r * 0.18f, dp(1.25f), iconPaint)
        // Gentle smile arc
        iconPaint.style = Paint.Style.STROKE
        val smileRect = RectF(cx - r * 0.48f, cy - r * 0.18f, cx + r * 0.48f, cy + r * 0.56f)
        canvas.drawArc(smileRect, 15f, 150f, false, iconPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(repeatBackspaceRunnable)
                popupOptions = null
                isGliding = false
                isScrubbingSpace = false
                isSwipingBackspace = false
                fadePts.clear()
                trailPts.clear()
                trailTimes.clear()

                val k = findKey(x, y)
                downKey = k
                activeKey = k
                downX = x
                downY = y
                downTime = System.currentTimeMillis()
                lastScrubX = x
                spaceScrubAccum = 0f
                lastBackspaceX = x
                backspaceSwipeAccum = 0f

                if (k != null) {
                    if (k.code == CODE_BACKSPACE) {
                        hapticTick()
                        listener?.onBackspace()
                        handler.postDelayed(repeatBackspaceRunnable, REPEAT_START_MS)
                    } else if (k.code == CODE_CHAR && mode == Mode.ALPHA && k.label.length == 1 && k.label[0] in 'a'..'z') {
                        trailPts.add(x)
                        trailPts.add(y)
                        trailTimes.add(event.eventTime)
                        handler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                    } else if (k.code == CODE_SPACE && mode == Mode.ALPHA) {
                        handler.postDelayed(longPressRunnable, 480L)
                    } else if (k.longPressItems != null) {
                        handler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                // Handle active long-press popup selection
                val opts = popupOptions
                if (opts != null) {
                    val itemW = popupItemWidth(opts.size)
                    val totalW = itemW * opts.size
                    val startX = (popupAnchor.centerX() - totalW * 0.5f).coerceIn(dp(4f), width - totalW - dp(4f))
                    val idx = ((x - startX) / itemW).toInt().coerceIn(0, opts.size - 1)
                    if (idx != popupSelectedIdx) {
                        popupSelectedIdx = idx
                        hapticTick()
                        invalidate()
                    }
                    return true
                }

                val dk = downKey
                // Spacebar cursor scrubbing
                if (dk?.code == CODE_SPACE) {
                    val dx = x - lastScrubX
                    lastScrubX = x
                    if (!isScrubbingSpace && abs(x - downX) > dp(16f)) {
                        isScrubbingSpace = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (isScrubbingSpace) {
                        spaceScrubAccum += dx
                        val step = dp(11f)
                        while (spaceScrubAccum >= step) {
                            spaceScrubAccum -= step
                            listener?.onMoveCursor(1)
                            hapticTick()
                        }
                        while (spaceScrubAccum <= -step) {
                            spaceScrubAccum += step
                            listener?.onMoveCursor(-1)
                            hapticTick()
                        }
                        return true
                    }
                }

                // Backspace swipe-left word delete
                if (dk?.code == CODE_BACKSPACE) {
                    val dx = x - lastBackspaceX
                    lastBackspaceX = x
                    if (!isSwipingBackspace && downX - x > dp(28f)) {
                        isSwipingBackspace = true
                        handler.removeCallbacks(repeatBackspaceRunnable)
                    }
                    if (isSwipingBackspace) {
                        backspaceSwipeAccum += -dx
                        val step = dp(38f)
                        while (backspaceSwipeAccum >= step) {
                            backspaceSwipeAccum -= step
                            listener?.onDeleteWord()
                            hapticTick()
                        }
                        return true
                    }
                }

                // Glide typing detection (only on ALPHA letter keys)
                if (glideEnabled && mode == Mode.ALPHA &&
                    dk != null && dk.code == CODE_CHAR && dk.label.length == 1 && dk.label[0] in 'a'..'z'
                ) {
                    val dist = hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
                    if (!isGliding && dist > dp(26f)) {
                        isGliding = true
                        handler.removeCallbacks(longPressRunnable)
                        listener?.onGlideStart()
                    }
                    if (isGliding) {
                        val lastX = trailPts.getOrElse(trailPts.size - 2) { -100f }
                        val lastY = trailPts.getOrElse(trailPts.size - 1) { -100f }
                        if (hypot((x - lastX).toDouble(), (y - lastY).toDouble()) >= dp(3f)) {
                            trailPts.add(x)
                            trailPts.add(y)
                            trailTimes.add(event.eventTime)
                        }
                        invalidate()
                        return true
                    }
                }

                // Normal finger drift updates highlighted key
                val hovered = findKey(x, y)
                if (hovered !== activeKey && dk?.code != CODE_BACKSPACE && dk?.code != CODE_SPACE) {
                    activeKey = hovered
                    if (hovered !== dk) {
                        handler.removeCallbacks(longPressRunnable)
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(repeatBackspaceRunnable)

                val opts = popupOptions
                if (opts != null) {
                    val chosenRaw = opts[popupSelectedIdx.coerceIn(0, opts.lastIndex)]
                    val chosen = popupDisplayItem(chosenRaw)
                    popupOptions = null
                    activeKey = null
                    downKey = null
                    hapticTick()
                    listener?.onKeyChar(chosen)
                    if (mode == Mode.ALPHA && shiftState == ShiftState.ON && chosen.length == 1 && chosen[0].isLetter()) {
                        shiftState = ShiftState.OFF
                        listener?.onShiftChanged(shiftState)
                    }
                    invalidate()
                    return true
                }

                if (isGliding) {
                    val pts = FloatArray(trailPts.size)
                    var i = 0
                    while (i + 1 < trailPts.size) {
                        pts[i] = trailPts[i]
                        pts[i + 1] = trailPts[i + 1] - alphaAreaTop
                        i += 2
                    }
                    val times = trailTimes.toLongArray()
                    fadePts.clear()
                    fadePts.addAll(trailPts)
                    fadeStartMs = System.currentTimeMillis()
                    trailPts.clear()
                    trailTimes.clear()
                    isGliding = false
                    activeKey = null
                    downKey = null
                    listener?.onGlideFinished(pts, times, width.toFloat(), alphaAreaHeight)
                    invalidate()
                    return true
                }

                val k = if (isScrubbingSpace || isSwipingBackspace) null else (activeKey ?: downKey)
                activeKey = null
                downKey = null
                isScrubbingSpace = false
                isSwipingBackspace = false
                trailPts.clear()
                trailTimes.clear()

                if (k != null && k.code != CODE_BACKSPACE) {
                    handleKeyTap(k)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(repeatBackspaceRunnable)
                popupOptions = null
                isGliding = false
                isScrubbingSpace = false
                isSwipingBackspace = false
                activeKey = null
                downKey = null
                trailPts.clear()
                trailTimes.clear()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleKeyTap(k: Key) {
        hapticTick()
        when (k.code) {
            CODE_SHIFT -> {
                val now = System.currentTimeMillis()
                shiftState = when {
                    shiftState == ShiftState.LOCKED -> ShiftState.OFF
                    now - lastShiftTapTime < DOUBLE_TAP_SHIFT_MS && shiftState == ShiftState.ON -> ShiftState.LOCKED
                    shiftState == ShiftState.ON -> ShiftState.OFF
                    else -> ShiftState.ON
                }
                lastShiftTapTime = now
                listener?.onShiftChanged(shiftState)
            }
            CODE_MODE_NUM -> {
                mode = Mode.NUM_SYM
                buildRows()
                layoutKeys(width, height)
            }
            CODE_MODE_ALT -> {
                mode = Mode.ALT_SYM
                buildRows()
                layoutKeys(width, height)
            }
            CODE_MODE_ALPHA -> {
                switchToAlpha()
            }
            CODE_MODE_EMOJI -> {
                listener?.onEmojiClicked()
            }
            CODE_SPACE -> listener?.onSpace()
            CODE_ENTER -> listener?.onEnter()
            CODE_CHAR -> {
                val isAlphaLetter = mode == Mode.ALPHA && k.label.length == 1 && k.label[0] in 'a'..'z'
                val out = if (isAlphaLetter && shiftState != ShiftState.OFF) {
                    k.label.uppercase()
                } else {
                    k.label
                }
                if (isAlphaLetter && width > 0 && alphaAreaHeight > 0f) {
                    val nx = (downX / width).coerceIn(0f, 1f)
                    val ny = ((downY - alphaAreaTop) / alphaAreaHeight).coerceIn(0f, 1f)
                    listener?.onAlphaTap(out, nx, ny)
                } else {
                    listener?.onKeyChar(out)
                }
                if (mode == Mode.ALPHA && shiftState == ShiftState.ON) {
                    shiftState = ShiftState.OFF
                    listener?.onShiftChanged(shiftState)
                }
            }
        }
    }

    fun switchToAlpha() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(repeatBackspaceRunnable)
        popupOptions = null
        activeKey = null
        downKey = null
        isGliding = false
        isScrubbingSpace = false
        isSwipingBackspace = false
        trailPts.clear()
        trailTimes.clear()
        if (mode != Mode.ALPHA) {
            mode = Mode.ALPHA
            buildRows()
            layoutKeys(width, height)
        }
        invalidate()
    }

    private fun findKey(x: Float, y: Float): Key? {
        for (row in rows) {
            for (k in row) {
                if (k.rect.contains(x, y)) return k
            }
        }
        // Clamp to nearest row edge if finger is slightly outside
        val rowIdx = if (rows.isNotEmpty() && height > 0) {
            ((y / height) * rows.size).toInt().coerceIn(0, rows.lastIndex)
        } else return null
        val row = rows[rowIdx]
        var best: Key? = null
        var bestDist = Float.MAX_VALUE
        for (k in row) {
            val d = abs(k.rect.centerX() - x)
            if (d < bestDist) {
                bestDist = d
                best = k
            }
        }
        return best
    }

    private fun hapticTick(strong: Boolean = false) {
        if (!hapticsEnabled) return
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effect = if (strong) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                }
                v.vibrate(effect)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(if (strong) 18 else 10, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(if (strong) 18 else 10)
            }
        } catch (_: Exception) {
        }
    }
}
