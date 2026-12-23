/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.wireguard.android.R
import java.lang.ref.WeakReference

/**
 * Short in-app messages, shown as a dark card near the bottom of the active window. A new message
 * replaces the one on screen. [NotificationOverlay] does the drawing, placement and motion.
 */
object ScitraNotify {

    enum class Type(@param:ColorRes internal val color: Int, @param:DrawableRes internal val icon: Int) {
        SUCCESS(R.color.scitra_notification_success, R.drawable.ic_scitra_check_circle),
        ERROR(R.color.scitra_notification_error, R.drawable.ic_scitra_error),
        INFO(R.color.scitra_notification_info, R.drawable.ic_scitra_info),
        WARNING(R.color.scitra_notification_warning, R.drawable.ic_scitra_warning)
    }

    /** The least time a message stays up. Longer texts stay longer, see [notificationMillis]. */
    enum class Duration(val millis: Long) {
        SHORT(2400L),
        LONG(3800L),
        INDEFINITE(-1L)
    }

    private var activeOverlay: WeakReference<NotificationOverlay>? = null
    private var handedOff: NotificationMessage? = null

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
        showIn(host, NotificationMessage(message, type, title, duration, actionText, onAction))
    }

    private fun showIn(host: ViewGroup, message: NotificationMessage) {
        var overlay = activeOverlay?.get()
        if (overlay == null || overlay.host !== host || !overlay.isAttached) {
            overlay?.remove()
            overlay = NotificationOverlay(host)
            activeOverlay = WeakReference(overlay)
        }
        overlay.show(message)
    }

    /**
     * Takes the current message off a screen that is about to close, so that the next screen can
     * show it with [showHandedOff]. Without this the message would close along with its screen.
     */
    fun handOff() {
        val overlay = activeOverlay?.get() ?: return
        handedOff = overlay.message
        overlay.remove()
    }

    fun showHandedOff(activity: Activity) {
        val message = handedOff ?: return
        handedOff = null
        showIn(activity.findViewById(android.R.id.content), message)
    }

    private fun resolveHostContainer(view: View): ViewGroup? {
        val root = view.rootView
        val content = root?.findViewById<ViewGroup>(android.R.id.content)
        if (content != null) return content
        return (root as? ViewGroup) ?: (view as? ViewGroup) ?: (view.parent as? ViewGroup)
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
