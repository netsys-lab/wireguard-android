/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.fragment

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Collections
import com.wireguard.android.R
import com.wireguard.android.model.ScitraMatcher
import com.wireguard.android.model.ScitraPolicyConfig
import com.wireguard.android.model.ScitraPolicyEntry
import com.wireguard.android.model.ScitraRequirements
import com.wireguard.android.util.PathPolicyParser
import com.wireguard.android.util.PolicyProblem
import com.wireguard.android.util.engineError
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import com.wireguard.android.util.ScitraNotify

/**
 * "Path Routing": the single screen for SCION matchers, the policy library and the
 * read-only default policy. Open it only through [com.wireguard.android.util.PathRoutingLauncher]
 * so every entry point (tunnel list, editor, detail, flow details) behaves the same.
 */
class PathRoutingDialogFragment : DialogFragment() {

    private lateinit var tvDefaultPolicySummary: TextView
    private lateinit var tvDefaultPolicyError: TextView
    private var defaultPolicyForeground: Drawable? = null
    private lateinit var cardDefaultPolicy: View

    private lateinit var tvMatchersSectionTitle: TextView
    private lateinit var btnAddMatcher: View
    private lateinit var tvMatchersEmpty: View
    private lateinit var layoutMatchersContainer: RecyclerView
    private lateinit var matcherAdapter: MatcherAdapter
    private lateinit var matcherTouchHelper: ItemTouchHelper

    private lateinit var tvPoliciesSectionTitle: TextView
    private lateinit var btnAddPolicy: View
    private lateinit var tvPoliciesEmpty: View
    private lateinit var layoutPoliciesContainer: LinearLayout

    private var currentConfig = ScitraPolicyConfig()
    private val matchersList = mutableListOf<ScitraMatcher>()
    private val policiesMap = LinkedHashMap<String, ScitraPolicyEntry>()

    /** The row that kept the configuration from being applied, until something is changed. */
    private var rowError: RowError? = null

    private class RowError(val item: Any, val message: String)

