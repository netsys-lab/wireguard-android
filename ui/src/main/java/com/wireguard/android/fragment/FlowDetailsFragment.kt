package com.wireguard.android.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentTransaction
import com.wireguard.android.Application
import com.wireguard.android.R
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.wireguard.android.model.FlowContextState
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.model.PathPreviewUiModel
import com.wireguard.android.model.PathSectionState
import com.wireguard.android.model.PolicyState
import com.wireguard.android.util.PathPolicyParser
import com.wireguard.android.util.PathPreviewCardBinder
import com.wireguard.android.util.PathRoutingLauncher
import com.wireguard.android.util.QuantityFormatter
import com.wireguard.android.util.applySystemBarPadding
import com.wireguard.android.util.FlowLog
import com.wireguard.android.util.TunnelPolicyHelper
import com.wireguard.android.util.showPolicyError
import com.wireguard.android.util.createFlowPathRepositoryProvider
import com.wireguard.android.util.isBlocked
import com.wireguard.android.util.policyBadge
import com.wireguard.android.util.policyBadgeTint
import com.wireguard.android.util.policyDescription
import com.wireguard.android.viewmodel.FlowPathViewModel
import kotlinx.coroutines.launch
import com.wireguard.android.util.ScitraNotify

class FlowDetailsFragment : BaseFragment() {

    var viewModel: FlowPathViewModel? = null
        private set

    // State caching to avoid redundant re-renders
    private var currentVisibleState: String? = null
    private var lastRenderedFingerprint: String? = null
    private var lastRenderedPolicyName: String? = null
    private var lastRenderedOverrideState: com.wireguard.android.model.OverrideState? = null
    private var lastRenderedBrokenSince: java.time.Instant? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        return inflater.inflate(R.layout.flow_details_fragment, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.applySystemBarPadding(left = true, top = true, right = true)
        view.findViewById<View>(R.id.flow_scroll).applySystemBarPadding(bottom = true)

        currentVisibleState = null
        lastRenderedFingerprint = null
        lastRenderedPolicyName = null
        lastRenderedOverrideState = null
        lastRenderedBrokenSince = null

        view.findViewById<View>(R.id.btn_back).setOnClickListener {
            activity?.onBackPressedDispatcher?.onBackPressed()
        }

        // Path Routing result
        childFragmentManager.setFragmentResultListener(
            PathRoutingDialogFragment.REQUEST_KEY_PATH_ROUTING,
            viewLifecycleOwner
        ) { _, bundle ->
            val json = bundle.getString(PathRoutingDialogFragment.KEY_RESULT_JSON) ?: return@setFragmentResultListener
            val targetName = bundle.getString(PathRoutingDialogFragment.KEY_RESULT_TUNNEL_NAME)
            val targetTunnel = selectedTunnel ?: return@setFragmentResultListener
            if (targetName != null && targetName != targetTunnel.name) return@setFragmentResultListener
            lifecycleScope.launch {
                try {
                    TunnelPolicyHelper.savePolicyJson(targetTunnel, json)
                    if (!isAdded) return@launch
                    ScitraNotify.success(this@FlowDetailsFragment, R.string.path_routing_applied)
                    updatePolicyDescription()
                    viewModel?.loadPaths()
                } catch (t: kotlinx.coroutines.CancellationException) {
                    throw t
                } catch (t: Exception) {
                    if (isAdded) {
                        val msg = context?.getString(R.string.policy_card_save_error) ?: "Failed to save path policies"
                        ScitraNotify.error(this@FlowDetailsFragment, msg)
                        context?.let { showPolicyError(it, t) }
                    }
                }
            }
        }

        val tunnel = selectedTunnel
        val flowId = arguments?.getLong(ARG_FLOW_ID, -1L) ?: -1L
        FlowLog.d("[FLOW-DEBUG] [FlowDetails] onViewCreated: flowId=$flowId, tunnel=${tunnel?.name}")
        if (tunnel == null || flowId < 0) {
            FlowLog.w("[FLOW-DEBUG] [FlowDetails] onViewCreated: Invalid tunnel or flowId! tunnel=$tunnel, flowId=$flowId")
            showState("error")
            return
        }

        // Avoid runBlocking on main thread — use coroutine suspension instead
        lifecycleScope.launch {
            try {
                val provider = createFlowPathRepositoryProvider(requireContext())
                val flowRepo = provider.createFlowRepository(tunnel)
                val flowPathRepo = provider.createFlowPathRepository(tunnel)
                val factory = FlowPathViewModel.Factory(
                    flowRepository = flowRepo,
                    flowPathRepository = flowPathRepo,
                    tunnel = tunnel,
                    flowId = flowId,
                    flowSnapshot = null,
                )
                viewModel = ViewModelProvider(requireActivity(), factory).get(FlowPathViewModel::class.java)
                viewModel!!.reinit(tunnel, flowId)
                observeViewModel()
            } catch (e: Exception) {
                showState("error")
            }
        }
    }

