package com.oxide.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/** Search-engine dropdown opened from the icon inside the search bar. */
class SearchEngineMenu(
    private val context: Context,
    private val onSelected: (SearchEngine) -> Unit,
    private val onDismissed: () -> Unit,
) {

    private val rows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
    }

    private val content = ScrollView(context).apply {
        background = ContextCompat.getDrawable(context, R.drawable.bg_browser_menu)
        clipToOutline = true
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            rows,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val popup = PopupWindow(
        content,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        true,
    )

    init {
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = dp(14).toFloat()
        popup.animationStyle = R.style.BrowserMenuAnimation
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popup.setOnDismissListener { onDismissed() }
    }

    fun show(anchor: View, engines: List<SearchEngine>, selected: SearchEngine) {
        rows.removeAllViews()
        for (engine in engines) {
            rows.addView(buildRow(engine, engine.id == selected.id))
        }

        val metrics = context.resources.displayMetrics
        val margin = dp(8)
        val preferredWidth = context.resources.getDimensionPixelSize(R.dimen.browser_menu_width)
        val maxWidth = metrics.widthPixels - margin * 2
        val width = min(preferredWidth, maxWidth).let { base ->
            if (anchor.width > 0) min(base, anchor.width) else base
        }

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val below = metrics.heightPixels - (location[1] + anchor.height) - margin
        val above = location[1] - margin
        val maxHeight = max(below, above).coerceIn(dp(48), dp(320))
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )

        popup.width = width
        popup.height = content.measuredHeight
        try {
            if (below >= content.measuredHeight || below >= above) {
                popup.showAsDropDown(anchor, 0, margin)
            } else {
                popup.showAsDropDown(
                    anchor,
                    0,
                    -(anchor.height + content.measuredHeight + margin),
                )
            }
        } catch (_: Exception) {
            onDismissed()
        }
    }

    fun dismiss() {
        if (popup.isShowing) {
            popup.dismiss()
        }
    }

    private fun buildRow(engine: SearchEngine, selected: Boolean): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            val value = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
            if (value.resourceId != 0) {
                setBackgroundResource(value.resourceId)
            }
        }

        val icon = ImageView(context).apply {
            val size = dp(24)
            layoutParams = LinearLayout.LayoutParams(size, size)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            imageTintList = ContextCompat.getColorStateList(context, R.color.icon_tint)
        }
        val iconRes = engine.iconRes
        if (iconRes != null) {
            icon.setImageResource(iconRes)
        } else {
            FaviconLoader.load(
                icon,
                engine.searchUrl,
                false,
                R.drawable.ic_globe,
                monochrome = true,
            )
        }
        row.addView(icon)

        val label = TextView(context).apply {
            text = engine.label(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                marginStart = dp(14)
            }
        }
        row.addView(label)

        if (selected) {
            val check = ImageView(context).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.accent),
                )
                val size = dp(20)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = dp(12)
                }
            }
            row.addView(check)
        }

        row.setOnClickListener {
            onSelected(engine)
            dismiss()
        }
        return row
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
