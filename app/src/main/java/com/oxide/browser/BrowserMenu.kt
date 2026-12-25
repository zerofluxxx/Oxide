package com.oxide.browser

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.PopupWindow
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Glass bottom sheet for page and browser actions. */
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

    private val content: GlassSheetScrollView =
        LayoutInflater.from(context).inflate(R.layout.browser_popup_menu, null)
            as GlassSheetScrollView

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

    private val dragHandle: View = content.findViewById(R.id.menu_drag_handle)
    private val actionRow: View = content.findViewById(R.id.menu_action_row)
    private val backAction: View = content.findViewById(R.id.menu_back)
    private val forwardAction: View = content.findViewById(R.id.menu_forward)
    private val shareAction: View = content.findViewById(R.id.menu_share_action)
    private val reloadAction: View = content.findViewById(R.id.menu_reload)
    private val reloadIcon: ImageView = content.findViewById(R.id.menu_reload_icon)
    private val bookmarkRow: View = content.findViewById(R.id.menu_bookmark_toggle)
    private val bookmarkIcon: ImageView = content.findViewById(R.id.menu_bookmark_icon)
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
    private val settingsRow: View = content.findViewById(R.id.menu_settings)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private var velocityTracker: VelocityTracker? = null
    private var settleAnimator: ValueAnimator? = null
    private var dragArmed = false
    private var dragActive = false
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragBaseTranslation = 0f
    private var dragStartTime = 0L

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
            onDismissed()
        }
        scrim.isOutsideTouchable = false
        scrimView.setOnClickListener { dismiss() }

        dragHandle.isClickable = true
        actionRow.isClickable = true
        dragHandle.setOnTouchListener { v, e -> onTouch(v, e, pressScale = false) }
        actionRow.setOnTouchListener { v, e -> onTouch(v, e, pressScale = false) }
        content.setOnTouchListener { v, e -> onTouch(v, e, pressScale = false) }

        bind(backAction) { callbacks.onBack() }
        bind(forwardAction) { callbacks.onForward() }
        bind(shareAction) { callbacks.onShare() }
        bind(reloadAction) { callbacks.onReloadOrStop() }
        bind(bookmarkRow) { callbacks.onToggleBookmark() }
        bind(newTabRow) { callbacks.onNewTab() }
        bind(newPrivateTabRow) { callbacks.onNewPrivateTab() }
        bind(historyRow) { callbacks.onOpenHistory() }
        bind(bookmarksRow) { callbacks.onOpenBookmarks() }
        bind(downloadsRow) { callbacks.onOpenDownloads() }
        bind(extensionsRow) { callbacks.onOpenExtensions() }
        bind(findRow) { callbacks.onFindInPage() }
        bind(desktopRow) { callbacks.onToggleDesktopSite() }
        bind(copyLinkRow) { callbacks.onCopyLink() }
        bind(settingsRow) { callbacks.onOpenSettings() }
    }

    fun show(anchor: View, state: State) {
        updateState(state)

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
            onDismissed()
        }
    }

    fun updateState(state: State) {
        setItemEnabled(backAction, state.hasPage && state.canGoBack)
        setItemEnabled(forwardAction, state.hasPage && state.canGoForward)
        setItemEnabled(shareAction, state.hasPage)
        setItemEnabled(reloadAction, state.hasPage)
        setItemEnabled(bookmarkRow, state.hasPage)

        bookmarkIcon.setImageResource(
            if (state.bookmarked) R.drawable.ic_star_filled else R.drawable.ic_star,
        )
        bookmarkIcon.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                context,
                if (state.bookmarked) R.color.glass_teal else R.color.glass_text_primary,
            ),
        )

        reloadIcon.setImageResource(
            if (state.loading) R.drawable.ic_stop else R.drawable.ic_refresh,
        )
        reloadAction.contentDescription = context.getString(
            if (state.loading) R.string.action_stop else R.string.action_reload,
        )

        setItemEnabled(findRow, state.hasPage)
        setItemEnabled(desktopRow, state.hasPage)
        setItemEnabled(copyLinkRow, state.hasPage)
        desktopCheck.visibility = if (state.desktopSite) View.VISIBLE else View.INVISIBLE
    }

    fun dismiss() {
        settleAnimator?.cancel()
        if (popup.isShowing) {
            popup.dismiss()
        } else if (scrim.isShowing) {
            scrim.dismiss()
        }
    }

    private fun bind(view: View, action: () -> Unit) {
        view.setOnTouchListener { v, event -> onTouch(v, event, pressScale = true) }
        view.setOnClickListener {
            dismiss()
            action()
        }
    }

    private fun onTouch(view: View, event: MotionEvent, pressScale: Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settleAnimator?.cancel()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                dragStartX = event.rawX
                dragStartY = event.rawY
                dragBaseTranslation = content.translationY
                dragStartTime = SystemClock.uptimeMillis()
                dragArmed = content.scrollY <= 0 && event.pointerCount == 1
                dragActive = false
                if (pressScale && animationsEnabled()) {
                    scale(view, PRESSED_SCALE, PRESS_DURATION_MS)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                if (event.pointerCount > 1) {
                    dragArmed = false
                    if (dragActive) {
                        content.requestDisallowInterceptTouchEvent(false)
                        settle(dismiss = false)
                    }
                    return false
                }
                val dy = event.rawY - dragStartY
                val dx = event.rawX - dragStartX
                if (!dragActive && dragArmed && dy > touchSlop && dy > abs(dx)) {
                    dragActive = true
                    content.requestDisallowInterceptTouchEvent(true)
                    if (pressScale) scale(view, 1f, 0L)
                }
                if (dragActive) {
                    content.translationY = max(0f, dragBaseTranslation + dy)
                    syncScrim()
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                content.requestDisallowInterceptTouchEvent(false)
                val wasDragging = dragActive
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.getYVelocity() ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null
                if (wasDragging) {
                    val shouldDismiss = content.translationY > popup.height * DISMISS_THRESHOLD ||
                        (velocityY > minFlingVelocity &&
                            SystemClock.uptimeMillis() - dragStartTime <= FLICK_WINDOW_MS &&
                            content.translationY > 0f)
                    settle(dismiss = shouldDismiss)
                    return true
                }
                if (pressScale && animationsEnabled()) {
                    scale(view, 1f, RELEASE_DURATION_MS)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                content.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.recycle()
                velocityTracker = null
                if (dragActive) {
                    settle(dismiss = false)
                    return true
                }
                if (pressScale) scale(view, 1f, 0L)
            }
        }
        return false
    }

    private fun syncScrim() {
        val progress = (content.translationY / popup.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        scrimView.alpha = 1f - progress
    }

    private fun settle(dismiss: Boolean) {
        dragActive = false
        val targetY = if (dismiss) popup.height.toFloat() else 0f
        val targetScrimAlpha = if (dismiss) 0f else 1f
        if (!animationsEnabled()) {
            content.translationY = targetY
            scrimView.alpha = targetScrimAlpha
            if (dismiss) dismiss()
            return
        }
        settleAnimator?.cancel()
        settleAnimator = ValueAnimator.ofFloat(content.translationY, targetY).apply {
            duration = SETTLE_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val value = it.animatedValue as Float
                content.translationY = value
                scrimView.alpha = 1f - (value / popup.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    settleAnimator = null
                    if (dismiss) dismiss()
                }
            })
            start()
        }
    }

    private fun scale(view: View, value: Float, durationMs: Long) {
        view.animate().scaleX(value).scaleY(value).setDuration(durationMs).start()
    }

    private fun animationsEnabled(): Boolean =
        ValueAnimator.areAnimatorsEnabled() &&
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f

    private fun setItemEnabled(item: View, enabled: Boolean) {
        item.isEnabled = enabled
        item.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val DISABLED_ALPHA = 0.38f
        const val PRESSED_SCALE = 0.96f
        const val PRESS_DURATION_MS = 150L
        const val RELEASE_DURATION_MS = 150L
        const val SETTLE_DURATION_MS = 180L
        const val DISMISS_THRESHOLD = 0.25f
        const val FLICK_WINDOW_MS = 300L
    }
}
