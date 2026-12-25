package com.oxide.browser

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import kotlin.math.min

/** Card-style dialog matching Oxide's dark palette. */
class OxideDialog(private val context: Context) {

    private val dialog = Dialog(context)
    private val titleView: TextView
    private val messageView: TextView
    private val contentContainer: LinearLayout
    private val buttonRow: LinearLayout
    private var onCancelListener: (() -> Unit)? = null
    private var onDismissListener: (() -> Unit)? = null

    init {
        val root = LayoutInflater.from(context).inflate(R.layout.dialog_oxide, null)
        titleView = root.findViewById(R.id.oxide_dialog_title)
        messageView = root.findViewById(R.id.oxide_dialog_message)
        contentContainer = root.findViewById(R.id.oxide_dialog_content)
        buttonRow = root.findViewById(R.id.oxide_dialog_buttons)

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnCancelListener { onCancelListener?.invoke() }
        dialog.setOnDismissListener { onDismissListener?.invoke() }
    }

    fun setTitle(@StringRes textRes: Int): OxideDialog = setTitle(context.getString(textRes))

    fun setTitle(text: CharSequence): OxideDialog {
        titleView.text = text
        return this
    }

    fun setMessage(@StringRes textRes: Int): OxideDialog = setMessage(context.getString(textRes))

    fun setMessage(text: CharSequence): OxideDialog {
        messageView.text = text
        messageView.visibility = View.VISIBLE
        return this
    }

    fun setView(view: View): OxideDialog {
        contentContainer.removeAllViews()
        contentContainer.addView(view)
        contentContainer.visibility = View.VISIBLE
        return this
    }

    fun setPositiveButton(
        @StringRes textRes: Int,
        destructive: Boolean = false,
        dismissOnClick: Boolean = true,
        action: () -> Unit = {},
    ): OxideDialog = addButton(textRes, destructive, dismissOnClick, action)

    fun setNegativeButton(
        @StringRes textRes: Int,
        action: () -> Unit = {},
    ): OxideDialog = addButton(textRes, destructive = false, dismissOnClick = true, action)

    fun setOnCancelListener(listener: () -> Unit): OxideDialog {
        onCancelListener = listener
        return this
    }

    fun setOnDismissListener(listener: () -> Unit): OxideDialog {
        onDismissListener = listener
        return this
    }

    fun show() {
        dialog.show()
        val metrics = context.resources.displayMetrics
        val width = min((metrics.widthPixels * 0.92f).toInt(), dp(400))
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun dismiss() {
        dialog.dismiss()
    }

    private fun addButton(
        @StringRes textRes: Int,
        destructive: Boolean,
        dismissOnClick: Boolean,
        action: () -> Unit,
    ): OxideDialog {
        val button = TextView(context)
        button.setText(textRes)
        button.gravity = android.view.Gravity.CENTER
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        button.typeface = Typeface.DEFAULT_BOLD
        button.setTextColor(
            ContextCompat.getColor(
                context,
                if (destructive) R.color.danger else R.color.glass_teal,
            ),
        )
        button.minWidth = dp(64)
        button.setPadding(dp(12), dp(10), dp(12), dp(10))
        button.isClickable = true
        button.isFocusable = true
        button.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginStart = dp(4)
        }
        val value = TypedValue()
        context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            value,
            true,
        )
        if (value.resourceId != 0) {
            button.setBackgroundResource(value.resourceId)
        }
        button.setOnClickListener {
            action()
            if (dismissOnClick) {
                dismiss()
            }
        }
        buttonRow.addView(button)
        return this
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
