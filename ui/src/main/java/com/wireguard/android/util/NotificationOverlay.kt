/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import com.wireguard.android.R
import kotlin.math.abs

/** Everything needed to show a notification, so it can also be shown again on another screen. */
internal class NotificationMessage(
    val text: CharSequence,
    val type: ScitraNotify.Type,
    val title: CharSequence?,
    val duration: ScitraNotify.Duration,
    val actionText: CharSequence?,
    val onAction: (() -> Unit)?
)

/** How long a message stays up: its [duration], or longer when the text takes longer to read. */
internal fun notificationMillis(duration: ScitraNotify.Duration, textLength: Int): Long {
    if (duration == ScitraNotify.Duration.INDEFINITE) return duration.millis
    val readingMillis = READING_BASE_MILLIS + textLength * READING_MILLIS_PER_CHAR
    return readingMillis.coerceIn(duration.millis, MAX_MILLIS)
}

private const val READING_BASE_MILLIS = 1500L
private const val READING_MILLIS_PER_CHAR = 55L
private const val MAX_MILLIS = 10_000L

/**
 * Transparent layer over a window's content that shows one notification at a time. It keeps the
 * notification above the keyboard and above the button bar of whichever screen is visible, also
 * when those change while the notification is up. Touches outside the notification pass through.
 */
internal class NotificationOverlay(val host: ViewGroup) : ViewTreeObserver.OnGlobalLayoutListener {
    private val context = host.context
    private val density = context.resources.displayMetrics.density
    private val layer = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val dismissTask = Runnable { dismiss() }
    private var card: View? = null
    private var millis = 0L

    var message: NotificationMessage? = null
        private set

    val isAttached get() = layer.parent != null

