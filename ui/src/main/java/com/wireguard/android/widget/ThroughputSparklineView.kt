/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.wireguard.android.R

/**
 * Compact throughput history for the tunnel status card.
 *
 * Holds the last [capacity] samples (one per stats poll, ~1 s) of download and upload
 * bits/s. Download is drawn as a filled area, upload as a line on top, both scaled to the
 * shared maximum so they are comparable. Decorative: the numbers are in the stat tiles.
 */
class ThroughputSparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val capacity = 60
    private val down = DoubleArray(capacity)
    private val up = DoubleArray(capacity)
    private var count = 0
    private var head = 0 // index of the next write

    private val density = resources.displayMetrics.density
    private val downColor = ContextCompat.getColor(context, R.color.throughput_down)
    private val upColor = ContextCompat.getColor(context, R.color.throughput_up)

    private val downFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(downColor, 0x33)
    }
    private val downStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeJoin = Paint.Join.ROUND
        color = downColor
    }
    private val upStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeJoin = Paint.Join.ROUND
        color = upColor
    }
    private val baseline = Paint().apply {
        strokeWidth = 1f * density
        color = ContextCompat.getColor(context, R.color.scitra_outline_variant)
    }
    private val path = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun push(downBitsPerSec: Double, upBitsPerSec: Double) {
        down[head] = downBitsPerSec.coerceAtLeast(0.0)
        up[head] = upBitsPerSec.coerceAtLeast(0.0)
        head = (head + 1) % capacity
        if (count < capacity) count++
        invalidate()
    }

    fun clear() {
        count = 0
        head = 0
        invalidate()
    }

    /** i-th oldest sample (0 = oldest). */
    private fun at(values: DoubleArray, i: Int): Double =
        values[(head - count + i + capacity) % capacity]

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (width - paddingLeft - paddingRight).toFloat()
        val h = (height - paddingTop - paddingBottom).toFloat()
        if (w <= 0f || h <= 0f) return
        val left = paddingLeft.toFloat()
        val bottom = paddingTop + h
        canvas.drawLine(left, bottom, left + w, bottom, baseline)
        if (count < 2) return

        var max = 0.0
        for (i in 0 until count) max = maxOf(max, at(down, i), at(up, i))
        if (max <= 0.0) return

        // Fixed x-scale (capacity slots), newest sample at the right edge.
        val step = w / (capacity - 1)
        val startX = left + w - step * (count - 1)
        val topPad = downStroke.strokeWidth
        fun y(v: Double) = (bottom - (v / max) * (h - topPad)).toFloat()

        path.reset()
        path.moveTo(startX, bottom)
        for (i in 0 until count) path.lineTo(startX + step * i, y(at(down, i)))
        path.lineTo(startX + step * (count - 1), bottom)
        path.close()
        canvas.drawPath(path, downFill)

        path.reset()
        for (i in 0 until count) {
            val x = startX + step * i
            if (i == 0) path.moveTo(x, y(at(down, i))) else path.lineTo(x, y(at(down, i)))
        }
        canvas.drawPath(path, downStroke)

        path.reset()
        for (i in 0 until count) {
            val x = startX + step * i
            if (i == 0) path.moveTo(x, y(at(up, i))) else path.lineTo(x, y(at(up, i)))
        }
        canvas.drawPath(path, upStroke)
    }
}
