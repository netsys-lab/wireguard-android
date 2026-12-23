/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputLayout
import com.wireguard.android.R

/**
 * An input the user has to correct, with the text to show under it. [notice] is the text of the
 * notification, for inputs that are too narrow for the full explanation.
 */
class FieldError(val input: EditText, val message: CharSequence, val notice: CharSequence = message)

/**
 * The one way forms report wrong input: every wrong field is highlighted, and the first one gets
 * the focus and a notification. Returns whether there was anything to report.
 */
fun List<FieldError>.show(): Boolean {
    val first = firstOrNull() ?: return false
    forEach { it.input.markError(it.message) }
    first.input.requestFocus()
    first.input.inputLayout?.let { layout ->
        // Once the error text has its space, bring all of the field into view, not only its input,
        // and high enough that the notification does not cover it. Not animated, because the scroll
        // to the cursor of the focused field would interrupt the animation.
        val notificationSpace = (NOTIFICATION_SPACE_DP * layout.resources.displayMetrics.density).toInt()
        layout.post { layout.requestRectangleOnScreen(Rect(0, 0, layout.width, layout.height + notificationSpace), true) }
    }
    ScitraNotify.error(first.input, first.notice)
    return true
}

/** Room for a notification of three lines and its margin. */
private const val NOTIFICATION_SPACE_DP = 104

/** Highlights the field in red, with [message] under it, until its text changes. */
fun EditText.markError(message: CharSequence) {
    val layout = inputLayout ?: return
    if (getTag(R.id.field_error_text) == null) {
        // Showing or hiding a key also reports a text change, so compare the text itself.
        doAfterTextChanged { if (it.toString() != getTag(R.id.field_error_text)) clearError() }
    }
    setTag(R.id.field_error_text, text.toString())
    layout.error = message
    label?.isActivated = true
}

fun EditText.clearError() {
    val layout = inputLayout ?: return
    if (!layout.isErrorEnabled) return
    layout.error = null
    // Also gives back the space the error text took.
    layout.isErrorEnabled = false
    label?.isActivated = false
}

fun ViewGroup.clearFieldErrors() =
    descendants.filterIsInstance<TextInputLayout>().forEach { it.editText?.clearError() }

private val EditText.inputLayout: TextInputLayout?
    get() = generateSequence(parent) { it.parent }.filterIsInstance<TextInputLayout>().firstOrNull()

/** The text above the field, in forms that do not use a floating label. */
private val EditText.label: View?
    get() = (inputLayout?.parent as? ViewGroup)?.descendants?.firstOrNull { it.labelFor == id }
