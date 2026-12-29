/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.R
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.model.ScitraPolicyConfig
import com.wireguard.config.Config
import com.wireguard.config.Interface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun showPolicyError(context: Context, error: Exception) {
    val message = context.getString(R.string.policy_previous_kept)
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.policy_not_applied)
        .setMessage(message)
        .setNeutralButton(R.string.scion_error_details, null)
        .setPositiveButton(android.R.string.ok, null)
        .show()
    var expanded = false
    val details = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
    details.setOnClickListener {
        expanded = !expanded
        dialog.setMessage(if (expanded) "$message\n\n${error.message.orEmpty()}" else message)
        details.setText(if (expanded) R.string.scion_error_hide_details else R.string.scion_error_details)
    }
}

/** Saves which apps use the tunnel: all but [apps] if [excluded], otherwise only [apps]. */
internal suspend fun saveTunnelApps(tunnel: ObservableTunnel, apps: Collection<String>, excluded: Boolean) {
    val config = tunnel.getConfigAsync()
    val newInterface = config.`interface`.copy(
        excludedApps = if (excluded) apps else emptyList(),
        includedApps = if (excluded) emptyList() else apps,
    )
    tunnel.setConfigAsync(Config.Builder().setInterface(newInterface).addPeers(config.peers).build())
}

private fun Interface.copy(
    pathPolicy: String? = this.pathPolicy,
    excludedApps: Collection<String> = excludedApplications,
    includedApps: Collection<String> = includedApplications,
): Interface {
    val builder = Interface.Builder()
        .addAddresses(addresses)
        .addDnsServers(dnsServers)
        .addDnsSearchDomains(dnsSearchDomains)
        .excludeApplications(excludedApps)
        .includeApplications(includedApps)
        .setKeyPair(keyPair)
        .setBootstrapUrl(bootstrapUrl)
        .setPathPolicy(pathPolicy)
        .setTunnelMode(tunnelMode)
    listenPort.ifPresent { builder.setListenPort(it) }
    mtu.ifPresent { builder.setMtu(it) }
    return builder.build()
}

data class TunnelPolicySummary(
    val hasPolicyConfigured: Boolean,
    val matcherCount: Int,
    val customPolicyCount: Int,
    val policyNames: List<String>,
    val matchersSummary: String,
    val rawJson: String,
)

object TunnelPolicyHelper {

    suspend fun getPolicyJson(tunnel: ObservableTunnel): String = withContext(Dispatchers.IO) {
        try {
            val config = tunnel.getConfigAsync()
            config?.`interface`?.pathPolicy ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun getPolicyConfig(tunnel: ObservableTunnel): ScitraPolicyConfig = withContext(Dispatchers.IO) {
        val json = getPolicyJson(tunnel)
        PathPolicyParser.parseConfig(json)
    }

    suspend fun getPolicySummary(tunnel: ObservableTunnel): TunnelPolicySummary = withContext(Dispatchers.IO) {
        val json = getPolicyJson(tunnel)
        val config = PathPolicyParser.parseConfig(json)

        val customPolicies = config.policies.keys.filter { it != "default" }
        val matcherCount = config.matchers.size
        val hasConfigured = json.isNotBlank() && (config.matchers.isNotEmpty() || config.policies.isNotEmpty())

        val matchersSummary = when {
            matcherCount == 0 -> "No matchers (All traffic uses default)"
            matcherCount == 1 -> {
                val m = config.matchers.first()
                val target = m.appNames.firstOrNull() ?: m.destination ?: m.protocol ?: "Rule #1"
                "1 active rule ($target)"
            }
            else -> {
                val firstTargets = config.matchers.take(2).mapNotNull { it.appNames.firstOrNull() ?: it.destination ?: it.protocol }
                if (firstTargets.isNotEmpty()) {
                    "$matcherCount rules (${firstTargets.joinToString(", ")}...)"
                } else {
                    "$matcherCount active rules configured"
                }
            }
        }

        TunnelPolicySummary(
            hasPolicyConfigured = hasConfigured,
            matcherCount = matcherCount,
            customPolicyCount = customPolicies.size,
            policyNames = config.policies.keys.toList(),
            matchersSummary = matchersSummary,
            rawJson = json
        )
    }

    suspend fun savePolicyJson(tunnel: ObservableTunnel, newJson: String): Unit = withContext(Dispatchers.IO) {
        val currentConfig = tunnel.getConfigAsync()
        val newConfig = Config.Builder()
            .setInterface(currentConfig.`interface`.copy(pathPolicy = newJson))
            .addPeers(currentConfig.peers)
            .build()

        tunnel.setConfigAsync(newConfig)
    }

}
