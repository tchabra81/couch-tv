package com.tchabra.couchtv.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.widget.ScrollView

/**
 * A ScrollView that leaves scrolling to its owner: Home scrolls row by row as the
 * remote moves, instead of nudging just enough to show the focused card.
 */
class HomeScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ScrollView(context, attrs) {
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?): Int = 0
}
