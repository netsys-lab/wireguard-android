/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.res.Resources
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wireguard.android.R
import com.wireguard.android.fragment.PathRoutingDialogFragment
import com.wireguard.android.model.ObservableTunnel
import kotlinx.coroutines.launch

/**
 * Single way to open the Path Routing screen and to describe it, so every entry point
 * (tunnel list, tunnel editor, tunnel detail, flow details) behaves and reads the same.
 *
 * The caller still registers its own result listener for
 * [PathRoutingDialogFragment.REQUEST_KEY_PATH_ROUTING] on its childFragmentManager.
 */
object PathRoutingLauncher {

    /** Opens Path Routing for a saved tunnel, loading its stored policy JSON first. */
    fun open(fragment: Fragment, tunnel: ObservableTunnel) {
        fragment.lifecycleScope.launch {
            val rawJson = TunnelPolicyHelper.getPolicyJson(tunnel)
            show(fragment, rawJson, tunnel.name)
        }
    }

    /** Opens Path Routing on an in-memory draft (tunnel editor, before the tunnel is saved). */
    fun open(fragment: Fragment, policyJson: String, tunnelName: String?) {
        show(fragment, policyJson, tunnelName)
    }

    private fun show(fragment: Fragment, json: String, tunnelName: String?) {
        if (!fragment.isAdded || fragment.isStateSaved) return
        PathRoutingDialogFragment.newInstance(json, tunnelName = tunnelName)
            .show(fragment.childFragmentManager, PathRoutingDialogFragment.TAG)
    }

    /**
     * "N active matchers · M policies". Counts custom policies only (the default policy is
     * implicit), matching "Policy Library (M)" inside the Path Routing screen.
     */
    fun summaryText(res: Resources, matcherCount: Int, customPolicyCount: Int): String {
        val matchers = res.getQuantityString(R.plurals.policy_active_matchers, matcherCount, matcherCount)
        val policies = res.getQuantityString(R.plurals.policy_count, customPolicyCount, customPolicyCount)
        return "$matchers · $policies"
    }

    /** Screen-reader label for an entry point row. */
    fun entryContentDescription(res: Resources, summary: String): String =
        "${res.getString(R.string.path_routing_manager_title)}: $summary. ${res.getString(R.string.path_routing_open)}"
}
