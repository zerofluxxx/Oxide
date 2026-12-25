package com.oxide.browser

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView

/** Lets downward gestures at scroll top reach the sheet's drag listener instead of scrolling. */
class GlassSheetScrollView(context: Context, attrs: AttributeSet? = null) :
    ScrollView(context, attrs) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> downY = ev.y
            MotionEvent.ACTION_MOVE -> {
                if (scrollY <= 0 && ev.y - downY > touchSlop) return false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }
}
