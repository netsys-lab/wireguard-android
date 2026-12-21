package com.wireguard.android.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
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
import com.wireguard.android.util.PathPreviewCardBinder
import com.wireguard.android.util.QuantityFormatter
import com.wireguard.android.util.applySystemBarPadding
import com.wireguard.android.util.FlowLog
import com.wireguard.android.util.PolicyDecisionState
import com.wireguard.android.util.PolicyNotificationHelper
import com.wireguard.android.util.TunnelPolicyHelper
import com.wireguard.android.util.showPolicyError
import com.wireguard.android.util.createFlowPathRepositoryProvider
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

        view.findViewById<View>(R.id.btn_back).setOnClickListener {
            activity?.onBackPressedDispatcher?.onBackPressed()
        }

        // Path Policy Manager interaction
        childFragmentManager.setFragmentResultListener(
            PathPolicyManagerDialogFragment.REQUEST_KEY_POLICY,
            viewLifecycleOwner
        ) { _, bundle ->
            val json = bundle.getString(PathPolicyManagerDialogFragment.KEY_RESULT_JSON) ?: return@setFragmentResultListener
            val targetName = bundle.getString(PathPolicyManagerDialogFragment.KEY_RESULT_TUNNEL_NAME)
            val targetTunnel = selectedTunnel ?: return@setFragmentResultListener
            if (targetName != null && targetName != targetTunnel.name) return@setFragmentResultListener
            lifecycleScope.launch {
                try {
                    TunnelPolicyHelper.savePolicyJson(targetTunnel, json)
                    if (!isAdded) return@launch
                    ScitraNotify.success(this@FlowDetailsFragment, R.string.policy_card_saved_toast)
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
        v.findViewById<View>(R.id.btn_override_path).visibility =
            if (ctx.canOverridePath) View.VISIBLE else View.GONE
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
        updateConfiguredPolicyHeader()
        viewModel?.loadPaths()
    }

    private fun updateConfiguredPolicyHeader() {
        val v = view ?: return
        val tunnel = selectedTunnel ?: return
        lifecycleScope.launch {
            try {
                val config = tunnel.getConfigAsync()
                val json = config.`interface`.pathPolicy
                if (!json.isNullOrBlank()) {
                    val policy = com.wireguard.android.util.PathPolicyParser.parse(json)
                    v.findViewById<TextView>(R.id.policy_name)?.text = policy.name
                    val currentSection = viewModel?.pathSection?.value as? PathSectionState.Ready
                    if (currentSection == null || currentSection.overrideState == com.wireguard.android.model.OverrideState.INACTIVE) {
                        v.findViewById<TextView>(R.id.policy_description)?.text = policy.summaryDescription
                    }
                }
            } catch (ignored: Exception) {}
        }
    }

    private fun renderPathSection(section: PathSectionState.Ready) {
        val v = view ?: return
        showState("active")

        val configuredPolicy = try {
            val json = selectedTunnel?.config?.`interface`?.pathPolicy
            if (!json.isNullOrBlank()) com.wireguard.android.util.PathPolicyParser.parse(json) else null
        } catch (ignored: Exception) { null }

        val displayName = configuredPolicy?.name ?: section.policyName ?: section.policyState.name
        v.findViewById<TextView>(R.id.policy_name).text = displayName

        val description = if (configuredPolicy != null && section.overrideState == com.wireguard.android.model.OverrideState.INACTIVE) {
            configuredPolicy.summaryDescription
        } else {
            policyDescription(section)
        }
        v.findViewById<TextView>(R.id.policy_description).text = description

        val policyBadge = v.findViewById<TextView>(R.id.policy_state_badge)
        val restoreBtn = v.findViewById<TextView>(R.id.btn_restore_automatic)
        when (section.policyState) {
            PolicyState.NONE, PolicyState.UNKNOWN -> {
                policyBadge.visibility = View.GONE
                restoreBtn.visibility = View.GONE
            }
            PolicyState.DEFAULT, PolicyState.CONFIGURED -> {
                policyBadge.text = getString(R.string.recommended)
                policyBadge.setTextColor(requireContext().getColor(R.color.scitra_success))
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.GONE
            }
            PolicyState.FAILOVER -> {
                policyBadge.text = "Failover Active"
                policyBadge.setTextColor(requireContext().getColor(R.color.scitra_warning))
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.GONE
            }
            PolicyState.BLOCKED -> {
                policyBadge.text = "Policy Blocked"
                policyBadge.setTextColor(requireContext().getColor(R.color.scitra_error))
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.GONE
            }
            PolicyState.FALLBACK -> {
                policyBadge.text = getString(R.string.policy_fallback_notice)
                policyBadge.setTextColor(requireContext().getColor(R.color.scitra_error))
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.GONE
            }
        }

        val decisionState = when (section.policyState) {
            PolicyState.CONFIGURED -> PolicyDecisionState.Primary(section.policyName.orEmpty())
            PolicyState.FAILOVER -> PolicyDecisionState.Failover(section.policyName.orEmpty(), "Failover")
            PolicyState.BLOCKED -> PolicyDecisionState.Blocked(section.policyName.orEmpty(), "No eligible path satisfies policy criteria")
            else -> null
        }
        if (decisionState != null) {
            PolicyNotificationHelper.notifyStateChange(this, decisionState)
        }

        when (section.overrideState) {
            com.wireguard.android.model.OverrideState.ACTIVE -> {
                policyBadge.text = getString(R.string.per_flow_override_active)
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.VISIBLE
            }
            com.wireguard.android.model.OverrideState.STALE -> {
                policyBadge.text = "Override unavailable"
                policyBadge.visibility = View.VISIBLE
                restoreBtn.visibility = View.VISIBLE
            }
            else -> {}
        }

        v.findViewById<TextView>(R.id.paths_available_count).text =
            getString(R.string.paths_available, section.paths.size)

        // Diff-based path card rendering: only rebuild if effective path changed or container is empty
        val effectivePath = section.effectivePath ?: section.paths.firstOrNull()
        val newFingerprint = effectivePath?.fingerprint
        val newPolicyName = section.policyName
        val newOverrideState = section.overrideState
        val pathContainer = v.findViewById<LinearLayout>(R.id.current_path_container)
        val pathChanged = newFingerprint != lastRenderedFingerprint
                || newPolicyName != lastRenderedPolicyName
                || newOverrideState != lastRenderedOverrideState
                || pathContainer.childCount == 0

        if (pathChanged) {
            lastRenderedFingerprint = newFingerprint
            lastRenderedPolicyName = newPolicyName
            lastRenderedOverrideState = newOverrideState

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

        v.findViewById<View>(R.id.policy_card).setOnClickListener {
            openPolicyDetails()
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

    private fun openPolicyDetails() {
        val tunnel = selectedTunnel ?: return
        lifecycleScope.launch {
            val rawJson = TunnelPolicyHelper.getPolicyJson(tunnel)
            if (!isAdded || isStateSaved) return@launch
            val dialog = PathPolicyManagerDialogFragment.newInstance(rawJson, tunnelName = tunnel.name)
            dialog.show(childFragmentManager, PathPolicyManagerDialogFragment.TAG)
        }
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

    private fun policyDescription(section: PathSectionState.Ready): String = when (section.overrideState) {
        com.wireguard.android.model.OverrideState.ACTIVE ->
            "Per-flow override active. The configured automatic policy remains available and can be restored at any time."
        com.wireguard.android.model.OverrideState.STALE ->
            "Override path is no longer available. Using automatic fallback."
        else -> when (section.policyState) {
            PolicyState.FALLBACK -> "Policy engine is in fallback mode. Some automatic selection features may be unavailable."
            PolicyState.CONFIGURED -> "Using the configured policy to automatically select the best path for this flow."
            PolicyState.DEFAULT -> "Automatically choosing the best path. No per-flow override is active."
            else -> ""
        }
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
