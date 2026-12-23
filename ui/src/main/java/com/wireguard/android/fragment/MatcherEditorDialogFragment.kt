/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.fragment

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.wireguard.android.R
import com.wireguard.android.model.ScitraMatcher
import com.wireguard.android.model.ScitraPolicyConfig
import com.wireguard.android.model.ScitraPolicyEntry
import com.wireguard.android.util.FieldError
import com.wireguard.android.util.PathPolicyParser
import com.wireguard.android.util.PolicyInput
import com.wireguard.android.util.PolicyProblem
import com.wireguard.android.util.clearFieldErrors
import com.wireguard.android.util.engineError
import com.wireguard.android.util.show
import com.wireguard.android.widget.ScitraDropdownAdapter
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.wireguard.android.util.ScitraNotify

class MatcherEditorDialogFragment : DialogFragment() {

    private lateinit var spinnerPolicy: Spinner
    private lateinit var tvPolicyWarning: TextView

    private lateinit var layoutAnyApp: View
    private lateinit var layoutSelectedApps: LinearLayout
    private lateinit var btnChooseApp: TextView

    private lateinit var chipProtoAll: TextView
    private lateinit var chipProtoTcp: TextView
    private lateinit var chipProtoUdp: TextView
    private lateinit var chipProtoScmp: TextView

    private lateinit var etDestIsdAs: EditText
    private lateinit var etDestIp: EditText
    private lateinit var etDestPort: EditText
    private lateinit var etSource: EditText
    private lateinit var etTrafficClass: EditText
    private lateinit var btnSaveMatcher: View

    private var matcherIndex: Int = -1
    private var availablePolicies: ArrayList<String> = arrayListOf()

