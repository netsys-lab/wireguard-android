package com.wireguard.android.util

import android.app.Activity
import android.app.Application.ActivityLifecycleCallbacks
import android.content.Context
import android.os.Bundle
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.R
import com.wireguard.android.activity.TunnelToggleActivity
import com.wireguard.android.backend.BootstrapError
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

        val error = failure.error
        val exception = failure.exception
        val message = when (exception) {
            BootstrapTrust.HTTP -> host.getString(
                if (error.code == BootstrapError.HTTP_AVAILABLE) R.string.bootstrap_http_available
                else R.string.bootstrap_allow_http,
                error.address
            )
            null -> host.scionInitText(error)
            else -> host.getString(R.string.bootstrap_trust_certificate, error.address,
                host.getString(certificateReason(error.certReason)), formatFingerprint(exception))
        }
        // The host can be the QR scanner, which does not use the app theme.
        val builder = MaterialAlertDialogBuilder(ContextThemeWrapper(host, R.style.AppTheme))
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
                    shown.setMessage(if (expanded) "$message\n\n${error.detail}" else message)
                    details.setText(if (expanded) R.string.scion_error_hide_details else R.string.scion_error_details)
                }
            }
        }
    }

    private fun decline(host: Activity, failure: GoBackend.BootstrapFailure) {
        backend?.resolveBootstrapFailure(failure, false)
        ScitraNotify.error(host.findViewById<android.view.View>(android.R.id.content), host.scionInitText(failure.error))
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

/** Message for an error the user cannot allow, or has declined to allow. */
internal fun scionInitMessage(error: BootstrapError): Int = when (error.code) {
    BootstrapError.INVALID_ADDRESS -> R.string.scion_init_invalid_address
    BootstrapError.DNS_NOT_FOUND -> R.string.scion_init_dns_not_found
    BootstrapError.UNREACHABLE -> R.string.scion_init_unreachable
    BootstrapError.HTTP_AVAILABLE, BootstrapError.HTTP_NOT_ALLOWED -> R.string.scion_init_http_not_allowed
    BootstrapError.REDIRECT_NOT_ALLOWED ->
        if (error.redirectTarget != null) R.string.scion_init_redirect else R.string.scion_init_failed
    BootstrapError.UNTRUSTED_CERTIFICATE -> R.string.scion_init_untrusted_certificate
    BootstrapError.TLS_FAILED -> R.string.scion_init_tls_failed
    BootstrapError.SERVER_ERROR ->
        if (error.httpStatus > 0) R.string.scion_init_server_error else R.string.scion_init_failed
    BootstrapError.INVALID_RESPONSE -> R.string.scion_init_invalid_response
    BootstrapError.SCION_INIT_FAILED -> R.string.scion_init_after_bootstrap
    else -> R.string.scion_init_failed
}

internal fun certificateReason(reason: String?): Int = when (reason) {
    "unknown_authority" -> R.string.bootstrap_certificate_unknown_authority
    "expired" -> R.string.bootstrap_certificate_expired
    "name_mismatch" -> R.string.bootstrap_certificate_name_mismatch
    else -> R.string.bootstrap_certificate_invalid
}

private fun Context.scionInitText(error: BootstrapError): String = when (val message = scionInitMessage(error)) {
    R.string.scion_init_redirect -> getString(message, error.redirectTarget)
    R.string.scion_init_server_error -> getString(message, error.httpStatus)
    else -> getString(message)
}
