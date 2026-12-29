/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.activity

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.commit
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wireguard.android.Application
import com.wireguard.android.QuickTileService
import com.wireguard.android.R
import com.wireguard.android.backend.WgQuickBackend
import com.wireguard.android.backend.BootstrapTrust
import com.wireguard.android.preference.PreferencesPreferenceDataStore
import com.wireguard.android.util.AdminKnobs
import com.wireguard.android.util.formatFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Interface for changing application-global persistent settings.
 */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (supportFragmentManager.findFragmentById(android.R.id.content) == null) {
            supportFragmentManager.commit {
                add(android.R.id.content, SettingsFragment())
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    class SettingsFragment : PreferenceFragmentCompat() {

        // Since this is pretty much abandoned by androidx, it never got updated for proper EdgeToEdge support,
        // which is enabled everywhere for API 35. So handle the insets manually here.
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
            val view = super.onCreateView(inflater, container, savedInstanceState)
            view.fitsSystemWindows = true
            return view
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, key: String?) {
            preferenceManager.preferenceDataStore = PreferencesPreferenceDataStore(lifecycleScope, Application.getPreferencesDataStore())
            addPreferencesFromResource(R.xml.preferences)
            preferenceScreen.addPreference(Preference(requireContext()).apply {
                setTitle(R.string.bootstrap_exceptions)
                isPersistent = false
                setOnPreferenceClickListener {
                    showBootstrapExceptions()
                    true
                }
            })
            preferenceScreen.initialExpandedChildrenCount = 5

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || QuickTileService.isAdded) {
                val quickTile = preferenceManager.findPreference<Preference>("quick_tile")
                quickTile?.parent?.removePreference(quickTile)
                --preferenceScreen.initialExpandedChildrenCount
            }
            if (AdminKnobs.disableConfigExport) {
                val zipExporter = preferenceManager.findPreference<Preference>("zip_exporter")
                zipExporter?.parent?.removePreference(zipExporter)
            }
            val wgQuickOnlyPrefs = arrayOf(
                preferenceManager.findPreference("tools_installer"),
                preferenceManager.findPreference("restore_on_boot"),
                preferenceManager.findPreference<Preference>("multiple_tunnels")
            ).filterNotNull()
            wgQuickOnlyPrefs.forEach { it.isVisible = false }
            lifecycleScope.launch {
                if (Application.getBackend() is WgQuickBackend) {
                    ++preferenceScreen.initialExpandedChildrenCount
                    wgQuickOnlyPrefs.forEach { it.isVisible = true }
                } else {
                    wgQuickOnlyPrefs.forEach { it.parent?.removePreference(it) }
                }
            }
            preferenceManager.findPreference<Preference>("log_viewer")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), LogViewerActivity::class.java))
                true
            }
            val debugPacketSender = preferenceManager.findPreference<Preference>("debug_packet_sender")
            val mockScenarioSettings = preferenceManager.findPreference<Preference>("mock_scenario_settings")
            if (!com.wireguard.android.BuildConfig.DEBUG) {
                debugPacketSender?.parent?.removePreference(debugPacketSender)
                mockScenarioSettings?.parent?.removePreference(mockScenarioSettings)
            } else {
                debugPacketSender?.setOnPreferenceClickListener {
                    startActivity(Intent(requireContext(), DebugPacketActivity::class.java))
                    true
                }
                mockScenarioSettings?.setOnPreferenceClickListener {
                    val sheet = com.wireguard.android.fragment.MockScenarioBottomSheet.newInstance()
                    sheet.show(parentFragmentManager, com.wireguard.android.fragment.MockScenarioBottomSheet.TAG)
                    true
                }
            }
            val kernelModuleEnabler = preferenceManager.findPreference<Preference>("kernel_module_enabler")
            if (WgQuickBackend.hasKernelSupport()) {
                lifecycleScope.launch {
                    if (Application.getBackend() !is WgQuickBackend) {
                        try {
                            withContext(Dispatchers.IO) { Application.getRootShell().start() }
                        } catch (_: Throwable) {
                            kernelModuleEnabler?.parent?.removePreference(kernelModuleEnabler)
                        }
                    }
                }
            } else {
                kernelModuleEnabler?.parent?.removePreference(kernelModuleEnabler)
            }
        }

        private fun showBootstrapExceptions() {
            val store = BootstrapTrust(requireContext())
            val exceptions = store.addresses().flatMap { address ->
                store.exceptions(address).sorted().map { address to it }
            }
            val labels = exceptions.map { (address, exception) ->
                val detail = if (exception == BootstrapTrust.HTTP) {
                    getString(R.string.bootstrap_http_exception)
                } else {
                    formatFingerprint(exception)
                }
                "$address\n$detail"
            }
            val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.bootstrap_exceptions)
                .setNegativeButton(android.R.string.cancel, null)
            if (exceptions.isEmpty()) {
                dialog.setMessage(R.string.bootstrap_no_exceptions)
            } else {
                val actions = labels.map { getString(R.string.bootstrap_exception_action, it) }
                dialog.setItems(actions.toTypedArray()) { _, index ->
                    val (address, exception) = exceptions[index]
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.bootstrap_revoke_exception)
                        .setMessage(getString(R.string.bootstrap_revoke_details, labels[index]))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.bootstrap_revoke) { _, _ ->
                            store.revoke(address, exception)
                            showBootstrapExceptions()
                        }
                        .show()
                }
            }
            dialog.show()
        }
    }
}