    /** Selected package names (OR-combined), in the order they were picked. */
    private val selectedApps = mutableListOf<String>()
    /** UID of the app when exactly one is selected; null otherwise. */
    private var selectedAppUid: Int? = null
    private var selectedProtocol: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.PathPolicyDialogTheme)

        arguments?.let {
            matcherIndex = it.getInt(KEY_MATCHER_INDEX, -1)
            availablePolicies = it.getStringArrayList(KEY_AVAILABLE_POLICIES) ?: arrayListOf()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val root = inflater.inflate(R.layout.dialog_matcher_editor, container, false)

        spinnerPolicy = root.findViewById(R.id.spinner_matcher_policy)
        tvPolicyWarning = root.findViewById(R.id.tv_policy_warning)

        layoutAnyApp = root.findViewById(R.id.layout_selected_app)
        layoutSelectedApps = root.findViewById(R.id.layout_selected_apps)
        btnChooseApp = root.findViewById(R.id.btn_choose_app)

        chipProtoAll = root.findViewById(R.id.chip_proto_all)
        chipProtoTcp = root.findViewById(R.id.chip_proto_tcp)
        chipProtoUdp = root.findViewById(R.id.chip_proto_udp)
        chipProtoScmp = root.findViewById(R.id.chip_proto_scmp)

        etDestIsdAs = root.findViewById(R.id.et_dest_isd_as)
        etDestIp = root.findViewById(R.id.et_dest_ip)
        etDestPort = root.findViewById(R.id.et_dest_port)
        etSource = root.findViewById(R.id.et_source)
        etTrafficClass = root.findViewById(R.id.et_traffic_class)
        btnSaveMatcher = root.findViewById(R.id.btn_save_matcher)

        root.findViewById<View>(R.id.btn_close_matcher).setOnClickListener { dismiss() }
        root.findViewById<View>(R.id.btn_cancel_matcher).setOnClickListener { dismiss() }

        // Setup Header Title
        val titleView = root.findViewById<TextView>(R.id.tv_matcher_title)
        val subtitleView = root.findViewById<TextView>(R.id.tv_matcher_subtitle)
        if (matcherIndex >= 0) {
            titleView.text = "Edit Matcher #${matcherIndex + 1}"
            subtitleView.text = "Update flow matching conditions and target policy assignment."
        } else {
            titleView.text = "New Traffic Matcher"
            subtitleView.text = "Create a rule to route specific flows or applications through a selected policy."
        }

        // Setup Target Policy Spinner
        setupPolicySpinner()

        // Setup App Matcher Picker
        setupAppMatcher()

        // Setup Protocol Chips
        setupProtocolChips()

        // Setup Save Button
        btnSaveMatcher.setOnClickListener { onSaveClicked() }

        // Populate Existing Data
        populateExistingData()

        // Restore an in-progress app selection after rotation / process death
        savedInstanceState?.getStringArrayList(KEY_STATE_SELECTED_APPS)?.let { saved ->
            selectedApps.clear()
            selectedApps.addAll(saved)
            selectedAppUid = savedInstanceState.getInt(KEY_STATE_SELECTED_UID, -1).takeIf { it != -1 }
        }
        renderSelectedApps()

        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        childFragmentManager.setFragmentResultListener(
            AppPickerDialogFragment.REQUEST_KEY_APPS_SELECTED,
            viewLifecycleOwner
        ) { _, bundle ->
            val packages = bundle.getStringArrayList(AppPickerDialogFragment.KEY_PACKAGE_NAMES) ?: return@setFragmentResultListener
            val uids = bundle.getIntArray(AppPickerDialogFragment.KEY_APP_UIDS) ?: IntArray(0)
            selectedApps.clear()
            selectedApps.addAll(packages)
            selectedAppUid = if (packages.size == 1) uids.firstOrNull()?.takeIf { it != -1 } else null
            renderSelectedApps()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_STATE_SELECTED_APPS, ArrayList(selectedApps))
        outState.putInt(KEY_STATE_SELECTED_UID, selectedAppUid ?: -1)
    }

    private fun setupPolicySpinner() {
        val policiesToDisplay = availablePolicies.filter { it != "default" }

        if (policiesToDisplay.isEmpty()) {
            tvPolicyWarning.visibility = View.VISIBLE
            btnSaveMatcher.isEnabled = false
            ScitraDropdownAdapter.forPolicies(
                context = requireContext(),
                policyNames = listOf("(No custom policies available)"),
                spinner = spinnerPolicy,
            )
        } else {
            tvPolicyWarning.visibility = View.GONE
            btnSaveMatcher.isEnabled = true
            ScitraDropdownAdapter.forPolicies(
                context = requireContext(),
                policyNames = policiesToDisplay,
                spinner = spinnerPolicy,
            )
        }
    }

    private fun setupAppMatcher() {
        btnChooseApp.setOnClickListener {
            if (!isAdded || isStateSaved) return@setOnClickListener
            val picker = AppPickerDialogFragment.newInstance(preselected = selectedApps.toList())
            picker.show(childFragmentManager, AppPickerDialogFragment.TAG)
        }
    }

    /** Shows "Any application" when nothing is selected, otherwise one removable row per app. */
    private fun renderSelectedApps() {
        val ctx = context ?: return
        layoutSelectedApps.removeAllViews()
        if (selectedApps.isEmpty()) {
            layoutAnyApp.visibility = View.VISIBLE
            layoutSelectedApps.visibility = View.GONE
            btnChooseApp.setText(R.string.matcher_apps_choose)
            return
        }
        layoutAnyApp.visibility = View.GONE
        layoutSelectedApps.visibility = View.VISIBLE
        btnChooseApp.setText(R.string.matcher_apps_edit)

        val pm = ctx.packageManager
        val inflater = LayoutInflater.from(ctx)
        for (pkg in selectedApps.toList()) {
            val row = inflater.inflate(R.layout.item_matcher_selected_app, layoutSelectedApps, false)
            val (label, icon) = resolveApp(pm, pkg)
            row.findViewById<TextView>(R.id.tv_selected_app_label).text = label
            row.findViewById<TextView>(R.id.tv_selected_app_package).text = pkg
            val iconView = row.findViewById<ImageView>(R.id.iv_selected_app_icon)
            if (icon != null) iconView.setImageDrawable(icon) else iconView.setImageResource(android.R.drawable.sym_def_app_icon)
            row.findViewById<ImageButton>(R.id.btn_remove_selected_app).apply {
                contentDescription = getString(R.string.matcher_app_remove, label)
                setOnClickListener {
                    selectedApps.remove(pkg)
                    if (selectedApps.size != 1) selectedAppUid = null
                    renderSelectedApps()
                }
            }
            layoutSelectedApps.addView(row)
        }
    }

    /** Label and icon for a package; falls back to the package name if it is not installed. */
    private fun resolveApp(pm: PackageManager, pkg: String): Pair<String, Drawable?> = try {
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString() to pm.getApplicationIcon(info)
    } catch (_: Exception) {
        pkg to null
    }

    private fun setupProtocolChips() {
        val ctx = context ?: return
        val chips = mapOf("" to chipProtoAll, "tcp" to chipProtoTcp, "udp" to chipProtoUdp, "scmp" to chipProtoScmp)

        fun updateChips() {
            chips.forEach { (protocol, chip) ->
                val selected = selectedProtocol.equals(protocol, ignoreCase = true)
                chip.setBackgroundResource(if (selected) R.drawable.scitra_chip_selected else R.drawable.scitra_chip_unselected)
                chip.setTextColor(ctx.getColor(if (selected) R.color.scitra_on_primary else R.color.scitra_on_surface))
            }
        }

        chips.forEach { (protocol, chip) ->
            chip.setOnClickListener {
                selectedProtocol = protocol
                updateChips()
            }
        }
        updateChips()
    }

    private fun populateExistingData() {
        val jsonStr = arguments?.getString(KEY_MATCHER_JSON) ?: return
        try {
            val obj = JSONObject(jsonStr)

            // Policy selection
            val policyTarget = obj.optString("policy", "")
            val cleanTarget = if (policyTarget.startsWith("ScitraDropdownItem(id=")) {
                policyTarget.substringAfter("id=").substringBefore(",").substringBefore(")")
            } else policyTarget

            val adapter = spinnerPolicy.adapter
            if (adapter != null && cleanTarget.isNotEmpty()) {
                val pos = (0 until adapter.count).firstOrNull {
                    val item = adapter.getItem(it)
                    val id = if (item is com.wireguard.android.widget.ScitraDropdownItem) item.id else item.toString()
                    id == cleanTarget
                } ?: 0
                spinnerPolicy.setSelection(pos)
            }

            // App matching (accepts "app_name", "app_names" and legacy "package")
            val parsed = PathPolicyParser.parseMatcher(obj)
            selectedApps.clear()
            selectedApps.addAll(parsed.appNames)
            selectedAppUid = parsed.appUid

            // Protocol
            selectedProtocol = obj.optString("protocol", "")
            setupProtocolChips()

            // Source, Destination, DSCP
            val src = obj.optString("source", "")
            if (src.isNotEmpty()) etSource.setText(src)

            val dest = obj.optString("destination", "")
            if (dest.isNotEmpty()) {
                val parts = PathPolicyParser.parseDestination(dest)
                if (parts.isdAs.isNotEmpty()) etDestIsdAs.setText(parts.isdAs)
                if (parts.ip.isNotEmpty()) etDestIp.setText(parts.ip)
                if (parts.port.isNotEmpty()) etDestPort.setText(parts.port)
            }

            if (obj.has("traffic_class")) {
                etTrafficClass.setText(obj.getInt("traffic_class").toString())
            }

        } catch (e: Exception) {
            // Keep defaults
        }
    }

    private fun onSaveClicked() {
        val selectedItem = spinnerPolicy.selectedItem
        val rawSelected = when (selectedItem) {
            is com.wireguard.android.widget.ScitraDropdownItem -> selectedItem.id
            else -> selectedItem?.toString()?.trim() ?: ""
        }
        val selectedPolicy = if (rawSelected.startsWith("ScitraDropdownItem(id=")) {
            rawSelected.substringAfter("id=").substringBefore(",").substringBefore(")")
        } else rawSelected

        if (selectedPolicy.isEmpty() || selectedPolicy.startsWith("(No custom")) {
            ScitraNotify.error(this, "A valid target policy must be selected.")
            return
        }

        if (selectedPolicy == "default") {
            ScitraNotify.warning(this, "Directly targeting 'default' is not allowed. 'default' is applied automatically when no matcher matches.")
            return
        }

        (view as? ViewGroup)?.clearFieldErrors()
        val errors = mutableListOf<FieldError>()

        val destIsdAs = etDestIsdAs.text.toString().trim()
        val destIp = etDestIp.text.toString().trim()
        val destPortStr = etDestPort.text.toString().trim()
        if (destPortStr.isNotEmpty() && destPortStr.toIntOrNull() !in 0..65535) {
            errors += FieldError(etDestPort, "Destination port must be between 0 and 65535")
        }

        // Validate Traffic Class (DSCP)
        val tcStr = etTrafficClass.text.toString().trim()
        val tc = tcStr.toIntOrNull()
        if (tcStr.isNotEmpty() && tc !in 0..63) {
            errors += FieldError(etTrafficClass, "Traffic class (DSCP) must be between 0 and 63")
        }
        if (errors.show()) return

        val source = etSource.text.toString().trim().takeIf { it.isNotEmpty() }
        val dest = PathPolicyParser.buildDestination(destIsdAs, destIp, destPortStr)
        val proto = selectedProtocol.lowercase().takeIf { it.isNotEmpty() }

        val matcher = ScitraMatcher(
            policy = selectedPolicy,
            source = source,
            destination = dest,
            protocol = proto,
            trafficClass = tc,
            appNames = selectedApps.toList(),
            appUid = if (selectedApps.size == 1) selectedAppUid else null,
        )

        btnSaveMatcher.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            // Only the engine knows the address syntax, so let it check this matcher on its own.
            val config = ScitraPolicyConfig(matchers = listOf(matcher), policies = linkedMapOf(matcher.policy to ScitraPolicyEntry()))
            val error = config.engineError()?.let { addressError(PolicyProblem(it)) }
            btnSaveMatcher.isEnabled = true
            if (!listOfNotNull(error).show()) lifecycle.withStarted { finishWith(matcher) }
        }
    }

    /** The address field that the engine does not accept. */
    private fun addressError(problem: PolicyProblem): FieldError? {
        val message = getString(problem.input?.message ?: return null)
        val input = when (problem.input) {
            PolicyInput.DESTINATION_ISD_AS -> etDestIsdAs
            PolicyInput.DESTINATION_IP -> etDestIp
            PolicyInput.SOURCE -> etSource
            else -> null
        }
        return input?.let { FieldError(it, message) }
    }

    private fun finishWith(matcher: ScitraMatcher) {
        val mObj = PathPolicyParser.matcherToJson(matcher)

        setFragmentResult(
            REQUEST_KEY_MATCHER_ENTRY,
            bundleOf(
                KEY_MATCHER_INDEX to matcherIndex,
                KEY_MATCHER_JSON to mObj.toString()
            )
        )

        dismiss()
    }

    companion object {
        const val TAG = "MatcherEditorDialogFragment"
        const val REQUEST_KEY_MATCHER_ENTRY = "request_key_matcher_entry"
        const val KEY_MATCHER_INDEX = "key_matcher_index"
        const val KEY_MATCHER_JSON = "key_matcher_json"
        const val KEY_AVAILABLE_POLICIES = "key_available_policies"
        private const val KEY_STATE_SELECTED_APPS = "key_state_selected_apps"
        private const val KEY_STATE_SELECTED_UID = "key_state_selected_uid"

        fun newInstance(
            matcherIndex: Int = -1,
            matcher: ScitraMatcher? = null,
            availablePolicies: List<String> = emptyList(),
        ): MatcherEditorDialogFragment {
            val args = Bundle().apply {
                putInt(KEY_MATCHER_INDEX, matcherIndex)
                putStringArrayList(KEY_AVAILABLE_POLICIES, ArrayList(availablePolicies))

                if (matcher != null) {
                    putString(KEY_MATCHER_JSON, PathPolicyParser.matcherToJson(matcher).toString())
                }
            }

            return MatcherEditorDialogFragment().apply { arguments = args }
        }
    }
}
