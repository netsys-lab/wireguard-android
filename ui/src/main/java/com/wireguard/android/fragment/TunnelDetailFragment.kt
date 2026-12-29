/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.fragment

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Statistics
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.widget.ToggleSwitch
import com.wireguard.android.fragment.PathSelectionBottomSheet
import com.wireguard.android.databinding.TunnelDetailFragmentBinding
import com.wireguard.android.model.FlowDto
import com.wireguard.android.model.FlowEgressKind
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.model.SCIONInfoDto
import com.wireguard.android.model.parseSCIONInfo
import com.wireguard.android.util.ConnectionState
import com.wireguard.android.util.ErrorMessages
import com.wireguard.android.util.FlowRateCalculator
import com.wireguard.android.util.FlowRateFormatter
import com.wireguard.android.util.PathRoutingLauncher
import com.wireguard.android.util.applySystemBarPadding
import com.wireguard.android.util.FlowRepository
import com.wireguard.android.util.RealFlowRepository
import com.wireguard.android.util.FlowRowBinder
import com.wireguard.android.util.FlowRowData
import com.wireguard.android.util.FlowSortFilter
import com.wireguard.android.util.FlowAppResolver
import com.wireguard.android.util.FlowLog
import com.wireguard.android.util.HandshakeMonitor
import com.wireguard.android.util.QuantityFormatter
import com.wireguard.android.util.ScitraNotify
import com.wireguard.android.util.ScionTunnelHelper
import com.wireguard.android.util.TunnelPolicyHelper
import com.wireguard.android.util.ipTunnelInfo
import com.wireguard.android.util.routedText
import com.wireguard.android.util.saveTunnelApps
import com.wireguard.android.util.showPolicyError
import com.wireguard.config.Config
import com.wireguard.config.Interface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Fragment that shows the connection status hub for a specific tunnel.
 * Displays connection state, uptime timer, speed stats, and tracked network flows.
 */
class TunnelDetailFragment : BaseFragment() {
    private var binding: TunnelDetailFragmentBinding? = null
    private var lastState = Tunnel.State.TOGGLE

    // Simple connection timer
    private var connectedSinceMillis: Long = 0L

    // Speed calculation
    private var lastRxBytes: Long = 0L
    private var lastTxBytes: Long = 0L
    private var lastStatsTimeMillis: Long = 0L

    // Flow tracking
    private var flowRepository: RealFlowRepository? = null
    private var lastFlowCount: Int = 0
    private var showAllFlows: Boolean = false
    private var lastAllFlows: List<FlowDto> = emptyList()
    private var lastFlowRows: Map<Long, FlowRowData> = emptyMap()
    private var flowRateCalculator: FlowRateCalculator = FlowRateCalculator()
    private var lastFlowPollTime: Long = 0L
    private var selectedGroupKey: String? = null
    private var flowAppResolver: FlowAppResolver? = null

    private val statusColorMap: Map<String, Int> = mapOf(
        "ACTIVE" to R.color.status_active,
        "INITIAL" to R.color.status_initial,
        "IDLE" to R.color.status_idle,
        "ERROR" to R.color.status_error,
        "UNKNOWN" to R.color.status_idle,
    )

    // SCION info
    private var lastSCIONInfo: SCIONInfoDto? = null

    // Status of IP tunnels
    private val handshakeMonitor = HandshakeMonitor()

    // Technical details (local IA, addresses, BR, totals) are collapsed by default.
    private var technicalDetailsExpanded: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        binding = TunnelDetailFragmentBinding.inflate(inflater, container, false)
        binding?.fragment = this
        binding?.executePendingBindings()
        return binding?.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.applySystemBarPadding(left = true, top = true, right = true)
        view.findViewById<View>(R.id.detail_scroll).applySystemBarPadding(bottom = true)
        val binding = binding ?: return
        binding.fragment = this
        val resolver = FlowAppResolver(requireContext())
        flowAppResolver = resolver
        lifecycleScope.launch {
            resolver.ensureInitialized()
        }
        binding.tabLive.setOnClickListener { setMockMode(false) }
        binding.tabMock.setOnClickListener { setMockMode(true) }
        binding.tabMock.setOnLongClickListener {
            showMockScenarioSheet()
            true
        }
        binding.btnBackToApps.setOnClickListener {
            selectedGroupKey = null
            renderFilteredFlows(lastAllFlows)
        }
        updateMockToggle()

