/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.content.res.Resources
import com.wireguard.android.R
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer

/** The configuration of an IP tunnel as shown on its detail screen. Rows without a value are hidden. */
class IpTunnelInfo(val server: String?, val address: String, val dns: String, val routed: String?, val apps: String)

fun ipTunnelInfo(res: Resources, config: Config): IpTunnelInfo {
    val iface = config.`interface`
    // With several peers, each one is listed with its own server and networks.
    val peer = config.peers.singleOrNull()
    return IpTunnelInfo(
        server = peer?.endpoint?.orElse(null)?.toString(),
        address = iface.addresses.joinToString(),
        dns = iface.dnsServers.joinToString { it.hostAddress.orEmpty() },
        routed = peer?.let { routedText(res, it) },
        apps = appsText(res, iface),
    )
}

fun routedText(res: Resources, peer: Peer): String {
    val networks = peer.allowedIps.map { it.toString() }
    val ipv4 = "0.0.0.0/0" in networks
    val ipv6 = "::/0" in networks
    return when {
        ipv4 && ipv6 -> res.getString(R.string.routed_all)
        ipv4 -> res.getString(R.string.routed_all_ipv4)
        ipv6 -> res.getString(R.string.routed_all_ipv6)
        networks.isEmpty() -> res.getString(R.string.routed_nothing)
        networks.size <= MAX_NETWORKS -> networks.joinToString()
        else -> {
            val more = networks.size - MAX_NETWORKS
            res.getQuantityString(R.plurals.routed_and_more, more, networks.take(MAX_NETWORKS).joinToString(), more)
        }
    }
}

private fun appsText(res: Resources, iface: Interface): String {
    val excluded = iface.excludedApplications.size
    val included = iface.includedApplications.size
    return when {
        excluded > 0 -> res.getQuantityString(R.plurals.tunnel_apps_excluded, excluded, excluded)
        included > 0 -> res.getQuantityString(R.plurals.tunnel_apps_included, included, included)
        else -> res.getString(R.string.tunnel_apps_all)
    }
}

private const val MAX_NETWORKS = 3
