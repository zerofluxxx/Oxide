package com.oxide.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupWindow
import androidx.core.content.ContextCompat
import kotlin.math.min

/**
 * The Chromium-style three-dot menu: a compact card with an icon row for page
 * actions and a list of browser actions below it.
 */
class BrowserMenu(
    private val context: Context,
    private val callbacks: Callbacks,
    private val onDismissed: () -> Unit,
) {

    data class State(
        val hasPage: Boolean,
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val bookmarked: Boolean,
        val loading: Boolean,
        val desktopSite: Boolean,
    )

    interface Callbacks {
        fun onBack()
        fun onForward()
        fun onToggleBookmark()
        fun onReloadOrStop()
        fun onNewTab()
        fun onNewPrivateTab()
        fun onOpenHistory()
        fun onOpenBookmarks()
        fun onOpenDownloads()
        fun onOpenExtensions()
        fun onFindInPage()
        fun onToggleDesktopSite()
        fun onCopyLink()
        fun onShare()
        fun onOpenSettings()
    }

    private val content: View =
        LayoutInflater.from(context).inflate(R.layout.browser_popup_menu, null)

    private val popup = PopupWindow(
        content,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        true,
    )

    private val backButton: ImageButton = content.findViewById(R.id.menu_back)
    private val forwardButton: ImageButton = content.findViewById(R.id.menu_forward)
    private val bookmarkButton: ImageButton = content.findViewById(R.id.menu_bookmark)
    private val reloadButton: ImageButton = content.findViewById(R.id.menu_reload)
    private val newTabRow: View = content.findViewById(R.id.menu_new_tab)
    private val newPrivateTabRow: View = content.findViewById(R.id.menu_new_private_tab)
    private val historyRow: View = content.findViewById(R.id.menu_history)
    private val bookmarksRow: View = content.findViewById(R.id.menu_bookmarks)
    private val downloadsRow: View = content.findViewById(R.id.menu_downloads)
    private val extensionsRow: View = content.findViewById(R.id.menu_extensions)
    private val findRow: View = content.findViewById(R.id.menu_find)
    private val desktopRow: View = content.findViewById(R.id.menu_desktop)
    private val desktopCheck: ImageView = content.findViewById(R.id.menu_desktop_check)
    private val copyLinkRow: View = content.findViewById(R.id.menu_copy_link)
    private val shareRow: View = content.findViewById(R.id.menu_share)
    private val settingsRow: View = content.findViewById(R.id.menu_settings)

    init {
        content.clipToOutline = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = dp(14).toFloat()
        popup.animationStyle = R.style.BrowserMenuAnimation
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popup.setOnDismissListener { onDismissed() }

        bind(backButton) { callbacks.onBack() }
        bind(forwardButton) { callbacks.onForward() }
        bind(bookmarkButton) { callbacks.onToggleBookmark() }
        bind(reloadButton) { callbacks.onReloadOrStop() }
        bind(newTabRow) { callbacks.onNewTab() }
        bind(newPrivateTabRow) { callbacks.onNewPrivateTab() }
        bind(historyRow) { callbacks.onOpenHistory() }
        bind(bookmarksRow) { callbacks.onOpenBookmarks() }
        bind(downloadsRow) { callbacks.onOpenDownloads() }
        bind(extensionsRow) { callbacks.onOpenExtensions() }
        bind(findRow) { callbacks.onFindInPage() }
        bind(desktopRow) { callbacks.onToggleDesktopSite() }
        bind(copyLinkRow) { callbacks.onCopyLink() }
        bind(shareRow) { callbacks.onShare() }
        bind(settingsRow) { callbacks.onOpenSettings() }
    }

    fun show(anchor: View, state: State) {
        updateState(state)

        val metrics = context.resources.displayMetrics
        val margin = dp(8)
        val preferredWidth = context.resources.getDimensionPixelSize(R.dimen.browser_menu_width)
        val width = min(preferredWidth, metrics.widthPixels - margin * 2)
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val spaceBelow = metrics.heightPixels - (location[1] + anchor.height) - margin
        val height = content.measuredHeight.coerceAtMost(spaceBelow.coerceAtLeast(dp(160)))

        popup.width = width
        popup.height = height
        val xOffset = anchor.width - width - dp(4)
        try {
            popup.showAsDropDown(anchor, xOffset, margin)
        } catch (_: Exception) {
            onDismissed()
        }
    }

    fun updateState(state: State) {
        setButtonEnabled(backButton, state.hasPage && state.canGoBack)
        setButtonEnabled(forwardButton, state.hasPage && state.canGoForward)
        setButtonEnabled(bookmarkButton, state.hasPage)
        setButtonEnabled(reloadButton, state.hasPage)

        bookmarkButton.setImageResource(
            if (state.bookmarked) R.drawable.ic_star_filled else R.drawable.ic_star,
        )
        bookmarkButton.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                context,
                if (state.bookmarked) R.color.accent else R.color.text_primary,
            ),
        )

        reloadButton.setImageResource(
            if (state.loading) R.drawable.ic_stop else R.drawable.ic_refresh,
        )
        reloadButton.contentDescription = context.getString(
            if (state.loading) R.string.action_stop else R.string.action_reload,
        )

        setRowEnabled(findRow, state.hasPage)
        setRowEnabled(desktopRow, state.hasPage)
        setRowEnabled(copyLinkRow, state.hasPage)
        setRowEnabled(shareRow, state.hasPage)
        desktopCheck.visibility = if (state.desktopSite) View.VISIBLE else View.INVISIBLE
    }

    fun dismiss() {
        if (popup.isShowing) {
            popup.dismiss()
        }
    }

    private fun bind(view: View, action: () -> Unit) {
        view.setOnClickListener {
            dismiss()
            action()
        }
    }

    private fun setButtonEnabled(button: ImageButton, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    private fun setRowEnabled(row: View, enabled: Boolean) {
        row.isEnabled = enabled
        row.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val DISABLED_ALPHA = 0.38f
    }
}
