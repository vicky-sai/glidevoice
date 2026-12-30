package com.glidevoice.keyboard

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Ultra-lightweight continuous-scroll native Unicode emoji picker (~500 emojis, 7 categories).
 * Scrolling past the end of any section flows seamlessly into the next section while updating
 * the active category tab highlight automatically. Tapping a tab jumps straight to that section.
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

    private data class Category(val icon: String, val title: String, val emojis: List<String>)

    private val categories = listOf(
        Category(
            "😊", "Smileys",
            listOf(
                "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
                "🙂", "🙃", "🫠", "😉", "😊", "😇", "🥰", "😍",
                "🤩", "😘", "😗", "☺️", "😚", "😙", "🥲", "😋",
                "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🫢",
                "🫣", "🤫", "🤔", "🫡", "🤐", "🤨", "😐", "😑",
                "😶", "🫥", "😏", "😒", "🙄", "😬", "🤥", "😌",
                "😔", "😪", "🤤", "😴", "😷", "🤒", "🤕", "🤢",
                "🤮", "🤧", "🥵", "🥶", "🥴", "😵", "🤯", "🤠",
                "🥳", "🥸", "😎", "🤓", "🧐", "😕", "🫤", "😟",
                "🙁", "☹️", "😮", "😯", "😲", "😳", "🥺", "🥹",
                "😦", "😧", "😨", "😰", "😥", "😢", "😭", "😱",
                "😖", "😣", "😞", "😓", "😩", "😫", "🥱", "😤",
                "😡", "😠", "🤬", "😈", "👿", "💀", "💩", "🤡"
            )
        ),
        Category(
            "👍", "Hands & People",
            listOf(
                "👋", "🤚", "🖐️", "✋", "🖖", "🫱", "🫲", "👌",
                "🤌", "🤏", "✌️", "🤞", "🫰", "🤟", "🤘", "🤙",
                "👈", "👉", "👆", "🖕", "👇", "☝️", "🫵", "👍",
                "👎", "✊", "👊", "🤛", "🤜", "👏", "🙌", "🫶",
                "👐", "🤲", "🤝", "🙏", "✍️", "💅", "🤳", "💪",
                "🦵", "🦶", "👂", "👃", "🧠", "👀", "👁️", "👅",
                "👄", "👶", "🧒", "👦", "👧", "🧑", "👨", "👩",
                "🧔", "👵", "👴", "🤦", "🤷", "🙋", "🙆", "🙅",
                "🙇", "💃", "🕺", "🏃", "🚶", "🧘"
            )
        ),
        Category(
            "❤️", "Hearts & Mood",
            listOf(
                "❤️", "🩷", "🧡", "💛", "💚", "💙", "🩵", "💜",
                "🤎", "🖤", "🩶", "🤍", "💔", "❤️‍🔥", "❤️‍🩹", "❣️",
                "💕", "💞", "💓", "💗", "💖", "💘", "💝", "💟",
                "💋", "💯", "💢", "💥", "💫", "💦", "💨", "🕳️",
                "💬", "👁️‍🗨️", "🗨️", "🗯️", "💭", "💤", "✨", "🌟",
                "⭐", "🔥", "⚡", "🌈", "☀️", "🌙", "💎", "👑",
                "🎶", "🎵", "🔔", "📣", "💡", "🔑", "🧿", "🎉"
            )
        ),
        Category(
            "🐾", "Animals & Nature",
            listOf(
                "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼",
                "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🙈",
                "🙉", "🙊", "🐔", "🐧", "🐦", "🐤", "🦅", "🦉",
                "🦚", "🦜", "🐢", "🐍", "🐬", "🐳", "🦈", "🐠",
                "🦋", "🐝", "🐞", "🌸", "🌺", "🌻", "🌹", "🌷",
                "🌼", "💐", "🌿", "🍀", "🍁", "🍂", "🌴", "🌳",
                "🌲", "🌵", "🌾", "🌊", "⛅", "🌧️", "⛈️", "❄️"
            )
        ),
        Category(
            "🍕", "Food & Drink",
            listOf(
                "🍎", "🍏", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓",
                "🫐", "🥭", "🍍", "🥥", "🥝", "🍅", "🥑", "🥦",
                "🌽", "🥕", "🌶️", "🧄", "🧅", "🥔", "🍞", "🥐",
                "🧀", "🥚", "🍳", "🥞", "🍕", "🍔", "🍟", "🌭",
                "🥪", "🌮", "🌯", "🥗", "🍜", "🍝", "🍛", "🍚",
                "🍱", "🍣", "🍤", "🍦", "🍨", "🍩", "🍪", "🎂",
                "🍰", "🧁", "🍫", "🍬", "🍿", "☕", "🍵", "🧃",
                "🥤", "🧋", "🍺", "🍻", "🥂", "🍷", "🍹"
            )
        ),
        Category(
            "🚀", "Travel & Activities",
            listOf(
                "⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏏", "🏓",
                "🏸", "🥊", "🎮", "🕹️", "🎲", "🎯", "🎳", "♟️",
                "🎭", "🎨", "🎬", "🎤", "🎧", "🎸", "🎹", "🥁",
                "🏆", "🥇", "🥈", "🥉", "🏅", "🎖️", "🎫", "🎁",
                "🎈", "🎊", "🪅", "🪔", "🚗", "🚕", "🚌", "🏎️",
                "🏍️", "🚲", "🚂", "✈️", "🛫", "🚀", "🛸", "⛵",
                "🏠", "🏢", "🏥", "🏫", "🛕", "🕌", "⛪", "🏖️",
                "🏔️", "🏕️", "🗺️", "🧭", "⏰", "⏳", "📅"
            )
        ),
        Category(
            "💡", "Objects & Symbols",
            listOf(
                "📱", "📲", "💻", "⌨️", "🖥️", "🖨️", "🖱️", "📷",
                "📸", "📹", "🎥", "📞", "☎️", "📺", "📻", "🔋",
                "🔌", "💰", "💵", "💳", "💸", "📈", "📊", "📦",
                "✉️", "📧", "📝", "📄", "📚", "📖", "✏️", "🖊️",
                "📎", "📌", "📍", "✂️", "🔒", "🔓", "🛡️", "🔧",
                "⚙️", "💊", "🩺", "🧹", "🛒", "🛍️", "👓", "🕶️",
                "✅", "☑️", "✔️", "❌", "❎", "➕", "➖", "✖️",
                "➗", "❗", "❓", "‼️", "⁉️", "🔴", "🟠", "🟡",
                "🟢", "🔵", "🟣", "⚫", "⚪", "➡️", "⬅️", "⬆️",
                "⬇️", "🔄", "♻️", "ℹ️", "🆕", "🆓", "🆗"
            )
        )
    )

    private val tabButtons = ArrayList<TextView>(categories.size)
    private val sectionHeaders = ArrayList<View>(categories.size)
    private val scrollView: ScrollView
    private var activeTab = -1
    private var isProgrammaticScroll = false

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.kb_bg))

        // Compact 7-tab category bar
        val tabs = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(context.getColor(R.color.strip_bg))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(38f).toInt())
        }
        categories.forEachIndexed { idx, cat ->
            val btn = TextView(context).apply {
                text = cat.icon
                textSize = 16.5f
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { jumpToCategory(idx) }
            }
            tabButtons.add(btn)
            tabs.addView(btn)
        }
        addView(tabs)

        // Single continuous vertical container holding all categories back-to-back
        val listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            val hp = dp(4f).toInt()
            setPadding(hp, 0, hp, dp(8f).toInt())
        }

        val cellH = dp(43f).toInt()
        categories.forEach { cat ->
            val header = TextView(context).apply {
                text = cat.title.uppercase()
                textSize = 11f
                letterSpacing = 0.06f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(context.getColor(R.color.text_secondary))
                setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(3f).toInt())
            }
            sectionHeaders.add(header)
            listContainer.addView(header)

            val grid = GridLayout(context).apply {
                columnCount = 7
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            for (emoji in cat.emojis) {
                val tv = TextView(context).apply {
                    text = emoji
                    textSize = 23f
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
            listContainer.addView(grid)
        }

        scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listContainer)
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                if (!isProgrammaticScroll) {
                    updateActiveTabForScroll(scrollY)
                }
            }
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

        highlightTab(0)
    }

    private fun jumpToCategory(index: Int) {
        val target = sectionHeaders.getOrNull(index) ?: return
        highlightTab(index)
        isProgrammaticScroll = true
        scrollView.smoothScrollTo(0, target.top)
        scrollView.postDelayed({ isProgrammaticScroll = false }, 350L)
    }

    private fun updateActiveTabForScroll(scrollY: Int) {
        val probe = scrollY + dp(24f).toInt()
        var current = 0
        for (i in sectionHeaders.indices) {
            if (sectionHeaders[i].top <= probe) {
                current = i
            } else {
                break
            }
        }
        if (current != activeTab) {
            highlightTab(current)
        }
    }

    private fun highlightTab(index: Int) {
        activeTab = index
        tabButtons.forEachIndexed { idx, tv ->
            tv.alpha = if (idx == index) 1.0f else 0.45f
            tv.background = if (idx == index) {
                GradientDrawable().apply {
                    setColor(context.getColor(R.color.accent_soft))
                    cornerRadius = dp(8f)
                }
            } else {
                null
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
