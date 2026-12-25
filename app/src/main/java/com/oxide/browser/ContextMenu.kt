package com.oxide.browser

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import kotlin.math.min

/** Glass context menu shown for a long press on page content. */
class ContextMenu(
    private val context: Context,
    private val onDismissed: (ContextMenu) -> Unit,
) {
    data class Action(
        @DrawableRes val iconRes: Int,
        @StringRes val labelRes: Int,
        val onClick: () -> Unit,
    )

    data class Section(val actions: List<Action>)

    private val content: GlassSheetScrollView =
        LayoutInflater.from(context).inflate(R.layout.view_context_menu, null)
            as GlassSheetScrollView
    private val header: TextView = content.findViewById(R.id.context_menu_header)
    private val actions: LinearLayout = content.findViewById(R.id.context_menu_actions)

    private val popup = PopupWindow(
        content,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        true,
    )

    private val scrimView = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.glass_scrim))
        isClickable = true
    }

    private val scrim = PopupWindow(
        scrimView,
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
        true,
    )

    init {
        content.clipToOutline = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = dp(8).toFloat()
        scrim.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        if (animationsEnabled()) {
            popup.animationStyle = R.style.GlassSheetAnimation
            scrim.animationStyle = R.style.GlassScrimAnimation
        }
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popup.setOnDismissListener {
            scrim.dismiss()
            onDismissed(this)
        }
        scrim.isOutsideTouchable = false
        scrimView.setOnClickListener { dismiss() }
    }

    fun show(anchor: View, headerUrl: String, sections: List<Section>) {
        actions.removeAllViews()
        val visibleSections = sections.filter { it.actions.isNotEmpty() }
        if (visibleSections.isEmpty()) {
            onDismissed(this)
            return
        }

        header.text = headerUrl
        val showHeader = headerUrl.isNotBlank()
        header.visibility = if (showHeader) View.VISIBLE else View.GONE
        content.findViewById<View>(R.id.context_menu_divider).visibility =
            if (showHeader) View.VISIBLE else View.GONE

        visibleSections.forEachIndexed { index, section ->
            if (index > 0) {
                val divider = View(context).apply {
                    setBackgroundColor(ContextCompat.getColor(context, R.color.glass_divider))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply {
                        marginStart = dp(20)
                        marginEnd = dp(20)
                    }
                }
                actions.addView(divider)
            }
            for (action in section.actions) {
                val row = LayoutInflater.from(context)
                    .inflate(R.layout.item_context_menu_action, actions, false)
                row.findViewById<ImageView>(R.id.context_action_icon)
                    .setImageResource(action.iconRes)
                val label = row.findViewById<TextView>(R.id.context_action_label)
                label.setText(action.labelRes)
                row.setOnClickListener {
                    dismiss()
                    action.onClick()
                }
                actions.addView(row)
            }
        }

        val metrics = context.resources.displayMetrics
        val margin = dp(8)
        val width = metrics.widthPixels - margin * 2
        val maxHeight = min((metrics.heightPixels * 0.82f).toInt(), metrics.heightPixels - margin)
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        popup.width = width
        popup.height = content.measuredHeight
        try {
            scrim.showAtLocation(anchor.rootView, Gravity.FILL, 0, 0)
            popup.showAtLocation(
                anchor.rootView,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                0,
                0,
            )
        } catch (_: Exception) {
            popup.dismiss()
            scrim.dismiss()
            onDismissed(this)
        }
    }

    fun dismiss() {
        if (popup.isShowing) {
            popup.dismiss()
        } else if (scrim.isShowing) {
            scrim.dismiss()
        }
    }

    private fun animationsEnabled(): Boolean =
        ValueAnimator.areAnimatorsEnabled() &&
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