    // File Import SAF Launcher
    private val fileImportLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            importPolicyFromUri(uri)
        }
    }

    // File Export SAF Launcher
    private val fileExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) {
            exportPolicyToUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.PathPolicyDialogTheme)

        val initialJson = savedInstanceState?.getString(KEY_SAVED_DRAFT_JSON)
            ?: arguments?.getString(KEY_POLICY_JSON)
        currentConfig = PathPolicyParser.parseConfig(initialJson)

        // Initialize mutable state
        matchersList.clear()
        matchersList.addAll(currentConfig.matchers)
        policiesMap.clear()
        policiesMap.putAll(currentConfig.policies)

        // Sanitize any previously corrupted dropdown values
        matchersList.forEachIndexed { i, m ->
            val cleanPolicy = sanitizeName(m.policy) ?: "default"
            if (cleanPolicy != m.policy) {
                matchersList[i] = m.copy(policy = cleanPolicy)
            }
        }
        for ((k, v) in policiesMap.toMap()) {
            val cleanExtends = sanitizeName(v.extends)
            val cleanFailover = sanitizeName(v.failover)
            val cleanSelector = sanitizeName(v.selector)
            if (cleanExtends != v.extends || cleanFailover != v.failover || cleanSelector != v.selector) {
                policiesMap[k] = v.copy(extends = cleanExtends, failover = cleanFailover, selector = cleanSelector)
            }
        }

        // Ensure default policy entry exists first in document order if not yet present
        if (!policiesMap.containsKey("default")) {
            val ordered = LinkedHashMap<String, ScitraPolicyEntry>()
            ordered["default"] = ScitraPolicyEntry(
                acl = listOf("+"),
                ordering = listOf("meta_latency_asc", "hops_asc")
            )
            ordered.putAll(policiesMap)
            policiesMap.clear()
            policiesMap.putAll(ordered)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val config = ScitraPolicyConfig(
            matchers = matchersList.toList(),
            policies = LinkedHashMap(policiesMap)
        )
        outState.putString(KEY_SAVED_DRAFT_JSON, PathPolicyParser.serializeConfig(config, 0))
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val root = inflater.inflate(R.layout.dialog_path_routing, container, false)

        tvDefaultPolicySummary = root.findViewById(R.id.tv_default_policy_summary)
        tvDefaultPolicyError = root.findViewById(R.id.tv_default_policy_error)
        cardDefaultPolicy = root.findViewById(R.id.card_default_policy)
        defaultPolicyForeground = cardDefaultPolicy.foreground

        tvMatchersSectionTitle = root.findViewById(R.id.tv_matchers_section_title)
        btnAddMatcher = root.findViewById(R.id.btn_add_matcher)
        tvMatchersEmpty = root.findViewById(R.id.tv_matchers_empty)
        layoutMatchersContainer = root.findViewById(R.id.layout_matchers_container)

        tvPoliciesSectionTitle = root.findViewById(R.id.tv_policies_section_title)
        btnAddPolicy = root.findViewById(R.id.btn_add_policy)
        tvPoliciesEmpty = root.findViewById(R.id.tv_policies_empty)
        layoutPoliciesContainer = root.findViewById(R.id.layout_policies_container)

        // Matchers: a non-scrolling list inside the screen's ScrollView, reordered by dragging.
        matcherAdapter = MatcherAdapter()
        layoutMatchersContainer.layoutManager = LinearLayoutManager(inflater.context)
        layoutMatchersContainer.adapter = matcherAdapter
        matcherTouchHelper = ItemTouchHelper(MatcherDragCallback())
        matcherTouchHelper.attachToRecyclerView(layoutMatchersContainer)
        // Clip row ripples to the rounded group background.
        layoutMatchersContainer.clipToOutline = true
        layoutPoliciesContainer.clipToOutline = true

        // Close / Cancel / Apply
        root.findViewById<View>(R.id.btn_close_manager).setOnClickListener { dismiss() }
        root.findViewById<View>(R.id.btn_cancel_manager).setOnClickListener { dismiss() }
        root.findViewById<View>(R.id.btn_apply_manager).setOnClickListener { applyAndSave() }

        // Header Actions
        root.findViewById<View>(R.id.btn_view_raw_json).setOnClickListener { showRawJsonDialog() }
        root.findViewById<View>(R.id.btn_import_policy).setOnClickListener { fileImportLauncher.launch("application/json") }
        root.findViewById<View>(R.id.btn_export_policy).setOnClickListener { fileExportLauncher.launch("scitra-policy.json") }

        // Default policy is read-only: tapping explains what it does.
        cardDefaultPolicy.setOnClickListener { showDefaultPolicyExplanation() }

        // Add Matcher Button
        btnAddMatcher.setOnClickListener {
            if (!isAdded || isStateSaved) return@setOnClickListener
            val customPolicyNames = policiesMap.keys.filter { it != "default" }
            if (customPolicyNames.isEmpty()) {
                ScitraNotify.warning(this, "Please create at least one custom policy in your library before adding a matcher.")
                return@setOnClickListener
            }
            val dialog = MatcherEditorDialogFragment.newInstance(
                matcherIndex = -1,
                matcher = null,
                availablePolicies = customPolicyNames
            )
            dialog.show(childFragmentManager, MatcherEditorDialogFragment.TAG)
        }

        // Add Policy Button
        btnAddPolicy.setOnClickListener {
            if (!isAdded || isStateSaved) return@setOnClickListener
            val dialog = PolicyEditorDialogFragment.newInstance(
                originalPolicyName = null,
                policyEntry = null,
                existingPolicies = policiesMap.keys.toList(),
                isDefault = false
            )
            dialog.show(childFragmentManager, PolicyEditorDialogFragment.TAG)
        }

        renderAll()

        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupFragmentResultListeners()
    }

    private fun setupFragmentResultListeners() {
        // Listener for Policy Editor results (edit or add policy)
        childFragmentManager.setFragmentResultListener(
            PolicyEditorDialogFragment.REQUEST_KEY_POLICY_ENTRY,
            viewLifecycleOwner
        ) { _, bundle ->
            val origName = bundle.getString(PolicyEditorDialogFragment.KEY_ORIGINAL_POLICY_NAME)
            val newName = bundle.getString(PolicyEditorDialogFragment.KEY_POLICY_NAME) ?: return@setFragmentResultListener
            val jsonStr = bundle.getString(PolicyEditorDialogFragment.KEY_POLICY_ENTRY_JSON) ?: return@setFragmentResultListener

            val entry = parsePolicyEntryFromJson(jsonStr)

            if (origName != null && origName != newName) {
                // Renamed policy: update map preserving key order, and update matchers pointing to old name!
                val newMap = LinkedHashMap<String, ScitraPolicyEntry>()
                for ((k, v) in policiesMap) {
                    if (k == origName) {
                        newMap[newName] = entry
                    } else {
                        // Also update extends/failover references if they point to the old name
                        val updatedV = v.copy(
                            extends = if (v.extends == origName) newName else v.extends,
                            failover = if (v.failover == origName) newName else v.failover,
                        )
                        newMap[k] = updatedV
                    }
                }
                policiesMap.clear()
                policiesMap.putAll(newMap)

                // Update any matchers pointing to the old name
                for (i in 0 until matchersList.size) {
                    if (matchersList[i].policy == origName) {
                        matchersList[i] = matchersList[i].copy(policy = newName)
                    }
                }
            } else {
                policiesMap[newName] = entry
            }

            renderAll()
        }

        // Listener for Matcher Editor results (edit or add matcher)
        childFragmentManager.setFragmentResultListener(
            MatcherEditorDialogFragment.REQUEST_KEY_MATCHER_ENTRY,
            viewLifecycleOwner
        ) { _, bundle ->
            val index = bundle.getInt(MatcherEditorDialogFragment.KEY_MATCHER_INDEX, -1)
            val jsonStr = bundle.getString(MatcherEditorDialogFragment.KEY_MATCHER_JSON) ?: return@setFragmentResultListener

            val matcher = parseMatcherFromJson(jsonStr)
            if (matcher.policy.isBlank()) return@setFragmentResultListener

            if (index in 0 until matchersList.size) {
                matchersList[index] = matcher
            } else {
                matchersList.add(matcher)
            }

            // Policy rows show how many matchers use them, so refresh both lists.
            renderAll()
        }
    }

    private fun renderAll() {
        rowError = null
        renderRows()
    }

    private fun renderRows() {
        renderDefaultPolicyCard()
        renderMatchersList()
        renderPoliciesLibrary()
    }

    private fun renderDefaultPolicyCard() {
        tvDefaultPolicySummary.setText(R.string.default_policy_subtitle)
        val card = cardDefaultPolicy
        val error = policiesMap["default"]?.let(::errorFor)
        showRowError(card, card.findViewById(R.id.iv_default_policy_error), tvDefaultPolicyError, error)
        if (error == null) card.foreground = defaultPolicyForeground
    }

    /** Explains the catch-all default policy; it is intentionally not editable from here. */
    private fun showDefaultPolicyExplanation() {
        val ctx = context ?: return
        val message = StringBuilder(getString(R.string.default_policy_explain))
        val defaultEntry = policiesMap["default"]
        if (defaultEntry != null) {
            if (defaultEntry.ordering.isNotEmpty()) {
                val order = defaultEntry.ordering.joinToString(", ") { keyToReadable(it) }
                message.append("\n\n").append(getString(R.string.default_policy_explain_order, order))
            }
            if (defaultEntry.requirements.hasConstraints) {
                val reqs = mutableListOf<String>()
                defaultEntry.requirements.minMtu?.let { reqs.add("MTU $it") }
                defaultEntry.requirements.maxMetaLat?.let { reqs.add("Lat ${it}ms") }
                defaultEntry.requirements.minMetaBw?.let { reqs.add("BW $it kbps") }
                message.append("\n").append(reqs.joinToString(", "))
            }
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.default_policy_explain_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun renderMatchersList() {
        val count = matchersList.size
        tvMatchersSectionTitle.text = "Traffic Matchers ($count)"
        tvMatchersEmpty.isVisible = count == 0
        matcherAdapter.notifyDataSetChanged()
    }

    private fun openMatcherEditor(index: Int) {
        if (!isAdded || isStateSaved) return
        val matcher = matchersList.getOrNull(index) ?: return
        val dialog = MatcherEditorDialogFragment.newInstance(
            matcherIndex = index,
            matcher = matcher,
            availablePolicies = policiesMap.keys.filter { it != "default" }
        )
        dialog.show(childFragmentManager, MatcherEditorDialogFragment.TAG)
    }

    private fun showMatcherMenu(anchor: View, index: Int) {
        val ctx = context ?: return
        if (index !in matchersList.indices) return
        val popup = PopupMenu(ctx, anchor)
        popup.menu.add(0, MENU_EDIT, 0, R.string.edit)
        if (index > 0) popup.menu.add(0, MENU_MOVE_UP, 1, R.string.path_routing_move_up)
        if (index < matchersList.lastIndex) popup.menu.add(0, MENU_MOVE_DOWN, 2, R.string.path_routing_move_down)
        popup.menu.add(0, MENU_DELETE, 3, destructiveTitle(ctx, R.string.delete))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_EDIT -> openMatcherEditor(index)
                MENU_MOVE_UP -> moveMatcher(index, index - 1)
                MENU_MOVE_DOWN -> moveMatcher(index, index + 1)
                MENU_DELETE -> deleteMatcher(index)
            }
            true
        }
        popup.show()
    }

    private fun moveMatcher(from: Int, to: Int) {
        if (from !in matchersList.indices || to !in matchersList.indices) return
        Collections.swap(matchersList, from, to)
        matcherAdapter.notifyItemMoved(from, to)
        // Rebind both rows so rank numbers and the last-row divider stay correct.
        matcherAdapter.notifyItemChanged(from)
        matcherAdapter.notifyItemChanged(to)
    }

    private fun deleteMatcher(index: Int) {
        if (index !in matchersList.indices) return
        matchersList.removeAt(index)
        renderAll()
    }

    /** One-line description of what a matcher catches, e.g. "Camera, Chrome · TCP". */
    private fun describeMatcherScope(m: ScitraMatcher): String {
        val parts = mutableListOf<String>()
        if (m.appNames.isNotEmpty()) parts.add(formatAppScope(m.appNames))
        if (!m.protocol.isNullOrBlank()) parts.add(m.protocol.uppercase())
        if (!m.destination.isNullOrBlank()) parts.add("To: ${m.destination}")
        if (!m.source.isNullOrBlank()) parts.add("From: ${m.source}")
        if (m.trafficClass != null) parts.add("DSCP: ${m.trafficClass}")
        return if (parts.isEmpty()) getString(R.string.path_routing_all_traffic) else parts.joinToString(" · ")
    }

    private fun renderPoliciesLibrary() {
        layoutPoliciesContainer.removeAllViews()
        val customPolicies = policiesMap.entries.filter { it.key != "default" }
        val count = customPolicies.size
        tvPoliciesSectionTitle.text = "Policy Library ($count)"
        tvPoliciesEmpty.isVisible = count == 0
        if (count == 0) return

        val ctx = context ?: return
        val inflater = LayoutInflater.from(ctx)

        customPolicies.forEachIndexed { i, (name, entry) ->
            val item = inflater.inflate(R.layout.item_manager_policy_entry, layoutPoliciesContainer, false)

            item.findViewById<TextView>(R.id.tv_policy_entry_name).text = name
            item.findViewById<TextView>(R.id.tv_policy_entry_summary).text = summarizePolicy(name, entry)
            showRowError(
                item.findViewById(R.id.row_policy), item.findViewById(R.id.iv_policy_error),
                item.findViewById(R.id.tv_policy_error), errorFor(entry)
            )
            item.findViewById<View>(R.id.divider_policy).isVisible = i < customPolicies.lastIndex
            item.findViewById<View>(R.id.row_policy).setOnClickListener { openPolicyEditor(name, entry) }
            item.findViewById<View>(R.id.btn_policy_more).setOnClickListener { showPolicyMenu(it, name, entry) }

            layoutPoliciesContainer.addView(item)
        }
    }

    private fun openPolicyEditor(name: String, entry: ScitraPolicyEntry) {
        if (!isAdded || isStateSaved) return
        val dialog = PolicyEditorDialogFragment.newInstance(
            originalPolicyName = name,
            policyEntry = entry,
            existingPolicies = policiesMap.keys.toList(),
            isDefault = false
        )
        dialog.show(childFragmentManager, PolicyEditorDialogFragment.TAG)
    }

    private fun showPolicyMenu(anchor: View, name: String, entry: ScitraPolicyEntry) {
        val ctx = context ?: return
        val popup = PopupMenu(ctx, anchor)
        popup.menu.add(0, MENU_EDIT, 0, R.string.edit)
        popup.menu.add(0, MENU_DUPLICATE, 1, R.string.path_routing_duplicate)
        popup.menu.add(0, MENU_DELETE, 2, destructiveTitle(ctx, R.string.delete))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_EDIT -> openPolicyEditor(name, entry)
                MENU_DUPLICATE -> duplicatePolicy(name, entry)
                MENU_DELETE -> confirmDeletePolicy(name)
            }
            true
        }
        popup.show()
    }

    /** e.g. "2 matchers · Lowest Latency · MTU ≥1400" — usage first, since it matters for deleting. */
    private fun summarizePolicy(name: String, entry: ScitraPolicyEntry): String {
        val parts = mutableListOf<String>()
        val uses = matchersList.count { it.policy == name }
        parts.add(
            if (uses == 0) getString(R.string.path_routing_policy_unused)
            else resources.getQuantityString(R.plurals.path_routing_policy_used_by, uses, uses)
        )
        entry.ordering.firstOrNull()?.let { parts.add(keyToReadable(it)) }
        entry.requirements.minMtu?.let { parts.add("MTU ≥$it") }
        entry.requirements.maxMetaLat?.let { parts.add("≤$it ms") }
        entry.requirements.minMetaBw?.let { parts.add("≥$it kbps") }
        if (parts.size == 1 && entry.acl.isEmpty() && entry.sequence.isNullOrBlank()) {
            parts.add(getString(R.string.path_routing_policy_any_path))
        }
        return parts.joinToString(" · ")
    }

    private fun destructiveTitle(ctx: Context, @StringRes title: Int): CharSequence =
        SpannableString(getString(title)).apply {
            setSpan(ForegroundColorSpan(ctx.getColor(R.color.scitra_error)), 0, length, 0)
        }

    private fun duplicatePolicy(name: String, entry: ScitraPolicyEntry) {
        var newName = "${name}_copy"
        var counter = 2
        while (policiesMap.containsKey(newName)) {
            newName = "${name}_copy$counter"
            counter++
        }
        policiesMap[newName] = entry.copy()
        renderPoliciesLibrary()
        ScitraNotify.info(this, "Created duplicate policy '$newName'")
    }

    private fun confirmDeletePolicy(name: String) {
        val ctx = context ?: return
        val affectedMatchers = matchersList.count { it.policy == name }
        val message = if (affectedMatchers > 0) {
            "Policy '$name' is currently targeted by $affectedMatchers matcher(s). Deleting it will also remove those matchers and clear references in other policies.\n\nAre you sure you want to delete it?"
        } else {
            "Are you sure you want to delete policy '$name'?"
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("Delete Policy")
            .setMessage(message)
            .setPositiveButton("Delete") { _, _ ->
                policiesMap.remove(name)
                // Remove orphaned matchers targeting this policy
                matchersList.removeAll { it.policy == name }
                // Clear extends/failover references pointing to this policy
                for ((k, v) in policiesMap.toMap()) {
                    if (v.extends == name || v.failover == name) {
                        policiesMap[k] = v.copy(
                            extends = if (v.extends == name) null else v.extends,
                            failover = if (v.failover == name) null else v.failover
                        )
                    }
                }
                renderAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // =========================================================================
    // Import / Export / Raw JSON Viewer
    // =========================================================================

    private fun importPolicyFromUri(uri: Uri) {
        val ctx = context ?: return
        try {
            val contentResolver = ctx.contentResolver
            contentResolver.openInputStream(uri)?.use { inputStream ->
                val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8))
                val jsonContent = reader.readText()
                val parsed = PathPolicyParser.parseConfig(jsonContent)

                if (parsed.policies.isEmpty() && parsed.matchers.isEmpty()) {
                    ScitraNotify.error(this, "Imported file does not contain valid scitra-policy definitions.")
                    return
                }

                // Update state
                matchersList.clear()
                matchersList.addAll(parsed.matchers)
                policiesMap.clear()
                policiesMap.putAll(parsed.policies)
                if (!policiesMap.containsKey("default")) {
                    val ordered = LinkedHashMap<String, ScitraPolicyEntry>()
                    ordered["default"] = ScitraPolicyEntry(
                        acl = listOf("+"),
                        ordering = listOf("meta_latency_asc", "hops_asc")
                    )
                    ordered.putAll(policiesMap)
                    policiesMap.clear()
                    policiesMap.putAll(ordered)
                }

                renderAll()

                val issues = PathPolicyParser.validateConfig(parsed)
                if (issues.isNotEmpty()) {
                    ScitraNotify.warning(this, "Imported with ${issues.size} validation warning(s). Check matchers and policies.")
                } else {
                    ScitraNotify.success(this, "Successfully imported ${parsed.matchers.size} matcher(s) and ${parsed.policies.size} policy/policies.")
                }
            }
        } catch (e: Exception) {
            ScitraNotify.error(this, "Failed to import JSON: ${e.message}")
        }
    }

    private fun exportPolicyToUri(uri: Uri) {
        val ctx = context ?: return
        try {
            val config = ScitraPolicyConfig(
                matchers = matchersList.toList(),
                policies = LinkedHashMap(policiesMap)
            )
            val jsonString = PathPolicyParser.serializeConfig(config, 2)

            val contentResolver = ctx.contentResolver
            contentResolver.openOutputStream(uri)?.use { outputStream ->
                outputStream.write(jsonString.toByteArray(StandardCharsets.UTF_8))
                outputStream.flush()
            }
            ScitraNotify.success(this, "scitra-policy.json exported successfully!")
        } catch (e: Exception) {
            ScitraNotify.error(this, "Failed to export JSON: ${e.message}")
        }
    }

    private fun showRawJsonDialog() {
        val ctx = context ?: return
        val config = ScitraPolicyConfig(
            matchers = matchersList.toList(),
            policies = LinkedHashMap(policiesMap)
        )
        val jsonString = PathPolicyParser.serializeConfig(config, 2)

        val textView = TextView(ctx).apply {
            text = jsonString
            typeface = android.graphics.Typeface.MONOSPACE
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.text_label))
            val paddingHorizontal = ctx.resources.getDimensionPixelSize(R.dimen.spacing_xxl)
            val paddingVertical = ctx.resources.getDimensionPixelSize(R.dimen.spacing_s)
            setPadding(paddingHorizontal, paddingVertical, paddingHorizontal, paddingVertical)
            setTextColor(ctx.getColor(R.color.scitra_on_surface))
        }

        val scrollView = android.widget.ScrollView(ctx).apply {
            addView(textView)
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("scitra-policy.json Preview")
            .setView(scrollView)
            .setPositiveButton("Copy to Clipboard") { _, _ ->
                val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText("scitra-policy.json", jsonString)
                clipboard?.setPrimaryClip(clip)
                ScitraNotify.success(this, "JSON copied to clipboard!")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun applyAndSave() {
        val config = ScitraPolicyConfig(
            matchers = matchersList.toList(),
            policies = LinkedHashMap(policiesMap)
        )

        // Semantic validation check
        val issues = PathPolicyParser.validateConfig(config)
        if (issues.isNotEmpty()) {
            markRowError(issues.first())
            val ctx = context ?: return
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Invalid Policy Configuration")
                .setMessage("Please resolve the following issue(s) before applying:\n\n• " + issues.joinToString("\n• "))
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val jsonString = PathPolicyParser.serializeConfig(config, 2)
        lifecycleScope.launch {
            val error = config.engineError()
            if (error != null) {
                markRowError(error)
                context?.let {
                    MaterialAlertDialogBuilder(it)
                        .setTitle(R.string.policy_not_applied)
                        .setMessage(error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                return@launch
            }
            setFragmentResult(
                REQUEST_KEY_PATH_ROUTING,
                bundleOf(
                    KEY_RESULT_JSON to jsonString,
                    KEY_RESULT_TUNNEL_NAME to arguments?.getString(KEY_TUNNEL_NAME)
                )
            )
            dismiss()
        }
    }

    private fun markRowError(text: String) {
        val problem = PolicyProblem(text)
        val item = problem.matcherIndex?.let(matchersList::getOrNull) ?: problem.policyName?.let(policiesMap::get)
        rowError = item?.let { RowError(it, problem.input?.let { input -> getString(input.message) } ?: problem.detail) }
        renderRows()
    }

    /** Compares by identity: rows can be equal, and a row that was edited is a new object. */
    private fun errorFor(item: Any) = rowError?.takeIf { it.item === item }?.message

    /** Marks a row the way an input field with an error is marked. */
    private fun showRowError(row: View, icon: View, text: TextView, message: String?) {
        row.foreground = if (message == null) null else ContextCompat.getDrawable(row.context, R.drawable.scitra_error_outline)
        icon.isVisible = message != null
        text.text = message
        text.isVisible = message != null
        if (message != null) text.post { text.requestRectangleOnScreen(Rect(0, -row.height, text.width, text.height)) }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun parsePolicyEntryFromJson(jsonStr: String): ScitraPolicyEntry {
        return PathPolicyParser.parsePolicyEntry(jsonStr)
    }

    private fun parseMatcherFromJson(jsonStr: String): ScitraMatcher {
        return PathPolicyParser.parseMatcher(jsonStr)
    }

    private fun sanitizeName(name: String?): String? {
        if (name == null) return null
        val trimmed = name.trim()
        if (trimmed.startsWith("ScitraDropdownItem(id=")) {
            val extracted = trimmed.substringAfter("id=").substringBefore(",").substringBefore(")")
            return if (extracted == "(None)" || extracted == "none" || extracted.isEmpty()) null else extracted
        }
        return if (trimmed == "(None)" || trimmed == "none" || trimmed.isEmpty()) null else trimmed
    }

    /** "Chrome" or "Chrome, YouTube +2" (labels if installed, else package names). */
    private fun formatAppScope(packages: List<String>): String {
        val pm = context?.packageManager
        val labels = packages.map { pkg ->
            try {
                if (pm == null) pkg else pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
        }
        val shown = labels.take(2).joinToString(", ")
        val more = labels.size - 2
        return if (more > 0) "$shown +$more" else shown
    }

    private fun keyToReadable(key: String): String {
        return when (key) {
            "meta_latency_asc" -> "Lowest Latency"
            "meta_latency_desc" -> "Highest Latency"
            "meta_bandwidth_desc" -> "Highest Bandwidth"
            "meta_bandwidth_asc" -> "Lowest Bandwidth"
            "hops_asc" -> "Fewest Hops"
            "hops_desc" -> "Most Hops"
            "random" -> "Random Shuffle"
            else -> key
        }
    }

    // =========================================================================
    // Matcher list
    // =========================================================================

    private inner class MatcherAdapter : RecyclerView.Adapter<MatcherAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val row: View = view.findViewById(R.id.row_matcher)
            val handle: View = view.findViewById(R.id.iv_matcher_drag_handle)
            val rank: TextView = view.findViewById(R.id.tv_matcher_rank)
            val scope: TextView = view.findViewById(R.id.tv_matcher_app)
            val policy: TextView = view.findViewById(R.id.tv_matcher_target_policy)
            val more: View = view.findViewById(R.id.btn_matcher_more)
            val errorIcon: View = view.findViewById(R.id.iv_matcher_error)
            val errorText: TextView = view.findViewById(R.id.tv_matcher_error)
            val divider: View = view.findViewById(R.id.divider_matcher)
        }

        override fun getItemCount() = matchersList.size

        @SuppressLint("ClickableViewAccessibility") // Move up/down in the menu is the accessible path.
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_manager_matcher_entry, parent, false)
            return Holder(view).apply {
                row.setOnClickListener {
                    bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let(::openMatcherEditor)
                }
                more.setOnClickListener { anchor ->
                    bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }
                        ?.let { showMatcherMenu(anchor, it) }
                }
                handle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) matcherTouchHelper.startDrag(this)
                    false
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val m = matchersList[position]
            holder.rank.text = (position + 1).toString()
            showRowError(holder.row, holder.errorIcon, holder.errorText, errorFor(m))
            holder.scope.text = describeMatcherScope(m)
            holder.policy.text = "→ ${sanitizeName(m.policy) ?: m.policy}"
            holder.handle.visibility = if (itemCount > 1) View.VISIBLE else View.INVISIBLE
            holder.divider.isVisible = position < itemCount - 1
        }
    }

    private inner class MatcherDragCallback :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            Collections.swap(matchersList, from, to)
            matcherAdapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            // Give the lifted row an opaque surface so rows beneath don't show through.
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                viewHolder?.itemView?.setBackgroundResource(R.drawable.scitra_row_group_bg)
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.background = null
            // Renumber ranks and fix dividers once the drop settles (not mid-layout).
            recyclerView.post { matcherAdapter.notifyItemRangeChanged(0, matchersList.size) }
        }
    }

    companion object {
        const val TAG = "PathRoutingDialogFragment"
        private const val MENU_EDIT = 1
        private const val MENU_MOVE_UP = 2
        private const val MENU_MOVE_DOWN = 3
        private const val MENU_DUPLICATE = 4
        private const val MENU_DELETE = 5
        const val REQUEST_KEY_PATH_ROUTING = "request_key_path_routing"
        const val KEY_RESULT_JSON = "key_result_json"
        const val KEY_RESULT_TUNNEL_NAME = "key_result_tunnel_name"
        const val KEY_POLICY_JSON = "key_policy_json"
        const val KEY_SAVED_DRAFT_JSON = "key_saved_draft_json"
        const val KEY_TUNNEL_NAME = "key_tunnel_name"

        fun newInstance(
            currentPolicyJson: String,
            tunnelName: String? = null
        ): PathRoutingDialogFragment {
            val args = Bundle().apply {
                putString(KEY_POLICY_JSON, currentPolicyJson)
                putString(KEY_TUNNEL_NAME, tunnelName)
            }
            return PathRoutingDialogFragment().apply { arguments = args }
        }
    }
}