    init {
        updatePosition(animate = false)
        host.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        host.viewTreeObserver.addOnGlobalLayoutListener(this)
        ViewCompat.setOnApplyWindowInsetsListener(layer) { _, insets ->
            updatePosition(animate = true)
            insets
        }
        layer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = stop()
        })
    }

    override fun onGlobalLayout() = updatePosition(animate = true)

    fun show(message: NotificationMessage) {
        card?.let { fadeOut(it, SWAP_OUT_MILLIS, slide = false) }

        val card = createCard(message)
        this.card = card
        this.message = message
        layer.addView(card)

        card.alpha = 0f
        card.scaleX = 0.96f
        card.scaleY = 0.96f
        card.translationY = SLIDE_DP * density
        settle(card, ENTER_MILLIS)

        millis = accessibleMillis(message)
        restartTimer()
    }

    /** Removes the layer at once, without an animation. */
    fun remove() {
        stop()
        host.removeView(layer)
    }

    private fun stop() {
        layer.removeCallbacks(dismissTask)
        host.viewTreeObserver.removeOnGlobalLayoutListener(this)
        card = null
        message = null
    }

    private fun dismiss() {
        val card = card ?: return
        forgetCard()
        fadeOut(card, EXIT_MILLIS, slide = true)
    }

    private fun forgetCard() {
        layer.removeCallbacks(dismissTask)
        card = null
        message = null
    }

    private fun restartTimer() {
        layer.removeCallbacks(dismissTask)
        if (millis > 0L) layer.postDelayed(dismissTask, millis)
    }

    /** People can ask the system for more time to read or to reach controls. */
    private fun accessibleMillis(message: NotificationMessage): Long {
        val length = message.text.length + (message.title?.length ?: 0)
        val wanted = notificationMillis(message.duration, length)
        if (wanted <= 0L || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return wanted
        val manager = context.getSystemService<AccessibilityManager>() ?: return wanted
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS or
            AccessibilityManager.FLAG_CONTENT_CONTROLS
        return manager.getRecommendedTimeoutMillis(wanted.toInt(), flags).toLong()
    }

    private fun createCard(message: NotificationMessage): View {
        val card = LayoutInflater.from(context).inflate(R.layout.scitra_notification_bento, layer, false)

        card.findViewById<TextView>(R.id.notification_title).apply {
            isVisible = !message.title.isNullOrBlank()
            text = message.title
        }
        card.findViewById<TextView>(R.id.notification_message).apply {
            text = message.text
            if (!message.title.isNullOrBlank()) setTextColor(ContextCompat.getColor(context, R.color.scitra_notification_message))
        }
        card.findViewById<ImageView>(R.id.notification_icon).apply {
            setImageResource(message.type.icon)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, message.type.color))
        }
        card.findViewById<MaterialButton>(R.id.btn_action).apply {
            isVisible = !message.actionText.isNullOrBlank() && message.onAction != null
            text = message.actionText
            setOnClickListener {
                message.onAction?.invoke()
                if (this@NotificationOverlay.card === card) dismiss()
            }
        }
        // Errors stay up the longest, so they get a visible way to close them.
        card.findViewById<View>(R.id.btn_dismiss).apply {
            isVisible = message.type == ScitraNotify.Type.ERROR
            setOnClickListener { if (this@NotificationOverlay.card === card) dismiss() }
        }

        card.accessibilityLiveRegion =
            if (message.type == ScitraNotify.Type.ERROR) View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            else View.ACCESSIBILITY_LIVE_REGION_POLITE
        ViewCompat.replaceAccessibilityAction(card, AccessibilityActionCompat.ACTION_DISMISS, null) { _, _ ->
            if (this.card === card) dismiss()
            true
        }
        card.setOnTouchListener(SwipeToDismiss(card))

        card.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        return card
    }

    // ── Position ─────────────────────────────────────────────────────────────

    private fun updatePosition(animate: Boolean) {
        val insets = ViewCompat.getRootWindowInsets(host)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        val margin = (MARGIN_DP * density).toInt()
        val side = maxOf(margin, (host.width - (MAX_WIDTH_DP * density).toInt()) / 2)
        val left = maxOf(side, margin + (insets?.left ?: 0))
        val top = margin + (insets?.top ?: 0)
        val right = maxOf(side, margin + (insets?.right ?: 0))
        val bottom = margin + maxOf(coveredByInsets(insets?.bottom ?: 0), coveredByBars())

        val oldBottom = layer.paddingBottom
        if (layer.paddingLeft == left && layer.paddingTop == top && layer.paddingRight == right && oldBottom == bottom) return
        layer.updatePadding(left, top, right, bottom)

        if (animate && layer.isLaidOut) {
            // Start from where the card is now and slide to the new place.
            layer.translationY += (bottom - oldBottom).toFloat()
            layer.animate().translationY(0f).setDuration(MOVE_MILLIS).setInterpolator(DECELERATE).start()
        }
    }

    /** The part of the bottom inset that reaches into the host, which may already end above it. */
    private fun coveredByInsets(bottomInset: Int): Int {
        val root = host.rootView as? ViewGroup ?: return bottomInset
        val belowHost = if (root === host) 0 else root.height - boundsIn(root, host).bottom
        return (bottomInset - belowHost).coerceAtLeast(0)
    }

    private fun coveredByBars(): Int = BOTTOM_BARS.maxOf { id ->
        val bar = host.findViewById<View>(id)
        if (bar == null || !bar.isShown || bar.height == 0) 0 else host.height - boundsIn(host, bar).top
    }

    private fun boundsIn(parent: ViewGroup, view: View): Rect =
        Rect(0, 0, view.width, view.height).also { parent.offsetDescendantRectToMyCoords(view, it) }

    // ── Motion ───────────────────────────────────────────────────────────────

    private fun settle(card: View, duration: Long) {
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(duration)
            .setInterpolator(DECELERATE)
            .start()
    }

    private fun fadeOut(card: View, duration: Long, slide: Boolean) {
        card.setOnTouchListener(null)
        card.animate().cancel()
        card.animate()
            .alpha(0f)
            .translationYBy(if (slide) SLIDE_DP * density else 0f)
            .setDuration(duration)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { discard(card) }
            .start()
    }

    private fun discard(card: View) {
        layer.removeView(card)
        if (layer.childCount == 0) remove()
    }

    /** Swipe sideways or down to dismiss; the timer waits while a finger is on the card. */
    private inner class SwipeToDismiss(private val card: View) : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var direction = Direction.NONE

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val dx = event.rawX - startX
            val dy = event.rawY - startY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    direction = Direction.NONE
                    layer.removeCallbacks(dismissTask)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (direction == Direction.NONE) {
                        if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) direction = Direction.SIDEWAYS
                        else if (dy > touchSlop) direction = Direction.DOWN
                        if (direction != Direction.NONE) card.animate().cancel()
                    }
                    if (direction == Direction.SIDEWAYS) {
                        card.translationX = dx
                        card.alpha = 1f - (abs(dx) / (card.width * 0.8f)).coerceIn(0f, 1f)
                    } else if (direction == Direction.DOWN) {
                        card.translationY = dy.coerceAtLeast(0f)
                        card.alpha = 1f - (dy / (80f * density)).coerceIn(0f, 1f)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (direction == Direction.SIDEWAYS && abs(dx) > card.width * 0.28f) {
                        swipeAway(if (dx > 0) card.width * 1.2f else -card.width * 1.2f, 0f)
                    } else if (direction == Direction.DOWN && dy > 36f * density) {
                        swipeAway(0f, 64f * density)
                    } else {
                        settle(card, ENTER_MILLIS)
                        restartTimer()
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    settle(card, ENTER_MILLIS)
                    restartTimer()
                }
            }
            return true
        }

        private fun swipeAway(x: Float, y: Float) {
            forgetCard()
            card.setOnTouchListener(null)
            card.animate()
                .translationX(x)
                .translationY(y)
                .alpha(0f)
                .setDuration(EXIT_MILLIS)
                .withEndAction { discard(card) }
                .start()
        }
    }

    private enum class Direction { NONE, SIDEWAYS, DOWN }

    companion object {
        /** Fixed button bars, and the update prompt, that a notification must not cover. */
        private val BOTTOM_BARS = intArrayOf(
            R.id.list_bottom_bar,
            R.id.ap_bottom_bar,
            R.id.pd_bottom_bar,
            R.id.dialog_bottom_bar,
            R.id.update_prompt
        )

        private const val MARGIN_DP = 16
        private const val MAX_WIDTH_DP = 480
        private const val SLIDE_DP = 8f
        private const val ENTER_MILLIS = 240L
        private const val EXIT_MILLIS = 160L
        private const val SWAP_OUT_MILLIS = 120L
        private const val MOVE_MILLIS = 200L
        private val DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    }
}
