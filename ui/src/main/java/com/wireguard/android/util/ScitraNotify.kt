/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.wireguard.android.R
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Sileo-inspired floating pill toast notification engine for Scitra WireGuard.
 * Attaches directly to the active window content overlay with spring physics,
 * instant replacement without queue lag, and multi-directional swipe-to-dismiss.
 */
object ScitraNotify {

    enum class Type {
        SUCCESS,
        ERROR,
        INFO,
        WARNING
    }

    enum class Duration(val millis: Long) {
        SHORT(2400L),
        LONG(3800L),
        INDEFINITE(-1L)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeToastRef: WeakReference<View>? = null
    private var activeDismissRunnable: Runnable? = null

    fun show(
        view: View,
        message: CharSequence,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) {
        val host = resolveHostContainer(view) ?: return
        val context = host.context

        // Cancel any pending dismiss and quickly clear existing toast
        activeDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        activeDismissRunnable = null
        activeToastRef?.get()?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
        }
        activeToastRef = null

        val inflater = LayoutInflater.from(context)
        val pillView = inflater.inflate(R.layout.scitra_notification_bento, host, false)

        val iconContainer = pillView.findViewById<View>(R.id.notification_icon_container)
        val iconView = pillView.findViewById<ImageView>(R.id.notification_icon)
        val titleView = pillView.findViewById<TextView>(R.id.notification_title)
        val messageView = pillView.findViewById<TextView>(R.id.notification_message)
        val btnAction = pillView.findViewById<MaterialButton>(R.id.btn_action)

        // Compact single-line pill unless an explicit title is passed
        if (title.isNullOrBlank()) {
            titleView.visibility = View.GONE
            messageView.text = message
            messageView.setTextColor(ContextCompat.getColor(context, R.color.scitra_notification_title))
        } else {
            titleView.visibility = View.VISIBLE
            titleView.text = title
            messageView.text = message
            messageView.setTextColor(ContextCompat.getColor(context, R.color.scitra_notification_message))
        }

        // Configure semantic type colors and icons
        val (accentColor, iconRes) = when (type) {
            Type.SUCCESS -> ContextCompat.getColor(context, R.color.scitra_success) to R.drawable.ic_scitra_check_circle
            Type.ERROR -> ContextCompat.getColor(context, R.color.scitra_error) to R.drawable.ic_scitra_error
            Type.WARNING -> ContextCompat.getColor(context, R.color.scitra_warning) to R.drawable.ic_scitra_warning
            Type.INFO -> ContextCompat.getColor(context, R.color.scitra_primary) to R.drawable.ic_scitra_info
        }

