package com.wireguard.android.util

import android.app.Activity
import android.app.Application.ActivityLifecycleCallbacks
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import com.wireguard.android.R
import com.wireguard.android.activity.TunnelToggleActivity
import com.wireguard.android.backend.BootstrapTrust
import com.wireguard.android.backend.GoBackend

internal class BootstrapTrustDialogs : ActivityLifecycleCallbacks {
    private var backend: GoBackend? = null
    private var activity: Activity? = null
    private var dialog: AlertDialog? = null
    private var shownFailure: GoBackend.BootstrapFailure? = null

    fun bind(backend: GoBackend) {
        this.backend = backend
        backend.setBootstrapListener(::refresh)
    }

    private fun refresh() {
        val backend = backend ?: return
        val host = activity ?: return
        val failure = backend.bootstrapFailure
        if (shownFailure === failure) return
        clearDialog()
        if (failure == null || host.isFinishing) return

        val exception = failure.exception
        val message = when (exception) {
            BootstrapTrust.HTTP -> host.getString(R.string.bootstrap_allow_http, failure.address)
            null -> host.getString(scionInitMessage(failure.error))
            else -> host.getString(R.string.bootstrap_trust_certificate, failure.address, formatFingerprint(exception))
        }
        val builder = AlertDialog.Builder(host)
            .setTitle(R.string.bootstrap_failed)
            .setMessage(message)
        if (exception == null) {
            builder.setNeutralButton(R.string.scion_error_details, null)
            builder.setPositiveButton(android.R.string.ok) { _, _ ->
                backend.resolveBootstrapFailure(failure, false)
            }.setOnCancelListener { backend.resolveBootstrapFailure(failure, false) }
        } else {
            builder.setPositiveButton(R.string.bootstrap_confirm) { _, _ ->
                backend.resolveBootstrapFailure(failure, true)
            }.setNegativeButton(R.string.bootstrap_decline) { _, _ ->
                decline(host, failure)
            }.setOnCancelListener { decline(host, failure) }
        }
        shownFailure = failure
        dialog = builder.show().also { shown ->
            if (exception == null) {
                var expanded = false
                val details = shown.getButton(AlertDialog.BUTTON_NEUTRAL)
                details.setOnClickListener {
                    expanded = !expanded
                    shown.setMessage(if (expanded) "$message\n\n${failure.error}" else message)
                    details.setText(if (expanded) R.string.scion_error_hide_details else R.string.scion_error_details)
                }
            }
        }
    }

    private fun decline(host: Activity, failure: GoBackend.BootstrapFailure) {
        backend?.resolveBootstrapFailure(failure, false)
        ScitraNotify.error(host.findViewById<android.view.View>(android.R.id.content), failure.error)
    }

    private fun clearDialog() {
        dialog?.dismiss()
        dialog = null
        shownFailure = null
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is TunnelToggleActivity) return
        this.activity = activity
        refresh()
    }

    override fun onActivityPaused(activity: Activity) {
        if (this.activity !== activity) return
        clearDialog()
        this.activity = null
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

internal fun formatFingerprint(fingerprint: String): String = fingerprint.chunked(4).joinToString(" ")

internal fun scionInitMessage(error: String): Int = when {
    "response exceeds" in error && "bytes" in error -> R.string.scion_init_invalid_response
    "invalid bootstrap baseURL" in error && "missing host" in error -> R.string.scion_init_invalid_address
    else -> R.string.scion_init_failed
}
