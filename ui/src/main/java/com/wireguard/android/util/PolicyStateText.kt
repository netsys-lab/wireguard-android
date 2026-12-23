package com.wireguard.android.util

import android.content.Context
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import com.wireguard.android.R
import com.wireguard.android.model.OverrideState
import com.wireguard.android.model.PathSectionState
import com.wireguard.android.model.PolicyState

/**
 * Whether the policy stops this flow's traffic. The backend uses a manually selected path without asking
 * the policy, so only a flow without an active one can be blocked.
 */
internal val PathSectionState.Ready.isBlocked: Boolean
    get() = policyState == PolicyState.BLOCKED && overrideState != OverrideState.ACTIVE

/** Whether the manually selected path is still known but down, rather than gone. */
private val PathSectionState.Ready.isOverrideBroken: Boolean
    get() = paths.any { it.fingerprint == overrideFingerprint && it.brokenSince != null }

@StringRes
internal fun PathSectionState.Ready.policyBadge(): Int? = when {
    isBlocked -> R.string.policy_blocked_badge
    overrideState == OverrideState.ACTIVE -> R.string.per_flow_override_active
    overrideState == OverrideState.STALE -> R.string.override_unavailable
    policyState == PolicyState.FAILOVER -> R.string.policy_failover_badge
    policyState == PolicyState.DEFAULT || policyState == PolicyState.CONFIGURED -> R.string.recommended
    else -> null
}

/** Tint of the badge, or null for its normal color. */
@ColorRes
internal fun PathSectionState.Ready.policyBadgeTint(): Int? = when (policyBadge()) {
    R.string.policy_blocked_badge -> R.color.scitra_error
    R.string.policy_failover_badge -> R.color.scitra_warning
    else -> null
}

@StringRes
internal fun PathSectionState.Ready.policyDescription(): Int? = when {
    isBlocked -> R.string.policy_blocked_description
    overrideState == OverrideState.ACTIVE -> R.string.override_active_description
    overrideState == OverrideState.STALE ->
        if (isOverrideBroken) R.string.override_broken_description else R.string.override_unavailable_description
    policyState == PolicyState.FAILOVER -> R.string.policy_failover_description
    policyState == PolicyState.CONFIGURED -> R.string.policy_configured_description
    policyState == PolicyState.DEFAULT -> R.string.policy_default_description
    else -> null
}

/** Policy name for one line of text, with its state if the policy does not simply apply. */
internal fun PathSectionState.Ready.policyLabel(context: Context): String {
    val name = policyName ?: policyState.name
    return when {
        isBlocked -> "$name · ${context.getString(R.string.policy_blocked_badge)}"
        policyState == PolicyState.FAILOVER -> "$name · ${context.getString(R.string.policy_failover_badge)}"
        else -> name
    }
}