        iconContainer.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accentColor, 38))
        iconView.setImageResource(iconRes)
        iconView.imageTintList = ColorStateList.valueOf(accentColor)

        // Optional action button
        if (!actionText.isNullOrBlank() && onAction != null) {
            btnAction.visibility = View.VISIBLE
            btnAction.text = actionText
            btnAction.setTextColor(accentColor)
            btnAction.setOnClickListener {
                onAction()
                dismissView(pillView)
            }
        } else {
            btnAction.visibility = View.GONE
        }

        // Anchor bottom-center above system navigation bar / IME
        val density = context.resources.displayMetrics.density
        val baseBottomMargin = (20 * density).toInt()
        val sideMargin = (20 * density).toInt()
        val insetBottom = ViewCompat.getRootWindowInsets(host)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            ?.bottom ?: 0

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            setMargins(sideMargin, 0, sideMargin, baseBottomMargin + insetBottom)
        }
        pillView.layoutParams = lp

        host.addView(pillView)
        activeToastRef = WeakReference(pillView)

        // Sileo spring entrance
        pillView.alpha = 0f
        pillView.scaleX = 0.86f
        pillView.scaleY = 0.86f
        pillView.translationY = 24f * density
        pillView.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(340L)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()

        val dismissTask = Runnable { dismissView(pillView) }
        if (duration.millis > 0L) {
            activeDismissRunnable = dismissTask
            mainHandler.postDelayed(dismissTask, duration.millis)
        }

        attachSileoSwipeDismiss(
            cardView = pillView,
            onTouchStart = {
                mainHandler.removeCallbacks(dismissTask)
            },
            onTouchEnd = {
                if (duration.millis > 0L && activeToastRef?.get() === pillView) {
                    activeDismissRunnable = dismissTask
                    mainHandler.postDelayed(dismissTask, duration.millis)
                }
            },
            onDismiss = {
                mainHandler.removeCallbacks(dismissTask)
                (pillView.parent as? ViewGroup)?.removeView(pillView)
                if (activeToastRef?.get() === pillView) {
                    activeToastRef = null
                    activeDismissRunnable = null
                }
            }
        )
    }

    private fun dismissView(pillView: View) {
        if (activeToastRef?.get() === pillView) {
            activeToastRef = null
            activeDismissRunnable = null
        }
        if (pillView.parent == null) return
        val density = pillView.resources.displayMetrics.density
        pillView.animate().cancel()
        pillView.animate()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .translationY(16f * density)
            .setDuration(180L)
            .setInterpolator(AccelerateInterpolator(1.4f))
            .withEndAction {
                (pillView.parent as? ViewGroup)?.removeView(pillView)
            }
            .start()
    }

    private fun resolveHostContainer(view: View): ViewGroup? {
        val root = view.rootView
        val content = root?.findViewById<ViewGroup>(android.R.id.content)
        if (content != null) return content
        return (root as? ViewGroup) ?: (view as? ViewGroup) ?: (view.parent as? ViewGroup)
    }

    private fun attachSileoSwipeDismiss(
        cardView: View,
        onTouchStart: () -> Unit,
        onTouchEnd: () -> Unit,
        onDismiss: () -> Unit
    ) {
        var startX = 0f
        var startY = 0f
        var dragMode = 0 // 0 = none, 1 = horizontal, 2 = downward
        val touchSlop = ViewConfiguration.get(cardView.context).scaledTouchSlop
        val density = cardView.resources.displayMetrics.density

        cardView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    dragMode = 0
                    onTouchStart()
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (dragMode == 0) {
                        if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                            dragMode = 1
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (dy > touchSlop && dy > abs(dx)) {
                            dragMode = 2
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    when (dragMode) {
                        1 -> {
                            v.translationX = dx
                            val fraction = (abs(dx) / (v.width.coerceAtLeast(1) * 0.8f)).coerceIn(0f, 1f)
                            v.alpha = 1f - fraction
                        }
                        2 -> {
                            val clampedDy = dy.coerceAtLeast(0f)
                            v.translationY = clampedDy
                            val fraction = (clampedDy / (80f * density)).coerceIn(0f, 1f)
                            v.alpha = 1f - fraction
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    val dismissHoriz = dragMode == 1 && abs(dx) > v.width * 0.28f
                    val dismissDown = dragMode == 2 && dy > 36f * density
                    if (dismissHoriz) {
                        val targetX = if (dx > 0) v.width * 1.2f else -v.width * 1.2f
                        v.animate()
                            .translationX(targetX)
                            .alpha(0f)
                            .setDuration(160L)
                            .withEndAction { onDismiss() }
                            .start()
                    } else if (dismissDown) {
                        v.animate()
                            .translationY(64f * density)
                            .alpha(0f)
                            .setDuration(160L)
                            .withEndAction { onDismiss() }
                            .start()
                    } else {
                        dragMode = 0
                        v.animate()
                            .translationX(0f)
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(240L)
                            .setInterpolator(OvershootInterpolator(1.2f))
                            .start()
                        onTouchEnd()
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun show(
        view: View,
        @StringRes messageRes: Int,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) = show(view, view.context.getString(messageRes), type, title, duration, actionText, onAction)

    fun success(
        view: View,
        message: CharSequence,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, message, Type.SUCCESS, title, duration)

    fun success(
        view: View,
        @StringRes messageRes: Int,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, view.context.getString(messageRes), Type.SUCCESS, title, duration)

    fun error(
        view: View,
        message: CharSequence,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, message, Type.ERROR, title, duration)

    fun error(
        view: View,
        @StringRes messageRes: Int,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, view.context.getString(messageRes), Type.ERROR, title, duration)

    fun info(
        view: View,
        message: CharSequence,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, message, Type.INFO, title, duration)

    fun info(
        view: View,
        @StringRes messageRes: Int,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, view.context.getString(messageRes), Type.INFO, title, duration)

    fun warning(
        view: View,
        message: CharSequence,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, message, Type.WARNING, title, duration)

    fun warning(
        view: View,
        @StringRes messageRes: Int,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG
    ) = show(view, view.context.getString(messageRes), Type.WARNING, title, duration)

    // ── Context-accepting overloads ──────────────────────────────────────────

    private fun resolveView(ctx: Context): View? {
        var c: Context? = ctx
        while (c is ContextWrapper) {
            if (c is Activity) {
                return c.window?.decorView?.findViewById(android.R.id.content)
            }
            c = c.baseContext
        }
        return if (c is Activity) {
            c.window?.decorView?.findViewById(android.R.id.content)
        } else {
            null
        }
    }

    fun show(
        ctx: Context,
        message: CharSequence,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) {
        val targetView = resolveView(ctx)
        if (targetView != null) {
            show(targetView, message, type, title, duration, actionText, onAction)
        } else {
            val toastDuration = if (duration == Duration.LONG) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            val fullText = if (!title.isNullOrBlank()) "$title: $message" else message.toString()
            Toast.makeText(ctx, fullText, toastDuration).show()
        }
    }

    fun show(
        ctx: Context,
        @StringRes messageRes: Int,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) {
        val targetView = resolveView(ctx)
        if (targetView != null) {
            show(targetView, ctx.getString(messageRes), type, title, duration, actionText, onAction)
        } else {
            val toastDuration = if (duration == Duration.LONG) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            val message = ctx.getString(messageRes)
            val fullText = if (!title.isNullOrBlank()) "$title: $message" else message
            Toast.makeText(ctx, fullText, toastDuration).show()
        }
    }

    fun info(ctx: Context, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, message, Type.INFO, title, duration)

    fun info(ctx: Context, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, messageRes, Type.INFO, title, duration)

    fun success(ctx: Context, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, message, Type.SUCCESS, title, duration)

    fun success(ctx: Context, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, messageRes, Type.SUCCESS, title, duration)

    fun error(ctx: Context, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, message, Type.ERROR, title, duration)

    fun error(ctx: Context, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, messageRes, Type.ERROR, title, duration)

    fun warning(ctx: Context, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, message, Type.WARNING, title, duration)

    fun warning(ctx: Context, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(ctx, messageRes, Type.WARNING, title, duration)

    // ── Fragment & Dialog overloads ─────────────────────────────────────────

    fun show(
        fragment: Fragment,
        message: CharSequence,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) {
        if (fragment is DialogFragment) {
            val targetView = fragment.dialog?.window?.decorView ?: fragment.view
            if (targetView != null) {
                show(targetView, message, type, title, duration, actionText, onAction)
                return
            }
        }
        val targetView = fragment.view
        if (targetView != null) {
            show(targetView, message, type, title, duration, actionText, onAction)
        } else {
            fragment.context?.let { show(it, message, type, title, duration, actionText, onAction) }
        }
    }

    fun show(
        fragment: Fragment,
        @StringRes messageRes: Int,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) = show(fragment, fragment.getString(messageRes), type, title, duration, actionText, onAction)

    fun info(fragment: Fragment, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, message, Type.INFO, title, duration)

    fun info(fragment: Fragment, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, messageRes, Type.INFO, title, duration)

    fun success(fragment: Fragment, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, message, Type.SUCCESS, title, duration)

    fun success(fragment: Fragment, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, messageRes, Type.SUCCESS, title, duration)

    fun error(fragment: Fragment, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, message, Type.ERROR, title, duration)

    fun error(fragment: Fragment, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, messageRes, Type.ERROR, title, duration)

    fun warning(fragment: Fragment, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, message, Type.WARNING, title, duration)

    fun warning(fragment: Fragment, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(fragment, messageRes, Type.WARNING, title, duration)

    fun show(
        dialog: Dialog,
        message: CharSequence,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) {
        val targetView = dialog.window?.decorView
        if (targetView != null) {
            show(targetView, message, type, title, duration, actionText, onAction)
        } else {
            show(dialog.context, message, type, title, duration, actionText, onAction)
        }
    }

    fun show(
        dialog: Dialog,
        @StringRes messageRes: Int,
        type: Type = Type.INFO,
        title: CharSequence? = null,
        duration: Duration = Duration.LONG,
        actionText: CharSequence? = null,
        onAction: (() -> Unit)? = null
    ) = show(dialog, dialog.context.getString(messageRes), type, title, duration, actionText, onAction)

    fun info(dialog: Dialog, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, message, Type.INFO, title, duration)

    fun info(dialog: Dialog, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, messageRes, Type.INFO, title, duration)

    fun success(dialog: Dialog, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, message, Type.SUCCESS, title, duration)

    fun success(dialog: Dialog, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, messageRes, Type.SUCCESS, title, duration)

    fun error(dialog: Dialog, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, message, Type.ERROR, title, duration)

    fun error(dialog: Dialog, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, messageRes, Type.ERROR, title, duration)

    fun warning(dialog: Dialog, message: CharSequence, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, message, Type.WARNING, title, duration)

    fun warning(dialog: Dialog, @StringRes messageRes: Int, title: CharSequence? = null, duration: Duration = Duration.LONG) =
        show(dialog, messageRes, Type.WARNING, title, duration)
}
