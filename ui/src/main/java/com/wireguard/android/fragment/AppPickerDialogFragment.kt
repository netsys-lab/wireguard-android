/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.fragment

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.wireguard.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Multi-select app picker for traffic matchers.
 *
 * Returns the selected package names (and their UIDs, aligned, -1 if unknown) via
 * [REQUEST_KEY_APPS_SELECTED]. Pre-selected packages that are not installed stay selected,
 * so opening and confirming the picker never silently drops entries from a matcher.
 */
class AppPickerDialogFragment : DialogFragment() {

    private lateinit var etSearch: EditText
    private lateinit var rvApps: RecyclerView
    private lateinit var pbLoading: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var btnDone: TextView
    private lateinit var btnClear: TextView

    private val allApps = mutableListOf<AppPickerEntry>()
    private val filteredApps = mutableListOf<AppPickerEntry>()
    private var adapter: AppPickerAdapter? = null

    /** Selected package names in selection order. */
    private val selected = LinkedHashSet<String>()

    data class AppPickerEntry(
        val icon: Drawable?,
        val name: String,
        val packageName: String,
        val uid: Int,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.PathPolicyDialogTheme)
        val initial = savedInstanceState?.getStringArrayList(KEY_STATE_SELECTED)
            ?: arguments?.getStringArrayList(KEY_PRESELECTED)
            ?: arrayListOf()
        selected.clear()
        selected.addAll(initial)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_STATE_SELECTED, ArrayList(selected))
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val root = inflater.inflate(R.layout.dialog_app_picker, container, false)

        etSearch = root.findViewById(R.id.et_picker_search)
        rvApps = root.findViewById(R.id.rv_picker_apps)
        pbLoading = root.findViewById(R.id.pb_picker_loading)
        tvEmpty = root.findViewById(R.id.tv_picker_empty)
        btnDone = root.findViewById(R.id.btn_picker_done)
        btnClear = root.findViewById(R.id.btn_picker_clear)

        root.findViewById<View>(R.id.btn_close_picker).setOnClickListener { dismiss() }
        btnDone.setOnClickListener { deliverSelection() }
        btnClear.setOnClickListener {
            selected.clear()
            adapter?.notifyDataSetChanged()
            updateFooter()
        }

        rvApps.layoutManager = LinearLayoutManager(context)
        adapter = AppPickerAdapter()
        rvApps.adapter = adapter

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                filterApps(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        updateFooter()
        loadApps()

        return root
    }

    private fun loadApps() {
        val appCtx = context?.applicationContext ?: return
        pbLoading.visibility = View.VISIBLE
        rvApps.visibility = View.GONE
        tvEmpty.visibility = View.GONE
        val preselected = selected.toSet()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pm = appCtx.packageManager
                val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
                } else {
                    pm.getInstalledPackages(0)
                }

                val entries = mutableListOf<AppPickerEntry>()
                for (pkg in packages) {
                    val appInfo = pkg.applicationInfo ?: continue
                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val hasLaunch = pm.getLaunchIntentForPackage(pkg.packageName) != null
                    // Show non-system apps, system apps with launcher icons, and anything pre-selected.
                    if (!isSystem || hasLaunch || pkg.packageName in preselected) {
                        val label = pm.getApplicationLabel(appInfo).toString()
                        val icon = pm.getApplicationIcon(appInfo)
                        entries.add(AppPickerEntry(icon, label, pkg.packageName, appInfo.uid))
                    }
                }

                // Already-selected apps first (so the current matcher is visible at a glance), then A–Z.
                entries.sortWith(
                    compareByDescending<AppPickerEntry> { it.packageName in preselected }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )

                withContext(Dispatchers.Main) {
                    if (!isAdded || view == null) return@withContext
                    allApps.clear()
                    allApps.addAll(entries)
                    filterApps(etSearch.text.toString())
                    pbLoading.visibility = View.GONE
                    rvApps.visibility = View.VISIBLE
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    if (!isAdded || view == null) return@withContext
                    pbLoading.visibility = View.GONE
                    tvEmpty.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun filterApps(query: String) {
        filteredApps.clear()
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            filteredApps.addAll(allApps)
        } else {
            filteredApps.addAll(allApps.filter {
                it.name.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            })
        }
        tvEmpty.visibility = if (filteredApps.isEmpty() && allApps.isNotEmpty()) View.VISIBLE else View.GONE
        adapter?.notifyDataSetChanged()
    }

    private fun toggle(entry: AppPickerEntry) {
        if (!selected.remove(entry.packageName)) selected.add(entry.packageName)
        updateFooter()
    }

    private fun updateFooter() {
        val count = selected.size
        btnDone.text = if (count == 0) {
            getString(R.string.app_picker_done_any)
        } else {
            resources.getQuantityString(R.plurals.app_picker_done_count, count, count)
        }
        btnClear.isEnabled = count > 0
        btnClear.alpha = if (count > 0) 1f else 0.4f
    }

    private fun deliverSelection() {
        val packages = ArrayList(selected)
        val uidByPackage = allApps.associate { it.packageName to it.uid }
        val uids = packages.map { uidByPackage[it] ?: -1 }.toIntArray()
        setFragmentResult(
            REQUEST_KEY_APPS_SELECTED,
            bundleOf(
                KEY_PACKAGE_NAMES to packages,
                KEY_APP_UIDS to uids,
            )
        )
        dismiss()
    }

    private inner class AppPickerAdapter : RecyclerView.Adapter<AppPickerAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivIcon: ImageView = view.findViewById(R.id.iv_app_picker_icon)
            val tvName: TextView = view.findViewById(R.id.tv_app_picker_name)
            val tvPackage: TextView = view.findViewById(R.id.tv_app_picker_package)
            val cbSelected: CheckBox = view.findViewById(R.id.cb_app_picker_selected)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_picker_entry, parent, false)
            return ViewHolder(view)
        }

        override fun getItemCount() = filteredApps.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entry = filteredApps[position]
            holder.tvName.text = entry.name
            holder.tvPackage.text = entry.packageName
            if (entry.icon != null) {
                holder.ivIcon.setImageDrawable(entry.icon)
            } else {
                holder.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            }
            val isSelected = entry.packageName in selected
            holder.cbSelected.isChecked = isSelected
            holder.itemView.isActivated = isSelected

            holder.itemView.setOnClickListener {
                toggle(entry)
                val nowSelected = entry.packageName in selected
                holder.cbSelected.isChecked = nowSelected
                holder.itemView.isActivated = nowSelected
            }
        }
    }

    companion object {
        const val TAG = "AppPickerDialogFragment"
        const val REQUEST_KEY_APPS_SELECTED = "request_key_apps_selected"
        const val KEY_PACKAGE_NAMES = "key_package_names"
        const val KEY_APP_UIDS = "key_app_uids"
        private const val KEY_PRESELECTED = "key_preselected"
        private const val KEY_STATE_SELECTED = "key_state_selected"

        fun newInstance(preselected: List<String> = emptyList()): AppPickerDialogFragment {
            return AppPickerDialogFragment().apply {
                arguments = Bundle().apply { putStringArrayList(KEY_PRESELECTED, ArrayList(preselected)) }
            }
        }
    }
}
