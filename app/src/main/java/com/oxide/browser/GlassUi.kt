package com.oxide.browser

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/** Shared glass chrome for Settings, Extensions, Downloads, Bookmarks and History. */
internal object GlassUi {

    fun setupWindow(activity: Activity, root: View) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    fun bindHeader(
        header: View,
        title: CharSequence,
        onBack: () -> Unit,
        @StringRes actionDescription: Int? = null,
        @DrawableRes actionIcon: Int? = null,
        onAction: (() -> Unit)? = null,
    ) {
        header.findViewById<TextView>(R.id.glass_header_title).text = title
        header.findViewById<View>(R.id.glass_header_back).setOnClickListener { onBack() }
        val action = header.findViewById<ImageButton>(R.id.glass_header_action)
        if (actionIcon != null && onAction != null) {
            action.setImageResource(actionIcon)
            if (actionDescription != null) {
                action.contentDescription = header.context.getString(actionDescription)
            }
            action.visibility = View.VISIBLE
            action.setOnClickListener { onAction() }
        } else {
            action.visibility = View.GONE
            action.setOnClickListener(null)
        }
    }

    fun card(context: Context, flat: Boolean = false): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(
                context,
                if (flat) R.drawable.bg_glass_row else R.drawable.bg_glass_card,
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(context, 16), 0, dp(context, 16), dp(context, 10))
            }
        }

    fun row(context: Context, clickable: Boolean = false): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 64)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            if (clickable) {
                isClickable = true
                isFocusable = true
                val value = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                if (value.resourceId != 0) {
                    setBackgroundResource(value.resourceId)
                }
            }
        }

    fun iconBadge(context: Context, @DrawableRes iconRes: Int): ImageView =
        badge(context, iconRes = iconRes) as ImageView

    fun badge(
        context: Context,
        letter: CharSequence? = null,
        @DrawableRes iconRes: Int? = null,
        drawable: Drawable? = null,
    ): View {
        val size = dp(context, 44)
        val params = LinearLayout.LayoutParams(size, size).apply {
            marginEnd = dp(context, 12)
        }
        return if (letter != null) {
            TextView(context).apply {
                text = letter
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTextColor(color(context, R.color.glass_teal))
                background = ContextCompat.getDrawable(context, R.drawable.bg_glass_badge)
                layoutParams = params
            }
        } else {
            ImageView(context).apply {
                when {
                    drawable != null -> setImageDrawable(drawable)
                    iconRes != null -> setImageResource(iconRes)
                }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                imageTintList = if (drawable != null) {
                    null
                } else {
                    ColorStateList.valueOf(color(context, R.color.glass_teal))
                }
                setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10))
                background = ContextCompat.getDrawable(context, R.drawable.bg_glass_badge)
                layoutParams = params
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
    }

    fun textColumn(
        context: Context,
        title: CharSequence,
        subtitle: CharSequence? = null,
        subtitleColor: Int = color(context, R.color.glass_text_secondary),
        titleMaxLines: Int = 1,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        addView(
            TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(color(context, R.color.glass_text_primary))
                maxLines = titleMaxLines
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
        )
        if (!subtitle.isNullOrEmpty()) {
            addView(
                TextView(context).apply {
                    text = subtitle
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(subtitleColor)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(context, 2), 0, 0)
                },
            )
        }
    }

    fun toggle(context: Context, checked: Boolean): Switch =
        Switch(context).apply {
            showText = false
            isChecked = checked
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(color(context, R.color.glass_teal), color(context, R.color.glass_switch_track_off)),
            )
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    color(context, R.color.glass_switch_thumb_on),
                    color(context, R.color.glass_switch_thumb_off),
                ),
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(context, 12) }
        }

    fun chevron(context: Context): ImageView =
        ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(color(context, R.color.glass_text_secondary))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)).apply {
                marginStart = dp(context, 4)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    fun divider(context: Context): View =
        View(context).apply {
            setBackgroundColor(color(context, R.color.glass_divider))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(context, 1),
            ).apply { marginStart = dp(context, 16) }
        }

    fun sectionHeader(context: Context, title: CharSequence): TextView =
        TextView(context).apply {
            text = title.toString().uppercase()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setTextColor(color(context, R.color.glass_text_secondary))
            setPadding(dp(context, 28), dp(context, 18), dp(context, 16), dp(context, 8))
        }

    fun chip(context: Context, label: CharSequence, selected: Boolean): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(context, R.color.glass_text_primary))
            setPadding(dp(context, 20), dp(context, 9), dp(context, 20), dp(context, 9))
            background = ContextCompat.getDrawable(
                context,
                if (selected) R.drawable.bg_glass_chip_active else R.drawable.bg_glass_chip,
            )
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(context, 8) }
        }

    fun chipRow(context: Context): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

    fun emptyState(
        context: Context,
        text: CharSequence,
        @DrawableRes iconRes: Int = R.drawable.ic_globe,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(context, 32), dp(context, 48), dp(context, 32), dp(context, 48))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT,
        )
        addView(
            ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(color(context, R.color.glass_teal))
                layoutParams = LinearLayout.LayoutParams(dp(context, 40), dp(context, 40)).apply {
                    bottomMargin = dp(context, 12)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
        )
        addView(
            TextView(context).apply {
                this.text = text
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(color(context, R.color.glass_text_secondary))
            },
        )
    }

    fun actionButton(
        context: Context,
        text: CharSequence,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color(context, if (destructive) R.color.danger else R.color.glass_teal))
        setPadding(dp(context, 8), dp(context, 12), dp(context, 8), dp(context, 12))
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val value = TypedValue()
        context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            value,
            true,
        )
        if (value.resourceId != 0) {
            setBackgroundResource(value.resourceId)
        }
        setOnClickListener { onClick() }
    }

    fun color(context: Context, resId: Int): Int = ContextCompat.getColor(context, resId)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