        // Path Policy Manager interaction
        childFragmentManager.setFragmentResultListener(
            PathRoutingDialogFragment.REQUEST_KEY_PATH_ROUTING,
            viewLifecycleOwner
        ) { _, bundle ->
            val json = bundle.getString(PathRoutingDialogFragment.KEY_RESULT_JSON) ?: return@setFragmentResultListener
            val targetName = bundle.getString(PathRoutingDialogFragment.KEY_RESULT_TUNNEL_NAME)
            val tunnel = selectedTunnel ?: return@setFragmentResultListener
            if (targetName != null && targetName != tunnel.name) return@setFragmentResultListener
            lifecycleScope.launch {
                try {
                    TunnelPolicyHelper.savePolicyJson(tunnel, json)
                    val ctx = context ?: return@launch
                    if (!isAdded) return@launch
                    val v = binding?.root ?: view
                    if (v != null) {
                        ScitraNotify.success(v, R.string.path_routing_applied)
                    } else {
                        ScitraNotify.success(this@TunnelDetailFragment, R.string.path_routing_applied)
                    }
                    updatePathRoutingSummary(tunnel)
                    updateFlows()
                } catch (t: kotlinx.coroutines.CancellationException) {
                    throw t
                } catch (t: Exception) {
                    if (isAdded) {
                        val v = binding?.root ?: view
                        val msg = context?.getString(R.string.policy_card_save_error) ?: "Failed to save path policies"
                        if (v != null) ScitraNotify.error(v, msg)
                        else ScitraNotify.error(this@TunnelDetailFragment, msg)
                        context?.let { showPolicyError(it, t) }
                    }
                }
            }
        }