    override fun onDestroyView() {
        currentVisibleState = null
        lastRenderedFingerprint = null
        lastRenderedPolicyName = null
        lastRenderedOverrideState = null
        lastRenderedBrokenSince = null
        super.onDestroyView()
    }

    private fun observeViewModel() {
        val vm = viewModel ?: return
        lifecycleScope.launch {
            vm.flowContext.collect { ctx ->
                when (ctx) {
                    is FlowContextState.Loading -> showState("loading")
                    is FlowContextState.Error -> showState("error")
                    is FlowContextState.Ready -> renderFlowContext(ctx)
                }
            }
        }
        lifecycleScope.launch {
            vm.pathSection.collect { section ->
                when (section) {
                    is PathSectionState.Loading -> showState("loading")
                    is PathSectionState.Pending -> showState("loading")
                    is PathSectionState.Empty -> showState("no_paths")
                    is PathSectionState.Error -> showState("error")
                    is PathSectionState.Ready -> renderPathSection(section)
                }
            }
        }
    }

    private fun showState(state: String) {
        val v = view ?: return
        if (state == currentVisibleState) return
        currentVisibleState = state
        v.findViewById<View>(R.id.flow_loading_view)?.visibility =
            if (state == "loading") View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.flow_error_view)?.visibility =
            if (state == "error") View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.flow_empty_view)?.visibility =
            if (state == "no_paths") View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.flow_content_view)?.visibility =
            if (state == "active") View.VISIBLE else View.GONE
    }

    private fun renderFlowContext(ctx: FlowContextState.Ready) {
        val v = view ?: return
        showState("active")
        updateOverrideButton(v)
        v.findViewById<TextView>(R.id.flow_title).text =
            getString(R.string.scion_flow_label, ctx.flowId)
        v.findViewById<TextView>(R.id.flow_status_badge).text =
            getString(R.string.flow_state_active)
        v.findViewById<TextView>(R.id.flow_tx_rate).text = formatBitRate(ctx.txRateBitsPerSec)
        v.findViewById<TextView>(R.id.flow_tx_packets).text = formatPacketRate(ctx.txRatePacketsPerSec)
        v.findViewById<TextView>(R.id.flow_tx_total).text = getString(R.string.flow_traffic_total,
            QuantityFormatter.formatBytes(ctx.txBytes), ctx.txPackets)
        v.findViewById<TextView>(R.id.flow_rx_rate).text = formatBitRate(ctx.rxRateBitsPerSec)
        v.findViewById<TextView>(R.id.flow_rx_packets).text = formatPacketRate(ctx.rxRatePacketsPerSec)
        v.findViewById<TextView>(R.id.flow_rx_total).text = getString(R.string.flow_traffic_total,
            QuantityFormatter.formatBytes(ctx.rxBytes), ctx.rxPackets)
        v.findViewById<TextView>(R.id.flow_protocol).text = ctx.protocol
        v.findViewById<TextView>(R.id.flow_local_endpoint).text = ctx.localEndpoint
        v.findViewById<TextView>(R.id.flow_dst_ia).text = ctx.destinationIA ?: ""
        v.findViewById<TextView>(R.id.flow_dst_host).text = ctx.remoteEndpoint
        v.findViewById<TextView>(R.id.flow_last_activity).text =
            ctx.lastActivity?.let { QuantityFormatter.formatEpochAgo(it.toEpochMilli()) }
                ?: "—"
    }

    override fun onResume() {
        super.onResume()
        viewModel?.loadPaths()
        lifecycleScope.launch {
            // The summary of the policy comes from the config, which may not be loaded yet.
            try {
                selectedTunnel?.getConfigAsync()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                FlowLog.w("[FLOW-DEBUG] [FlowDetails] onResume: cannot load the config: ${e.message}")
            }
            updatePolicyDescription()
        }
    }

    private fun updatePolicyDescription() {
        val section = viewModel?.pathSection?.value as? PathSectionState.Ready ?: return
        view?.findViewById<TextView>(R.id.policy_description)?.text =
            configuredPolicySummary(section) ?: section.policyDescription()?.let(::getString).orEmpty()
    }

    private fun renderPathSection(section: PathSectionState.Ready) {
        val v = view ?: return
        showState("active")

        v.findViewById<TextView>(R.id.policy_name).text = section.policyName ?: section.policyState.name
        updatePolicyDescription()

        val policyBadge = v.findViewById<TextView>(R.id.policy_state_badge)
        val badge = section.policyBadge()
        policyBadge.visibility = if (badge != null) View.VISIBLE else View.GONE
        policyBadge.text = badge?.let(::getString)
        val badgeTint = section.policyBadgeTint()
        policyBadge.backgroundTintList = badgeTint?.let { ContextCompat.getColorStateList(v.context, it) }
        policyBadge.setTextColor(ContextCompat.getColor(v.context, badgeTint ?: R.color.scitra_success))

        val restoreBtn = v.findViewById<TextView>(R.id.btn_restore_automatic)
        restoreBtn.visibility =
            if (section.overrideState != com.wireguard.android.model.OverrideState.INACTIVE) View.VISIBLE else View.GONE

        updateOverrideButton(v)
        v.findViewById<TextView>(R.id.paths_available_count).text =
            if (section.isBlocked) getString(R.string.policy_blocked_paths)
            else getString(R.string.paths_available, section.paths.size)

        // Diff-based path card rendering: only rebuild if effective path changed or container is empty
        val effectivePath = section.effectivePath ?: section.paths.firstOrNull()
        val newFingerprint = effectivePath?.fingerprint
        val newPolicyName = section.policyName
        val newOverrideState = section.overrideState
        val pathContainer = v.findViewById<LinearLayout>(R.id.current_path_container)
        val newBrokenSince = effectivePath?.brokenSince
        val pathChanged = newFingerprint != lastRenderedFingerprint
                || newBrokenSince != lastRenderedBrokenSince
                || newPolicyName != lastRenderedPolicyName
                || newOverrideState != lastRenderedOverrideState
                || pathContainer.childCount == 0

        if (pathChanged) {
            lastRenderedFingerprint = newFingerprint
            lastRenderedPolicyName = newPolicyName
            lastRenderedOverrideState = newOverrideState
            lastRenderedBrokenSince = newBrokenSince

            pathContainer.removeAllViews()
            if (effectivePath != null) {
                val cardView = PathPreviewCardBinder.inflateDisplay(
                    pathContainer,
                    effectivePath,
                    LayoutInflater.from(requireContext()),
                    requireContext(),
                    onDetailsClick = { openPathDetails(it) },
                )
                pathContainer.addView(cardView)
            }
        }

        v.findViewById<View>(R.id.btn_override_path).setOnClickListener {
            val fragment = PathOverrideFragment()
            parentFragmentManager.beginTransaction()
                .replace(getContainerId(), fragment)
                .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
                .addToBackStack(null)
                .commit()
        }

        v.findViewById<View>(R.id.card_path_routing).setOnClickListener {
            openPathRouting()
        }

        restoreBtn.setOnClickListener {
            viewModel?.restoreOverrideFlow { result ->
                if (result.isFailure) {
                    context?.let { ctx ->
                        ScitraNotify.error(requireActivity().findViewById(android.R.id.content), "Failed to clear override: " + result.exceptionOrNull()?.message)
                    }
                }
            }
        }

        v.findViewById<View>(R.id.override_notice).visibility =
            if (section.overrideState != com.wireguard.android.model.OverrideState.INACTIVE) View.VISIBLE else View.GONE
    }

    private fun openPathRouting() {
        val tunnel = selectedTunnel ?: return
        PathRoutingLauncher.open(this, tunnel)
    }

    private fun openPathDetails(path: PathPreviewUiModel) {
        val fragment = PathDetailsFragment.newInstance(path.fingerprint)
        parentFragmentManager.beginTransaction()
            .replace(getContainerId(), fragment)
            .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
            .addToBackStack(null)
            .commit()
    }

    private fun getContainerId(): Int {
        return if (parentFragmentManager.findFragmentById(R.id.detail_container) != null) {
            R.id.detail_container
        } else {
            R.id.list_detail_container
        }
    }

    override fun onSelectedTunnelChanged(oldTunnel: ObservableTunnel?, newTunnel: ObservableTunnel?) {}

    private fun formatBitRate(bps: Long): String = when {
        bps >= 1_000_000_000 -> "${bps / 1_000_000_000}.${(bps % 1_000_000_000) / 100_000_000} Gbit/s"
        bps >= 1_000_000 -> "${bps / 1_000_000}.${(bps % 1_000_000) / 100_000} Mbit/s"
        bps >= 1_000 -> "${bps / 1_000} Kbit/s"
        else -> "$bps bit/s"
    }

    private fun formatPacketRate(pps: Long): String = "$pps pkt/s"

    /** What the policy that applies to this flow does, or null if there is something else to say. */
    private fun configuredPolicySummary(section: PathSectionState.Ready): String? {
        if (section.policyState != PolicyState.CONFIGURED ||
            section.overrideState != com.wireguard.android.model.OverrideState.INACTIVE
        ) return null
        val json = selectedTunnel?.config?.`interface`?.pathPolicy
        if (json.isNullOrBlank()) return null
        return try {
            PathPolicyParser.parse(json, section.policyName).takeIf { it.name == section.policyName }?.summaryDescription
        } catch (_: Exception) {
            null
        }
    }

    /** A blocked flow has no paths to choose from. */
    private fun updateOverrideButton(v: View) {
        val canOverride = (viewModel?.flowContext?.value as? FlowContextState.Ready)?.canOverridePath == true
        val noPaths = (viewModel?.pathSection?.value as? PathSectionState.Ready)?.paths?.isEmpty() == true
        v.findViewById<View>(R.id.btn_override_path).visibility =
            if (canOverride && !noPaths) View.VISIBLE else View.GONE
    }

    companion object {
        const val ARG_FLOW_ID = "flow_id"

        fun newInstance(flowId: Long): FlowDetailsFragment {
            return FlowDetailsFragment().apply {
                arguments = Bundle().apply {
                    putLong(ARG_FLOW_ID, flowId)
                }
            }
        }
    }
}
