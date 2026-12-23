package com.wireguard.android.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.wireguard.android.R
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.model.FlowContextState
import com.wireguard.android.model.PathPreviewUiModel
import com.wireguard.android.viewmodel.FlowPathViewModel
import com.wireguard.android.util.PathPreviewCardBinder
import kotlinx.coroutines.launch
import com.wireguard.android.util.closesOverrideSelection
import com.wireguard.android.util.confirmPathSelection
import com.wireguard.android.util.applySystemBarPadding
import com.wireguard.android.util.overrideMessage
import com.wireguard.android.util.ScitraNotify
import com.wireguard.android.util.policyLabel

class AllPathsFragment : BaseFragment() {

    private var paths: List<PathPreviewUiModel> = emptyList()
    private var selectedFingerprint: String? = null
    private var canOverride = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        return inflater.inflate(R.layout.all_paths_fragment, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.applySystemBarPadding(left = true, top = true, right = true)
        view.findViewById<View>(R.id.ap_bottom_bar).applySystemBarPadding(bottom = true)

        view.findViewById<View>(R.id.btn_back).setOnClickListener {
            activity?.onBackPressedDispatcher?.onBackPressed()
        }

        val vm = ViewModelProvider(requireActivity())[FlowPathViewModel::class.java]
        viewLifecycleOwner.lifecycleScope.launch {
            vm.flowContext.collect {
                canOverride = (it as? FlowContextState.Ready)?.canOverridePath == true
                updateConfirmButton()
            }
        }
        lifecycleScope.launch {
            vm.pathSection.collect { section ->
                if (section is com.wireguard.android.model.PathSectionState.Ready) {
                    paths = section.paths
                    selectedFingerprint = selectedFingerprint?.takeIf { fp -> paths.any { it.fingerprint == fp } }
                    renderPaths()
                    renderContext(section)
                    updateConfirmButton()
                }
            }
        }

        renderPaths()
        updateConfirmButton()
        view.findViewById<View>(R.id.btn_use_selected_path).setOnClickListener {
            val selected = paths.find { it.fingerprint == selectedFingerprint }
            confirmPathSelection(requireContext(), selected?.brokenSince) { applyOverride() }
        }
    }

    private fun renderContext(section: com.wireguard.android.model.PathSectionState.Ready) {
        val view = view ?: return
        val ctx = ViewModelProvider(requireActivity())[FlowPathViewModel::class.java].flowContext.value
        val destination = if (ctx is com.wireguard.android.model.FlowContextState.Ready) {
            "${ctx.destinationIA ?: ""} · ${ctx.remoteEndpoint}"
        } else ""
        view.findViewById<TextView>(R.id.ap_context_destination).text = destination
        view.findViewById<TextView>(R.id.ap_context_policy).text = section.policyLabel(view.context)
        view.findViewById<TextView>(R.id.ap_context_override).text =
            getString(
                when (section.overrideState) {
                    com.wireguard.android.model.OverrideState.INACTIVE -> R.string.not_active
                    com.wireguard.android.model.OverrideState.STALE -> R.string.override_unavailable
                    else -> R.string.per_flow_override_active
                }
            )
        view.findViewById<TextView>(R.id.ap_path_count).text =
            getString(R.string.unique_effective_paths, paths.size)
    }

    private fun renderPaths() {
        val view = view ?: return
        val listContainer = view.findViewById<LinearLayout>(R.id.ap_path_list)
        listContainer.removeAllViews()
        for (path in paths) {
            val isSelected = path.fingerprint == selectedFingerprint
            val card = PathPreviewCardBinder.inflateSelectable(
                listContainer,
                path,
                isSelected,
                LayoutInflater.from(requireContext()),
                requireContext(),
                onItemClick = { onPathClick(it) },
                onDetailsClick = { openPathDetails(it) },
            )
            listContainer.addView(card)
        }
    }

    private fun onPathClick(path: PathPreviewUiModel) {
        selectedFingerprint = if (selectedFingerprint == path.fingerprint) null else path.fingerprint
        renderPaths()
        updateConfirmButton()
    }

    private fun updateConfirmButton() {
        val btn = view?.findViewById<TextView>(R.id.btn_use_selected_path)
        btn?.visibility = if (canOverride) View.VISIBLE else View.GONE
        btn?.isEnabled = selectedFingerprint != null
        btn?.alpha = if (selectedFingerprint != null) 1.0f else 0.5f
    }

    private fun applyOverride() {
        if (!canOverride) return
        val fingerprint = selectedFingerprint ?: return
        ViewModelProvider(requireActivity())[FlowPathViewModel::class.java].applyOverride(fingerprint) { result ->
            val act = activity ?: return@applyOverride
            val error = result.exceptionOrNull()
            if (result.isSuccess || error.closesOverrideSelection()) act.onBackPressedDispatcher.onBackPressed()
            if (result.isFailure) {
                error.overrideMessage(act)?.let { ScitraNotify.error(act.findViewById<View>(android.R.id.content), it) }
            }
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

    companion object {
        fun newInstance(): AllPathsFragment {
            return AllPathsFragment()
        }
    }
}