        binding.cardPathRouting.setOnClickListener { openPathRouting() }
        childFragmentManager.setFragmentResultListener(AppListDialogFragment.REQUEST_SELECTION, viewLifecycleOwner) { _, bundle ->
            val apps = bundle.getStringArray(AppListDialogFragment.KEY_SELECTED_APPS) ?: return@setFragmentResultListener
            saveApps(apps.asList(), bundle.getBoolean(AppListDialogFragment.KEY_IS_EXCLUDED))
        }
        binding.ipSection.cardTunnelApps.setOnClickListener { openAppSelection() }
        updateScionFlowsVisibility(binding)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    updateStats()
                    updateTimer()
                    updateSCIONInfo()
                    updateFlows()
                    delay(1000)
                }
            }
        }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        updateMockToggle()
    }

    override fun onSelectedTunnelChanged(oldTunnel: ObservableTunnel?, newTunnel: ObservableTunnel?) {
        val binding = binding ?: return
        binding.tunnel = newTunnel
        if (newTunnel == null) {
            binding.config = null
            showIpInfo(binding)
            updateScionFlowsVisibility(binding)
        } else {
            binding.config = null
            showIpInfo(binding)
            updateScionFlowsVisibility(binding)
            lifecycleScope.launch {
                try {
                    val config = newTunnel.getConfigAsync()
                    binding.config = config
                } catch (_: Throwable) {
                    binding.config = null
                }
                val currentBinding = this@TunnelDetailFragment.binding ?: return@launch
                showIpInfo(currentBinding)
                updateScionFlowsVisibility(currentBinding)
                if (isScionTunnel(currentBinding)) {
                    updateFlows()
                }
            }
        }
        // Reset timer, speed, and flows on tunnel change
        lastState = Tunnel.State.TOGGLE
        connectedSinceMillis = 0L
        lastRxBytes = 0L
        lastTxBytes = 0L
        lastStatsTimeMillis = 0L
        lastFlowCount = 0
        lastAllFlows = emptyList()
        lastFlowRows = emptyMap()
        flowRateCalculator.reset()
        lastFlowPollTime = 0L
        showAllFlows = false
        selectedGroupKey = null
        lastSCIONInfo = null
        technicalDetailsExpanded = false
        applyTechnicalDetailsVisibility(binding)
        binding.throughputSparkline.clear()
        binding.flowsSummary.visibility = View.GONE
        lifecycleScope.launch { updateStats() }
        updatePathRoutingSummary(newTunnel)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        binding ?: return
        binding!!.fragment = this
        onSelectedTunnelChanged(null, selectedTunnel)
        super.onViewStateRestored(savedInstanceState)
    }

    // ─── Navigation ─────────────────────────────────────────

    fun onBackPressed(@Suppress("UNUSED_PARAMETER") view: View) {
        if (selectedGroupKey != null) {
            selectedGroupKey = null
            renderFilteredFlows(lastAllFlows)
            return
        }
        activity?.onBackPressedDispatcher?.onBackPressed()
    }

    fun onEditClick(view: View) {
        val parentFm = parentFragmentManager
        val containerId =
            if (parentFm.findFragmentById(R.id.detail_container) != null) {
                R.id.detail_container
            } else {
                R.id.list_detail_container
            }

        parentFm.beginTransaction()
            .replace(containerId, TunnelEditorFragment())
            .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
            .addToBackStack(null)
            .commit()
    }

    fun onSeeAllFlows(@Suppress("UNUSED_PARAMETER") view: View) {
        showAllFlows = !showAllFlows
        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] onSeeAllFlows clicked: showAllFlows is now $showAllFlows")
        renderFilteredFlows(lastAllFlows)
    }

    private fun openPathRouting() {
        val tunnel = selectedTunnel ?: return
        PathRoutingLauncher.open(this, tunnel)
    }

    private fun updatePathRoutingSummary(tunnel: ObservableTunnel?) {
        val b = binding ?: return
        if (tunnel == null) return
        lifecycleScope.launch {
            val summary = TunnelPolicyHelper.getPolicySummary(tunnel)
            val currentBinding = binding ?: return@launch
            val res = currentBinding.root.resources
            val text = PathRoutingLauncher.summaryText(res, summary.matcherCount, summary.customPolicyCount)
            currentBinding.tvPathRoutingSummary.text = text
            currentBinding.cardPathRouting.contentDescription = PathRoutingLauncher.entryContentDescription(res, text)
        }
    }

    fun onFlowItemClicked(flow: FlowDto) {
        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] onFlowItemClicked: flow id=${flow.id}, egressKind='${flow.egressKind}', enum=${flow.egressKindEnum}, isSCION=${flow.isSCION}")
        if (!isScionTunnel() || flow.egressKindEnum != FlowEgressKind.SCION) {
            FlowLog.w("[FLOW-DEBUG] [TunnelDetail] onFlowItemClicked: IGNORED because flow is NOT SCION (${flow.egressKindEnum}) or tunnel is IP-only")
            return
        }
        val tunnel = binding?.tunnel ?: run {
            FlowLog.w("[FLOW-DEBUG] [TunnelDetail] onFlowItemClicked: binding.tunnel is null")
            return
        }
        val parentFm = parentFragmentManager
        val containerId = if (parentFm.findFragmentById(R.id.detail_container) != null) {
            R.id.detail_container
        } else {
            R.id.list_detail_container
        }
        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] Navigating to FlowDetailsFragment for flowId=${flow.id}")
        parentFm.beginTransaction()
            .replace(containerId, FlowDetailsFragment.newInstance(flow.id))
            .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
            .addToBackStack(null)
            .commit()
    }

    fun onToggleFlowFilter(view: View) {
        showAllFlows = !showAllFlows
        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] onToggleFlowFilter clicked: showAllFlows is now $showAllFlows")
        renderFilteredFlows(lastAllFlows)
    }

    // ─── Technical details ──────────────────────────────────

    fun onToggleTechnicalDetails(@Suppress("UNUSED_PARAMETER") view: View) {
        technicalDetailsExpanded = !technicalDetailsExpanded
        val binding = binding ?: return
        applyTechnicalDetailsVisibility(binding)
    }

    private fun applyTechnicalDetailsVisibility(binding: TunnelDetailFragmentBinding) {
        val available = lastSCIONInfo != null
        binding.btnTechInfo.visibility = if (available) View.VISIBLE else View.GONE
        binding.scionInfoSection.visibility =
            if (available && technicalDetailsExpanded) View.VISIBLE else View.GONE
        binding.btnTechInfo.contentDescription = getString(
            if (technicalDetailsExpanded) R.string.hide_technical_details else R.string.show_technical_details
        )
        val tint = if (technicalDetailsExpanded) R.color.scitra_primary else R.color.scitra_on_surface_variant
        binding.btnTechInfo.setColorFilter(ContextCompat.getColor(binding.root.context, tint))
    }

    // ─── Timer ──────────────────────────────────────────────

    private fun updateTimer() {
        val binding = binding ?: return
        val tunnel = binding.tunnel ?: return

        if (tunnel.state == Tunnel.State.UP) {
            if (connectedSinceMillis == 0L) {
                connectedSinceMillis = System.currentTimeMillis()
            }
            val elapsed = System.currentTimeMillis() - connectedSinceMillis
            val seconds = (elapsed / 1000) % 60
            val minutes = (elapsed / (1000 * 60)) % 60
            val hours = (elapsed / (1000 * 60 * 60))
            binding.uptimeTimer.text = String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            connectedSinceMillis = 0L
            binding.uptimeTimer.text = "00:00:00"
        }
    }

    // ─── Stats Polling ──────────────────────────────────────

    private suspend fun updateStats() {
        val binding = binding ?: return
        val tunnel = binding.tunnel ?: return
        if (!isResumed) return
        val state = tunnel.state
        if (state != Tunnel.State.UP && lastState == state) return
        lastState = state

        if (state != Tunnel.State.UP) {
            showRates(binding, 0.0, 0.0)
            binding.throughputSparkline.clear()
            binding.statusIcon.setColorFilter(ContextCompat.getColor(requireContext(), R.color.scitra_outline))
            lastRxBytes = 0L
            lastTxBytes = 0L
            lastStatsTimeMillis = 0L
            resetConnection(binding)
            return
        } else {
            binding.statusIcon.setColorFilter(ContextCompat.getColor(requireContext(), R.color.scitra_primary))
        }

        try {
            val statistics = tunnel.getStatisticsAsync()

            // Aggregate all peer stats
            var totalRx = 0L
            var totalTx = 0L
            for (publicKey in statistics.peers()) {
                val peerStats = statistics.peer(publicKey) ?: continue
                totalRx += peerStats.rxBytes
                totalTx += peerStats.txBytes
            }

            // Same conversion and formatter as the per-app rates (bits/s, SI prefixes).
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastStatsTimeMillis > 0) {
                val elapsedMs = now - lastStatsTimeMillis
                if (elapsedMs > 0) {
                    val rxBps = FlowRateFormatter.bitsPerSecond(totalRx - lastRxBytes, elapsedMs)
                    val txBps = FlowRateFormatter.bitsPerSecond(totalTx - lastTxBytes, elapsedMs)
                    showRates(binding, rxBps, txBps)
                    binding.throughputSparkline.push(rxBps, txBps)
                }
            }
            lastRxBytes = totalRx
            lastTxBytes = totalTx
            lastStatsTimeMillis = now
            if (binding.ipInfo != null) showConnection(binding, statistics)

        } catch (_: Throwable) {
            // Silently ignore
        }
    }

    // ─── IP tunnels ─────────────────────────────────────────

    /** Shows the connection card for an IP tunnel, and hides it for any other. */
    private fun showIpInfo(binding: TunnelDetailFragmentBinding) {
        val res = binding.root.resources
        val config = binding.config?.takeIf { !it.`interface`.isScionEnabled }
        binding.ipInfo = config?.let { ipTunnelInfo(res, it) }

        val rows = binding.ipSection.ipPeers
        rows.removeAllViews()
        if (config != null && config.peers.size > 1) {
            val inflater = LayoutInflater.from(rows.context)
            for (peer in config.peers) {
                val row = inflater.inflate(R.layout.tunnel_ip_peer, rows, false)
                row.findViewById<TextView>(R.id.peer_name).text = peer.endpoint.map { it.toString() }.orElse(peer.publicKey.toBase64())
                row.findViewById<TextView>(R.id.peer_routed).text = routedText(res, peer)
                rows.addView(row)
            }
        }
        resetConnection(binding)
    }

    private fun resetConnection(binding: TunnelDetailFragmentBinding) {
        handshakeMonitor.reset()
        val state = when {
            binding.ipInfo == null -> null
            binding.config?.peers.isNullOrEmpty() -> ConnectionState.NO_PEER
            else -> ConnectionState.CONNECTING
        }
        binding.connection = state
        binding.connectionDetail = state?.let { connectionDetail(it, 0L) }
        binding.ipSection.session = null
        for (i in 0 until binding.ipSection.ipPeers.childCount)
            binding.ipSection.ipPeers.getChildAt(i).findViewById<View>(R.id.peer_status).visibility = View.GONE
    }

    private fun showConnection(binding: TunnelDetailFragmentBinding, statistics: Statistics) {
        val peers = binding.config?.peers.orEmpty()
        if (peers.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val wallClock = System.currentTimeMillis()
        var best = ConnectionState.WAITING
        var latestHandshake = 0L
        peers.forEachIndexed { index, peer ->
            val stats = statistics.peer(peer.publicKey) ?: return@forEachIndexed
            val handshake = stats.latestHandshakeEpochMillis
            val state = handshakeMonitor.update(peer.publicKey, stats.rxBytes, stats.txBytes, handshake, now, wallClock)
            best = maxOf(best, state)
            latestHandshake = maxOf(latestHandshake, handshake)
            binding.ipSection.ipPeers.getChildAt(index)?.findViewById<TextView>(R.id.peer_status)?.apply {
                text = "${connectionDetail(state, handshake)}\n${transferText(stats.rxBytes, stats.txBytes)}"
                visibility = View.VISIBLE
            }
        }
        binding.connection = best
        binding.connectionDetail = connectionDetail(best, latestHandshake)
        binding.ipSection.session = transferText(statistics.totalRx(), statistics.totalTx())
    }

    private fun connectionDetail(state: ConnectionState, handshake: Long): String = when (state) {
        ConnectionState.NO_PEER -> getString(R.string.status_no_peer_detail)
        ConnectionState.WAITING -> getString(R.string.status_waiting_detail)
        ConnectionState.NO_RESPONSE -> getString(R.string.status_no_response_detail)
        ConnectionState.CONNECTING -> getString(R.string.status_connecting_detail)
        ConnectionState.CONNECTED -> getString(R.string.status_connected_detail, QuantityFormatter.formatEpochAgo(handshake))
    }

    private fun transferText(rxBytes: Long, txBytes: Long): String = getString(
        R.string.connection_transfer,
        QuantityFormatter.formatBytes(rxBytes),
        QuantityFormatter.formatBytes(txBytes),
    )

    private fun openAppSelection() {
        val iface = binding?.config?.`interface` ?: return
        val isExcluded = iface.includedApplications.isEmpty()
        val apps = if (isExcluded) iface.excludedApplications else iface.includedApplications
        AppListDialogFragment.newInstance(ArrayList(apps), isExcluded).show(childFragmentManager, null)
    }

    private fun saveApps(apps: List<String>, excluded: Boolean) {
        val tunnel = selectedTunnel ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                saveTunnelApps(tunnel, apps, excluded)
                val binding = binding ?: return@launch
                binding.config = tunnel.getConfigAsync()
                showIpInfo(binding)
                ScitraNotify.success(binding.root, R.string.tunnel_apps_saved)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                binding?.let { ScitraNotify.error(it.root, getString(R.string.tunnel_apps_save_error, ErrorMessages[e])) }
            }
        }
    }

    /** Fills the download/upload stat tiles (number + "unit arrow label"). */
    private fun showRates(binding: TunnelDetailFragmentBinding, downBps: Double, upBps: Double) {
        bindRateTile(binding.downloadSpeed, binding.downloadUnit, downBps, DOWN_ARROW, R.string.stat_download)
        bindRateTile(binding.uploadSpeed, binding.uploadUnit, upBps, UP_ARROW, R.string.stat_upload)
    }

    private fun bindRateTile(valueView: TextView, unitView: TextView, bps: Double, arrow: String, labelRes: Int) {
        val (value, unit) = FlowRateFormatter.formatBitsPerSecParts(bps)
        val label = getString(labelRes)
        valueView.text = value
        unitView.text = "$unit $arrow $label"
        valueView.contentDescription = "$label $value $unit"
        unitView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** "3 apps · 3 flows · TX 4.1 MB · RX 9.8 MB" (apps part omitted at flow level). */
    private fun showFlowsSummary(binding: TunnelDetailFragmentBinding, appCount: Int?, flows: List<FlowDto>) {
        val res = binding.root.resources
        val parts = mutableListOf<String>()
        if (appCount != null) parts += res.getQuantityString(R.plurals.flows_summary_apps, appCount, appCount)
        parts += res.getQuantityString(R.plurals.flows_summary_flows, flows.size, flows.size)
        parts += res.getString(
            R.string.flows_summary_totals,
            FlowRateFormatter.formatTotalBytes(flows.sumOf { it.txBytes }),
            FlowRateFormatter.formatTotalBytes(flows.sumOf { it.rxBytes }),
        )
        binding.flowsSummary.text = parts.joinToString(" · ")
        binding.flowsSummary.visibility = View.VISIBLE
    }

    private fun isScionTunnel(binding: TunnelDetailFragmentBinding? = this.binding): Boolean =
        binding?.config?.`interface`?.tunnelMode?.isScion == true

    private fun updateScionFlowsVisibility(binding: TunnelDetailFragmentBinding) {
        val showScion = isScionTunnel(binding)
        binding.flowsSection.visibility = if (showScion) View.VISIBLE else View.GONE
        if (!showScion) {
            binding.tvSwitchFlowView.visibility = View.GONE
        }
    }

    // ─── Flow Polling ──────────────────────────────────────

    private suspend fun updateFlows() {
        val binding = binding ?: return
        val tunnel = binding.tunnel ?: return
        if (!isResumed) return
        if (!isScionTunnel(binding)) {
            updateScionFlowsVisibility(binding)
            lastAllFlows = emptyList()
            lastFlowCount = -1
            return
        }
        binding.flowsSection.visibility = View.VISIBLE
        if (tunnel.state != Tunnel.State.UP) {
            FlowLog.d("[FLOW-DEBUG] [TunnelDetail] updateFlows: tunnel state is ${tunnel.state} (not UP)")
            flowRateCalculator.reset()
            lastAllFlows = emptyList()
            lastFlowRows = emptyMap()
            if (lastFlowCount != -1) {
                updateFilterButton(binding)
                showFlowEmptyState(binding, R.string.tunnel_not_running)
                lastFlowCount = -1
            }
            return
        }

        val backend = resolveBackend()
        if (backend == null) {
            FlowLog.w("[FLOW-DEBUG] [TunnelDetail] updateFlows: resolveBackend() returned null")
            if (lastFlowCount != -1) {
                updateFilterButton(binding)
                showFlowEmptyState(binding, R.string.tunnel_not_running)
                lastFlowCount = -1
            }
            return
        }
        val repo = flowRepository ?: RealFlowRepository(backend).also { flowRepository = it }

        try {
            val result = repo.getFlows(tunnel)
            val flows = result.getOrNull()
            if (flows == null) {
                val err = result.exceptionOrNull()
                FlowLog.w("[FLOW-DEBUG] [TunnelDetail] updateFlows: repo.getFlows returned NULL/FAILURE: ${err?.message}", err)
                showFlowEmptyState(binding, R.string.no_active_flows)
                lastFlowCount = -1
                return
            }
            FlowLog.d("[FLOW-DEBUG] [TunnelDetail] updateFlows: received ${flows.size} flows from repo")
            lastAllFlows = flows
            lastFlowRows = FlowSortFilter.computeRowData(flows, flowRateCalculator, statusColorMap)
                .associateBy { it.flow.id }
            renderFilteredFlows(flows)
            lastFlowPollTime = System.currentTimeMillis()
        } catch (e: Exception) {
            FlowLog.e("[FLOW-DEBUG] [TunnelDetail] updateFlows: EXCEPTION caught: ${e.message}", e)
            showFlowEmptyState(binding, R.string.no_active_flows)
            lastFlowCount = -1
        }
    }

    private fun renderFilteredFlows(flows: List<FlowDto>) {
        val binding = binding ?: return
        if (!isScionTunnel(binding)) {
            updateScionFlowsVisibility(binding)
            return
        }
        binding.flowsSection.visibility = View.VISIBLE
        binding.tvSwitchFlowView.visibility = View.VISIBLE
        updateFilterButton(binding)

        val filtered = if (showAllFlows) flows else FlowSortFilter.filterSCIONOnly(flows)
        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] renderFilteredFlows: totalInput=${flows.size}, showAllFlows=$showAllFlows, filtered=${filtered.size}, selectedApp=$selectedGroupKey")

        if (filtered.isEmpty()) {
            val msgRes = when {
                flows.isEmpty() -> R.string.no_active_flows
                !showAllFlows -> R.string.no_active_scion_flows
                else -> R.string.no_active_flows
            }
            val msgStr = if (msgRes == R.string.no_active_scion_flows) "no_active_scion_flows" else "no_active_flows"
            FlowLog.d("[FLOW-DEBUG] [TunnelDetail] renderFilteredFlows: filtered list is EMPTY! Showing empty state: '$msgStr'")
            showFlowEmptyState(binding, msgRes)
            lastFlowCount = -1
            return
        }

        val currentSelectedApp = selectedGroupKey
        val resolver = flowAppResolver ?: FlowAppResolver(requireContext()).also { flowAppResolver = it }

        lifecycleScope.launch {
            resolver.ensureInitialized()

            if (currentSelectedApp == null) {
                // Level 1: App view
                binding.appBreadcrumbBar.visibility = View.GONE
                binding.flowsContainer.visibility = View.GONE
                binding.appsContainer.visibility = View.VISIBLE
                binding.colHeaderFirst.text = getString(R.string.flow_header_app)
                binding.flowsSectionTitle.text = if (showAllFlows) getString(R.string.all_active_apps) else getString(R.string.apps_routing_scion)

                val appGroups = resolver.groupFlowsByApp(filtered.mapNotNull { lastFlowRows[it.id] })
                val appsContainer = binding.appsContainer
                appsContainer.removeAllViews()

                if (appGroups.isEmpty()) {
                    FlowLog.w("[FLOW-DEBUG] [TunnelDetail] Level 1 (App View): appGroups is EMPTY after grouping!")
                    showFlowEmptyState(binding, R.string.no_active_flows)
                    lastFlowCount = 0
                    return@launch
                }

                FlowLog.d("[FLOW-DEBUG] [TunnelDetail] Level 1 (App View): displaying ${appGroups.size} app groups")
                val inflater = LayoutInflater.from(appsContainer.context)
                val ctx = appsContainer.context
                val defaultIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_globe)

                for (group in appGroups) {
                    val rowView = inflater.inflate(R.layout.scitra_app_flow_row, appsContainer, false)
                    val iconView = rowView.findViewById<ImageView>(R.id.app_row_icon)
                    val nameView = rowView.findViewById<TextView>(R.id.app_row_name)
                    val countView = rowView.findViewById<TextView>(R.id.app_row_flows_count)
                    val txView = rowView.findViewById<TextView>(R.id.app_row_tx)
                    val rxView = rowView.findViewById<TextView>(R.id.app_row_rx)

                    iconView.setImageDrawable(group.appInfo.icon ?: defaultIcon)
                    nameView.text = group.appInfo.appName
                    val flowPlural = if (group.flows.size == 1) "flow" else "flows"
                    val subtitle = group.appInfo.subtitle
                    countView.text = if (subtitle.isEmpty()) "${group.flows.size} $flowPlural" else "${group.flows.size} $flowPlural · $subtitle"
                    txView.text = group.txRateText
                    rxView.text = group.rxRateText

                    rowView.setOnClickListener {
                        FlowLog.d("[FLOW-DEBUG] [TunnelDetail] App group clicked: ${group.appInfo.packageName}")
                        selectedGroupKey = group.appInfo.packageName
                        renderFilteredFlows(lastAllFlows)
                    }
                    appsContainer.addView(rowView)
                }
                showFlowsSummary(binding, appGroups.size, filtered)
                lastFlowCount = appGroups.size
            } else {
                // Level 2: Flow drill-down for selected app
                binding.appBreadcrumbBar.visibility = View.VISIBLE
                binding.appsContainer.visibility = View.GONE
                binding.flowsContainer.visibility = View.VISIBLE
                binding.colHeaderFirst.text = getString(R.string.flow_header_remote)
                binding.flowsSectionTitle.text = if (showAllFlows) getString(R.string.all_matched_flows) else getString(R.string.matched_flows)

                val appInfo = resolver.resolveAppForPackage(currentSelectedApp)
                binding.breadcrumbAppName.text = appInfo.appName
                val defaultIcon = ContextCompat.getDrawable(binding.root.context, R.drawable.ic_globe)
                binding.breadcrumbAppIcon.setImageDrawable(appInfo.icon ?: defaultIcon)

                val matchedFlows = filtered.filter { flow ->
                    resolver.resolveAppForFlow(flow).packageName == currentSelectedApp
                }
                FlowLog.d("[FLOW-DEBUG] [TunnelDetail] Level 2 (DrillDown): selectedApp=$currentSelectedApp, matchedFlows=${matchedFlows.size} (of ${filtered.size} filtered flows)")

                val flowsContainer = binding.flowsContainer
                flowsContainer.removeAllViews()

                if (matchedFlows.isEmpty()) {
                    FlowLog.w("[FLOW-DEBUG] [TunnelDetail] Level 2 (DrillDown): NO flows matched app '$currentSelectedApp'!")
                    showFlowEmptyState(binding, R.string.no_active_app_flows)
                    lastFlowCount = 0
                    return@launch
                }

                val rowDataList = matchedFlows.mapNotNull { lastFlowRows[it.id] }
                val sorted = rowDataList.sortedWith(
                    compareByDescending<FlowRowData> { it.rates.combinedBitsPerSec }
                        .thenByDescending { it.rates.combinedPktsPerSec }
                        .thenByDescending { parseLastSeenEpoch(it.flow.lastSeen) }
                        .thenBy { it.flow.id }
                )
                val inflater = LayoutInflater.from(flowsContainer.context)
                val ctx = flowsContainer.context

                for (rowData in sorted) {
                    val row = FlowRowBinder.bindFlowRow(flowsContainer, rowData, inflater, ctx) { data ->
                        onFlowItemClicked(data.flow)
                    }
                    flowsContainer.addView(row)
                }
                showFlowsSummary(binding, null, matchedFlows)
                lastFlowCount = sorted.size
            }
        }
    }

    private fun parseLastSeenEpoch(lastSeen: String?): Long {
        if (lastSeen == null) return 0L
        return try {
            java.time.Instant.parse(lastSeen).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }

    private fun updateFilterButton(binding: TunnelDetailFragmentBinding) {
        val isAppLevel = selectedGroupKey == null
        if (showAllFlows) {
            binding.flowFilterText.text = if (isAppLevel) getString(R.string.show_scion_apps_only) else getString(R.string.show_scion_flows_only)
            binding.tvSwitchFlowView.text = if (isAppLevel) getString(R.string.show_scion_apps_only) else getString(R.string.show_scion_flows_only)
        } else {
            binding.flowFilterText.text = getString(R.string.filter_show_all)
            binding.tvSwitchFlowView.text = if (isAppLevel) getString(R.string.show_all_active_apps) else getString(R.string.show_all_active_flows)
        }
    }

    private fun showFlowEmptyState(binding: TunnelDetailFragmentBinding, msgResId: Int) {
        binding.appsContainer.removeAllViews()
        binding.flowsContainer.removeAllViews()
        binding.tvSwitchFlowView.visibility = View.GONE
        binding.flowsSummary.visibility = View.GONE
        val activeContainer = if (selectedGroupKey == null) {
            binding.appBreadcrumbBar.visibility = View.GONE
            binding.appsContainer.visibility = View.VISIBLE
            binding.flowsContainer.visibility = View.GONE
            binding.appsContainer
        } else {
            binding.appBreadcrumbBar.visibility = View.VISIBLE
            binding.appsContainer.visibility = View.GONE
            binding.flowsContainer.visibility = View.VISIBLE
            binding.flowsContainer
        }
        val context = activeContainer.context
        val msg = context.getString(msgResId)
        val tv = TextView(context).apply {
            text = msg
            setTextColor(ContextCompat.getColor(context, R.color.scitra_on_surface_variant))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.text_body))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8; bottomMargin = 8 }
        }
        activeContainer.addView(tv)
    }

    private suspend fun resolveBackend(): GoBackend? {
        return try {
            val backend = com.wireguard.android.Application.getBackend()
            backend as? GoBackend
        } catch (_: Exception) {
            null
        }
    }

    // ─── SCION Info Polling ────────────────────────────────

    private suspend fun updateSCIONInfo() {
        val binding = binding ?: return
        val tunnel = binding.tunnel ?: return
        if (!isResumed) return
        if (tunnel.state != Tunnel.State.UP || binding.config?.`interface`?.tunnelMode?.isScion != true) {
            lastSCIONInfo = null
            applyTechnicalDetailsVisibility(binding)
            return
        }

        val backend = resolveBackend() ?: return
        try {
            val raw = withContext(Dispatchers.IO) { backend.getSCIONInfo() }
            val info = parseSCIONInfo(raw)
            lastSCIONInfo = info
            applyTechnicalDetailsVisibility(binding)

            binding.scionLocalIa.text = info.localIA

            val bindParts = mutableListOf<String>()
            info.localIPv4?.let { bindParts.add(it) }
            info.localIPv6?.let { bindParts.add(it) }
            info.portRange?.let { bindParts.add("ports $it") }
            binding.scionBindAddr.text = bindParts.joinToString(" · ")

            binding.scionBrAddr.text = if (!info.brAddr.isNullOrEmpty()) {
                "BR ${info.brAddr}"
            } else {
                ""
            }

            // Compute flow totals from lastAllFlows
            var totalTx = 0L
            var totalRx = 0L
            for (f in lastAllFlows.filter { it.isSCION }) {
                totalTx += f.txBytes
                totalRx += f.rxBytes
            }
            binding.scionFlowTotals.text =
                "TX ${FlowRateFormatter.formatTotalBytes(totalTx)} · RX ${FlowRateFormatter.formatTotalBytes(totalRx)}"
        } catch (_: Exception) {
            lastSCIONInfo = null
            applyTechnicalDetailsVisibility(binding)
        }
    }

    // ─── Mock / Live Mode Toggle ─────────────────────────────

    fun setMockMode(enableMock: Boolean) {
        if (!com.wireguard.android.BuildConfig.DEBUG) return
        val wasMock = GoBackend.isMockMode()
        if (enableMock) {
            // When switching to Mock, present the centered informative dialog
            showMockScenarioSheet()
        } else {
            if (wasMock) {
                GoBackend.setMockMode(false)
                updateMockToggle()
                lifecycleScope.launch {
                    updateSCIONInfo()
                    updateFlows()
                }
                val v = binding?.root ?: view
                if (v != null) {
                    ScitraNotify.info(v, "Switched to Live traffic")
                } else {
                    context?.let { ScitraNotify.info(it, "Switched to Live traffic") }
                }
            }
        }
    }

    fun showMockScenarioSheet() {
        if (!com.wireguard.android.BuildConfig.DEBUG) return
        val dialog = MockScenarioDialogFragment.newInstance()
        dialog.onScenarioChanged = {
            updateMockToggle()
            lifecycleScope.launch {
                updateSCIONInfo()
                updateFlows()
            }
            val msg = if (GoBackend.isMockMode()) "Mock traffic simulation enabled" else "Switched to Live traffic"
            val v = binding?.root ?: view
            if (v != null) {
                ScitraNotify.info(v, msg)
            } else {
                context?.let { ScitraNotify.info(it, msg) }
            }
        }
        dialog.onDismissCallback = {
            updateMockToggle()
        }
        dialog.show(parentFragmentManager, MockScenarioDialogFragment.TAG)
    }

    private fun updateMockToggle() {
        val binding = binding ?: return
        if (!com.wireguard.android.BuildConfig.DEBUG) {
            binding.tabMock.visibility = View.GONE
            binding.tabLive.visibility = View.GONE
            binding.mockModeSelector.visibility = View.GONE
            return
        }
        val isMock = GoBackend.isMockMode()
        val context = context ?: return

        if (isMock) {
            binding.tabMock.setBackgroundResource(R.drawable.scitra_tab_selected_bg)
            binding.tabMock.setTextColor(ContextCompat.getColor(context, R.color.scitra_on_primary))
            binding.tabLive.background = null
            binding.tabLive.setTextColor(ContextCompat.getColor(context, R.color.scitra_on_surface_variant))
        } else {
            binding.tabLive.setBackgroundResource(R.drawable.scitra_tab_selected_bg)
            binding.tabLive.setTextColor(ContextCompat.getColor(context, R.color.scitra_on_primary))
            binding.tabMock.background = null
            binding.tabMock.setTextColor(ContextCompat.getColor(context, R.color.scitra_on_surface_variant))
        }
    }

    companion object {
        private const val TAG = "WireGuard/TunnelDetailFragment"
        private const val DOWN_ARROW = "↓"
        private const val UP_ARROW = "↑"
    }
}
