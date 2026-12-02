package com.wireguard.android.util

import android.content.Context
import com.wireguard.android.R

internal class FlowOverrideError(val code: String) : Exception(code)

internal fun Throwable?.overrideMessage(context: Context): String? {
    val code = (this as? FlowOverrideError)?.code
    val text = when (code) {
        "empty fingerprint" -> return null
        "tunnel_not_running", "device_not_found" -> R.string.override_tunnel_down
        "flow_not_found" -> R.string.override_flow_gone
        "not_scion_flow" -> R.string.override_flow_not_scion
        "not_mapped_flow" -> R.string.override_flow_not_mapped
        "scion_state_unavailable" -> R.string.override_scion_starting
        "unknown_fingerprint" -> R.string.override_path_expired
        else -> return context.getString(R.string.override_failed_code, code ?: this?.message.orEmpty())
    }
    return context.getString(text)
}

internal fun Throwable?.closesOverrideSelection(): Boolean =
    (this as? FlowOverrideError)?.code in setOf(
        "tunnel_not_running", "device_not_found", "flow_not_found", "not_scion_flow", "not_mapped_flow"
    )
