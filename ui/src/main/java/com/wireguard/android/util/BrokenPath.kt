package com.wireguard.android.util

import android.content.Context
import android.text.format.DateFormat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.R
import java.time.Instant
import java.util.Date

/** Tells since when a path is down, or null if it is usable. */
internal fun brokenPathText(context: Context, brokenSince: Instant?, blockReason: String?): String? {
    if (brokenSince == null) return null
    val time = DateFormat.getTimeFormat(context).format(Date(brokenSince.toEpochMilli()))
    val text = if (blockReason == "scmp") R.string.path_broken_since_router else R.string.path_broken_since
    return context.getString(text, time)
}

/** Runs [select], for a broken path only after the user has confirmed it. */
internal fun confirmPathSelection(context: Context, brokenSince: Instant?, select: () -> Unit) {
    if (brokenSince == null) {
        select()
        return
    }
    MaterialAlertDialogBuilder(context)
        .setMessage(R.string.path_broken_confirm)
        .setPositiveButton(R.string.path_broken_use_anyway) { _, _ -> select() }
        .setNegativeButton(R.string.cancel, null)
        .show()
}
