package com.glidevoice.keyboard

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Ultra-lightweight native Unicode emoji picker panel (~0 extra APK size).
 * Swaps cleanly in the exact footprint of KeyboardView above the navigation bar spacer.
 */
class EmojiPickerView(
    context: Context,
    private val listener: Listener
) : LinearLayout(context) {

    interface Listener {
        fun onEmojiSelected(emoji: String)
        fun onBackspace()
        fun onClose()
    }

    private data class Category(val icon: String, val emojis: List<String>)

    private val categories = listOf(
        Category(
            "😊",
            listOf(
                "😀", "😃", "😄", "😁", "😅", "😂", "🤣", "😊",
                "😇", "🙂", "😉", "😌", "😍", "🥰", "😘", "😋",
                "😛", "😜", "🤪", "🤨", "🧐", "🤓", "😎", "🥳",
                "😏", "😒", "😞", "😔", "😟", "😕", "🙁", "😣",
                "😖", "😫", "😩", "🥺", "😢", "😭", "😤", "😠",
                "😡", "🤯", "😳", "🥵", "🥶", "😱", "😨", "🤗",
                "🤔", "🤭", "🤫", "🤥", "😶", "😐", "😑", "😴"
            )
        ),
        Category(
            "👍",
            listOf(
                "👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🤟",
                "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "✋",
                "🤚", "🖐️", "🖖", "👋", "🤝", "👏", "🙌", "🫶",
                "🤲", "🙏", "💪", "✍️", "👀", "👁️", "🧠", "🫀"
            )
        ),
        Category(
            "❤️",
            listOf(
                "❤️", "🧡", "💛", "💚", "💙", "💜", "🤎", "🖤",
                "🤍", "💖", "💗", "💓", "💞", "💕", "💘", "💝",
                "💔", "❣️", "❤️‍🔥", "✨", "🌟", "⭐", "🔥", "💫",
                "💯", "💢", "💥", "💬", "💭", "🕊️", "🌸", "🌹"
            )
        ),
        Category(
            "🎉",
            listOf(
                "🎉", "🎊", "🎁", "🎂", "🎈", "🏆", "🥇", "🎯",
                "🎵", "🎶", "🎧", "📱", "💻", "⌚", "📷", "🚀",
                "✈️", "🚗", "🏠", "☀️", "🌙", "🌈", "☔", "⚡",
                "☕", "🍵", "🍕", "🍔", "🍟", "🍦", "🍰", "🍫",
                "✅", "❌", "⚠️", "❓", "❗", "🔔", "📌", "🗓️"
            )
        )
    )

    private val tabButtons = ArrayList<TextView>(categories.size)
    private val grid: GridLayout
    private val scrollView: ScrollView
    private var activeTab = 0

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.kb_bg))

        // Category strip
        val tabs = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(context.getColor(R.color.strip_bg))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40f).toInt())
        }
        categories.forEachIndexed { idx, cat ->
            val btn = TextView(context).apply {
                text = cat.icon
                textSize = 19f
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { selectCategory(idx) }
            }
            tabButtons.add(btn)
            tabs.addView(btn)
        }
        addView(tabs)

        // Scrollable emoji grid
        grid = GridLayout(context).apply {
            columnCount = 7
            val p = dp(4f).toInt()
            setPadding(p, p, p, p)
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            )
        }
        scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            addView(grid)
        }
        addView(scrollView)

        // Bottom ABC + Backspace bar matching keyboard feel
        val bottom = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val hp = dp(8f).toInt()
            val vp = dp(6f).toInt()
            setPadding(hp, vp, hp, vp)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48f).toInt())
        }

        val abcBtn = TextView(context).apply {
            text = "ABC"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(context.getColor(R.color.key_text))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.key_fn_bg))
                cornerRadius = dp(8f)
            }
            layoutParams = LayoutParams(dp(64f).toInt(), dp(36f).toInt())
            setOnClickListener { listener.onClose() }
        }
        bottom.addView(abcBtn)

        bottom.addView(View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        })

        val delBtn = TextView(context).apply {
            text = "⌫"
            textSize = 18f
            setTextColor(context.getColor(R.color.key_text))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.key_fn_bg))
                cornerRadius = dp(8f)
            }
            layoutParams = LayoutParams(dp(64f).toInt(), dp(36f).toInt())
            setOnClickListener { listener.onBackspace() }
        }
        bottom.addView(delBtn)
        addView(bottom)

        selectCategory(0)
    }

    private fun selectCategory(index: Int) {
        activeTab = index
        tabButtons.forEachIndexed { idx, tv ->
            tv.alpha = if (idx == index) 1.0f else 0.48f
            tv.background = if (idx == index) {
                GradientDrawable().apply {
                    setColor(context.getColor(R.color.accent_soft))
                    cornerRadius = dp(10f)
                }
            } else {
                null
            }
        }
        grid.removeAllViews()
        val cellH = dp(44f).toInt()
        for (emoji in categories[index].emojis) {
            val tv = TextView(context).apply {
                text = emoji
                textSize = 24f
                gravity = Gravity.CENTER
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = cellH
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
                setOnClickListener { listener.onEmojiSelected(emoji) }
            }
            grid.addView(tv)
        }
        scrollView.scrollTo(0, 0)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
