/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.fragment

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.os.BundleCompat
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.backend.BootstrapTrust
import com.wireguard.android.databinding.TunnelEditorFragmentBinding
import com.wireguard.android.databinding.TunnelEditorPeerBinding
import com.wireguard.android.model.ObservableTunnel
import com.wireguard.android.model.TunnelNameException
import com.wireguard.android.util.AdminKnobs
import com.wireguard.android.util.BiometricAuthenticator
import com.wireguard.android.util.ErrorMessages
import com.wireguard.android.util.FieldError
import com.wireguard.android.util.PathRoutingLauncher
import com.wireguard.android.util.QrCodeFromFileScanner
import com.wireguard.android.util.ScionTunnelHelper
import com.wireguard.android.util.ScitraNotify
import com.wireguard.android.util.clearError
import com.wireguard.android.util.clearFieldErrors
import com.wireguard.android.util.show
import com.wireguard.android.viewmodel.ConfigProxy
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import com.wireguard.config.Interface.TunnelMode
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Fragment for editing a WireGuard configuration.
 */
class TunnelEditorFragment : BaseFragment(), MenuProvider {
    private var haveShownKeys = false
    private var binding: TunnelEditorFragmentBinding? = null
    private var tunnel: ObservableTunnel? = null
    private var bootstrapHttpDialog: AlertDialog? = null

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val rawContents = result.contents
        if (rawContents != null) {
            val extracted = extractBootstrapUrl(rawContents)
            val v = binding?.mainContainer ?: view
            if (extracted.isNotEmpty()) {
                binding?.config?.`interface`?.bootstrapUrl = extracted
                binding?.bootstrapUrlText?.setText(extracted)
                if (v != null) ScitraNotify.success(v, R.string.scan_bootstrap_url_success)
                else ScitraNotify.success(this, R.string.scan_bootstrap_url_success)
            } else {
                if (v != null) ScitraNotify.error(v, R.string.scan_bootstrap_url_error)
                else ScitraNotify.error(this, R.string.scan_bootstrap_url_error)
            }
        }
    }

    private val imageFileScanLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val contentResolver = context?.contentResolver ?: return@launch
            val v = binding?.mainContainer ?: view
            try {
                val scanner = QrCodeFromFileScanner(contentResolver, QRCodeReader())
                val result = scanner.scan(uri)
                val extracted = extractBootstrapUrl(result.text)
                if (extracted.isNotEmpty()) {
                    binding?.config?.`interface`?.bootstrapUrl = extracted
                    binding?.bootstrapUrlText?.setText(extracted)
                    if (v != null) ScitraNotify.success(v, R.string.scan_bootstrap_url_success)
                    else ScitraNotify.success(this@TunnelEditorFragment, R.string.scan_bootstrap_url_success)
                } else {
                    if (v != null) ScitraNotify.error(v, R.string.scan_bootstrap_url_error)
                    else ScitraNotify.error(this@TunnelEditorFragment, R.string.scan_bootstrap_url_error)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to decode QR code from image", e)
                if (v != null) ScitraNotify.error(v, R.string.error_no_qr_found)
                else ScitraNotify.error(this@TunnelEditorFragment, R.string.error_no_qr_found)
            }
        }
    }

    private fun startQrScan() {
        val v = binding?.mainContainer ?: view
        val ctx = context ?: return
        if (ctx.packageManager?.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) != true) {
            if (v != null) ScitraNotify.warning(v, R.string.error_no_camera)
            else ScitraNotify.warning(this, R.string.error_no_camera)
            imageFileScanLauncher.launch("image/*")
            return
        }
        val options = ScanOptions()
            .setOrientationLocked(false)
            .setBeepEnabled(false)
            .setPrompt(getString(R.string.scan_bootstrap_url_prompt))
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        qrScanLauncher.launch(options)
    }

    var advancedMode: Boolean = false
        private set
    var isScionMode: Boolean = true
        private set

    fun toggleAdvancedMode() {
        advancedMode = !advancedMode
        updateEyeIcon()
        refreshPeerBindings()
    }

    private fun refreshPeerBindings() {
        binding?.peersLayout?.let { peersLayout ->
            for (i in 0 until peersLayout.childCount) {
                val child = peersLayout.getChildAt(i)
                val peerBinding = androidx.databinding.DataBindingUtil.getBinding<androidx.databinding.ViewDataBinding>(child)
                peerBinding?.invalidateAll()
            }
        }
    }

    private fun updateEyeIcon() {
        val binding = binding ?: return
        if (advancedMode) {
            binding.btnToggleAdvanced.setImageResource(R.drawable.ic_visibility_off)
            binding.btnToggleAdvanced.contentDescription = getString(R.string.hide_advanced_fields)
        } else {
            binding.btnToggleAdvanced.setImageResource(R.drawable.ic_visibility)
            binding.btnToggleAdvanced.contentDescription = getString(R.string.show_advanced_fields)
        }
    }

    fun setScionMode(scion: Boolean) {
        setScionMode(scion, notifyIfAdded = true)
    }

    fun setScionMode(scion: Boolean, notifyIfAdded: Boolean) {
        isScionMode = scion
        val binding = binding ?: return
        val context = context ?: return

        // TunnelMode auf dem Interface setzen
        binding.config?.`interface`?.tunnelMode = if (scion) "SCION" else "IP"

        if (scion) {
            binding.tabScion.setBackgroundResource(R.drawable.scitra_tab_selected_bg)
            binding.tabScion.setTextColor(context.getColor(R.color.scitra_on_primary))
            binding.tabIp.setBackgroundResource(android.R.color.transparent)
            binding.tabIp.setTextColor(context.getColor(R.color.scitra_on_surface_variant))
            binding.bootstrapUrlLayout.visibility = View.VISIBLE
            binding.cardPathRouting.visibility = View.VISIBLE

            // Automatically ensure all existing peers contain fc00::/8 in SCION mode
            var anyAdded = false
            binding.config?.peers?.forEach { peer ->
                val (updated, added) = ScionTunnelHelper.ensureScionAllowedIp(peer.allowedIps)
                if (added) {
                    peer.allowedIps = updated
                    anyAdded = true
                }
            }
            if (anyAdded && notifyIfAdded) {
                ScitraNotify.info(binding.mainContainer, R.string.scion_allowed_ips_auto_added, title = "SCION ROUTING")
            }
        } else {
            binding.tabScion.setBackgroundResource(android.R.color.transparent)
            binding.tabScion.setTextColor(context.getColor(R.color.scitra_on_surface_variant))
            binding.tabIp.setBackgroundResource(R.drawable.scitra_tab_selected_bg)
            binding.tabIp.setTextColor(context.getColor(R.color.scitra_on_primary))
            binding.bootstrapUrlText.clearError()
            binding.bootstrapUrlLayout.visibility = View.GONE
            binding.cardPathRouting.visibility = View.GONE
        }
        // Wichtig: bootstrapUrl und pathPolicy NICHT löschen!
        refreshPeerBindings()
        refreshBootstrapHttpStatus()
    }

    private fun onConfigLoaded(config: Config) {
        val proxy = ConfigProxy(config)
        binding?.config = proxy
        pathPolicyJson = proxy.`interface`.pathPolicy
        // TunnelMode als Quelle der Wahrheit verwenden
        setScionMode(proxy.`interface`.tunnelMode == "SCION")
        updatePathRoutingStatus()
    }

    private fun onConfigSaved(savedTunnel: Tunnel, throwable: Throwable?) {
        val ctx = activity ?: Application.get()
        if (throwable == null) {
            val message = ctx.getString(R.string.config_save_success, savedTunnel.name)
            Log.d(TAG, message)
            val binding = binding
            if (binding != null)
                ScitraNotify.success(binding.mainContainer, message)
            else
                ScitraNotify.success(ctx, message)
            onFinished()
        } else {
            val error = ErrorMessages[throwable]
            val message = ctx.getString(R.string.config_save_error, savedTunnel.name, error)
            Log.e(TAG, message, throwable)
            val binding = binding
            if (binding != null)
                ScitraNotify.error(binding.mainContainer, message)
            else
                ScitraNotify.error(ctx, message)
        }
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.config_editor, menu)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        binding = TunnelEditorFragmentBinding.inflate(inflater, container, false)
        binding?.apply {
            executePendingBindings()
            privateKeyTextLayout.setEndIconOnClickListener { config?.`interface`?.generateKeyPair() }
            bootstrapUrlLayout.setEndIconOnClickListener { startQrScan() }
            bootstrapUrlLayout.setEndIconOnLongClickListener {
                imageFileScanLauncher.launch("image/*")
                true
            }
            // Scanning a URL or generating a key is the quickest way to fix a missing one, so the
            // error icon must not replace those buttons.
            bootstrapUrlLayout.errorIconDrawable = null
            privateKeyTextLayout.errorIconDrawable = null
            // These two are so narrow that the error icon would hide part of the number.
            listenPortLabelLayout.errorIconDrawable = null
            mtuLabelLayout.errorIconDrawable = null
            bootstrapUrlText.doAfterTextChanged { refreshBootstrapHttpStatus() }
            bootstrapHttpRevoke.setOnClickListener { confirmBootstrapHttpRevocation() }
        }
        return binding?.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)

        childFragmentManager.setFragmentResultListener(
            PathRoutingDialogFragment.REQUEST_KEY_PATH_ROUTING,
            viewLifecycleOwner
        ) { _, bundle ->
            val resultJson = bundle.getString(PathRoutingDialogFragment.KEY_RESULT_JSON) ?: return@setFragmentResultListener
            pathPolicyJson = resultJson
            binding?.config?.`interface`?.pathPolicy = resultJson
            updatePathRoutingStatus()
            val ctx = context
            val binding = binding
            if (isAdded && binding != null) {
                ScitraNotify.success(binding.mainContainer, R.string.path_routing_applied)
            } else if (isAdded && ctx != null) {
                ScitraNotify.success(ctx, R.string.path_routing_applied)
            }
        }
    }

    override fun onDestroyView() {
        bootstrapHttpDialog?.dismiss()
        bootstrapHttpDialog = null
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        refreshBootstrapHttpStatus()
    }

    private fun refreshBootstrapHttpStatus() {
        val binding = binding ?: return
        val address = binding.bootstrapUrlText.text.toString().trim()
        val show = isScionMode && isHttpBootstrap(address)
        binding.bootstrapHttpControls.isVisible = show
        if (!show) return

        val allowed = BootstrapTrust.HTTP in BootstrapTrust(requireContext()).exceptions(address)
        binding.bootstrapHttpStatus.setText(
            if (allowed) R.string.bootstrap_http_allowed else R.string.bootstrap_http_hint
        )
        binding.bootstrapHttpRevoke.isVisible = allowed
    }

    private fun confirmBootstrapHttpRevocation() {
        val binding = binding ?: return
        val address = binding.bootstrapUrlText.text.toString().trim()
        if (!isScionMode || !isHttpBootstrap(address) || bootstrapHttpDialog?.isShowing == true) return

        val trust = BootstrapTrust(requireContext())
        bootstrapHttpDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.bootstrap_revoke_exception)
            .setMessage(getString(R.string.bootstrap_revoke_details, address))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.bootstrap_revoke) { _, _ ->
                trust.revoke(address, BootstrapTrust.HTTP)
                refreshBootstrapHttpStatus()
            }
            .show()
    }

    private fun isHttpBootstrap(address: String) = Uri.parse(address).scheme.equals("http", ignoreCase = true)

    private fun onFinished() {
        // Hide the keyboard; it rarely goes away on its own.
        val activity = activity ?: return
        val focusedView = activity.currentFocus
        if (focusedView != null) {
            val inputManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            inputManager?.hideSoftInputFromWindow(
                focusedView.windowToken,
                InputMethodManager.HIDE_NOT_ALWAYS
            )
        }
        parentFragmentManager.popBackStackImmediate()

        // If we just made a new one, save it to select the details page.
        if (selectedTunnel != tunnel)
            selectedTunnel = tunnel
    }

    fun onSaveClick() {
        val binding = binding ?: return
        val scion = isScionMode || binding.config?.`interface`?.tunnelMode == "SCION"

        binding.mainContainer.clearFieldErrors()
        val errors = listOfNotNull(
            nameError(binding),
            if (scion && binding.bootstrapUrlText.text.isNullOrBlank())
                FieldError(binding.bootstrapUrlText, getString(R.string.error_bootstrap_url_required))
            else null,
            configError(binding)
        )
        if (errors.show()) return

        if (scion) {
            // PathPolicy-JSON vom Dialog übernehmen (SCION-Modus)
            binding.config?.`interface`?.pathPolicy = pathPolicyJson
            // Ensure all peers contain fc00::/8 in SCION mode before resolving
            binding.config?.peers?.forEach { peer ->
                val (updated, added) = ScionTunnelHelper.ensureScionAllowedIp(peer.allowedIps)
                if (added) {
                    peer.allowedIps = updated
                }
            }
        }
        // tunnelMode wurde bereits in setScionMode() gesetzt.
        // bootstrapUrl und pathPolicy bleiben erhalten (auch bei IP-Modus).
        val newConfig = try {
            binding!!.config!!.resolve()
        } catch (e: Throwable) {
            val error = ErrorMessages[e]
            val tunnelName = if (tunnel == null) binding!!.name else tunnel!!.name
            val message = getString(R.string.config_save_error, tunnelName, error)
            Log.e(TAG, message, e)
            ScitraNotify.error(binding!!.mainContainer, error)
            return
        }
        saveConfig(newConfig)
    }

    private fun nameError(binding: TunnelEditorFragmentBinding): FieldError? {
        val name = binding.name.orEmpty()
        if (!Tunnel.isNameInvalid(name)) return null
        val message = if (name.isEmpty()) R.string.error_name_required else R.string.tunnel_error_invalid_name
        return FieldError(binding.interfaceNameText, getString(message))
    }

    /** The first input, from the top of the form, that the config does not accept. */
    private fun configError(binding: TunnelEditorFragmentBinding): FieldError? {
        val config = binding.config ?: return null
        try {
            config.`interface`.resolve()
        } catch (e: BadConfigException) {
            val input = when (e.location) {
                BadConfigException.Location.PRIVATE_KEY -> binding.privateKeyText
                BadConfigException.Location.ADDRESS -> binding.addressesLabelText
                BadConfigException.Location.LISTEN_PORT -> binding.listenPortText
                BadConfigException.Location.DNS -> binding.dnsServersText
                BadConfigException.Location.MTU -> binding.mtuText
                else -> null
            }
            return input?.let { fieldError(it, e) }
        }
        config.peers.forEachIndexed { index, peer ->
            try {
                peer.resolve()
            } catch (e: BadConfigException) {
                val row = binding.peersLayout.getChildAt(index) ?: return null
                val peerBinding = DataBindingUtil.getBinding<TunnelEditorPeerBinding>(row) ?: return null
                val input = when (e.location) {
                    BadConfigException.Location.PUBLIC_KEY -> peerBinding.publicKeyText
                    BadConfigException.Location.PRE_SHARED_KEY -> peerBinding.preSharedKeyText
                    BadConfigException.Location.PERSISTENT_KEEPALIVE -> peerBinding.persistentKeepaliveText
                    BadConfigException.Location.ENDPOINT -> peerBinding.endpointText
                    BadConfigException.Location.ALLOWED_IPS -> peerBinding.allowedIpsText
                    else -> null
                }
                if (!advancedMode && (input === peerBinding.preSharedKeyText || input === peerBinding.persistentKeepaliveText)) {
                    // The field is hidden; the user has to see it to correct it.
                    toggleAdvancedMode()
                    peerBinding.executePendingBindings()
                }
                return input?.let { fieldError(it, e) }
            }
        }
        return null
    }

    private fun fieldError(input: EditText, e: BadConfigException): FieldError {
        val missing = e.reason == BadConfigException.Reason.MISSING_ATTRIBUTE
        val full = when {
            missing && e.location == BadConfigException.Location.PRIVATE_KEY -> getString(R.string.error_private_key_required)
            missing && e.location == BadConfigException.Location.PUBLIC_KEY -> getString(R.string.error_public_key_required)
            else -> ErrorMessages[e]
        }
        // These two fields have room for a few words only; the notification has the full text.
        val short = when (e.location) {
            BadConfigException.Location.LISTEN_PORT -> getString(R.string.error_listen_port)
            BadConfigException.Location.MTU -> getString(R.string.bad_config_reason_invalid_number)
            else -> full
        }
        return FieldError(input, short, full)
    }

    /** Shows [message] at the name field if the name is the problem. */
    private fun showNameError(throwable: Throwable, message: String): Boolean {
        val binding = binding ?: return false
        if (throwable !is TunnelNameException) return false
        return listOf(FieldError(binding.interfaceNameText, ErrorMessages[throwable], message)).show()
    }

    private fun saveConfig(newConfig: Config) {
        val binding = binding ?: return
        val activity = requireActivity()
        activity.lifecycleScope.launch {
            when {
                tunnel == null -> {
                    Log.d(TAG, "Attempting to create new tunnel " + binding!!.name)
                    val manager = Application.getTunnelManager()
                    try {
                        onTunnelCreated(manager.create(binding!!.name!!, newConfig), null)
                    } catch (e: Throwable) {
                        onTunnelCreated(null, e)
                    }
                }

                tunnel!!.name != binding!!.name -> {
                    Log.d(TAG, "Attempting to rename tunnel to " + binding!!.name)
                    try {
                        tunnel!!.setNameAsync(binding!!.name!!)
                        onTunnelRenamed(tunnel!!, newConfig, null)
                    } catch (e: Throwable) {
                        onTunnelRenamed(tunnel!!, newConfig, e)
                    }
                }

                else -> {
                    Log.d(TAG, "Attempting to save config of " + tunnel!!.name)
                    try {
                        tunnel!!.setConfigAsync(newConfig)
                        onConfigSaved(tunnel!!, null)
                    } catch (e: Throwable) {
                        onConfigSaved(tunnel!!, e)
                    }
                }
            }
        }
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        if (menuItem.itemId == R.id.menu_action_save) {
            onSaveClick()
            return true
        }
        return false
    }

    @Suppress("UNUSED_PARAMETER")
    fun onRequestSetExcludedIncludedApplications(view: View?) {
        if (binding != null) {
            var isExcluded = true
            var selectedApps = ArrayList(binding!!.config!!.`interface`.excludedApplications)
            if (selectedApps.isEmpty()) {
                selectedApps = ArrayList(binding!!.config!!.`interface`.includedApplications)
                if (selectedApps.isNotEmpty())
                    isExcluded = false
            }
            val fragment = AppListDialogFragment.newInstance(selectedApps, isExcluded)
            childFragmentManager.setFragmentResultListener(AppListDialogFragment.REQUEST_SELECTION, viewLifecycleOwner) { _, bundle ->
                requireNotNull(binding) { "Tried to set excluded/included apps while no view was loaded" }
                val newSelections = requireNotNull(bundle.getStringArray(AppListDialogFragment.KEY_SELECTED_APPS))
                val excluded = requireNotNull(bundle.getBoolean(AppListDialogFragment.KEY_IS_EXCLUDED))
                if (excluded) {
                    binding!!.config!!.`interface`.includedApplications.clear()
                    binding!!.config!!.`interface`.excludedApplications.apply {
                        clear()
                        addAll(newSelections)
                    }
                } else {
                    binding!!.config!!.`interface`.excludedApplications.clear()
                    binding!!.config!!.`interface`.includedApplications.apply {
                        clear()
                        addAll(newSelections)
                    }
                }
            }
            fragment.show(childFragmentManager, null)
        }
    }

    private var pathPolicyJson: String = ""

    @Suppress("UNUSED_PARAMETER")
    fun onOpenPathRouting(view: View?) {
        // Draft JSON: the editor saves it together with the rest of the tunnel config.
        val tunnelName = tunnel?.name ?: binding?.name
        PathRoutingLauncher.open(this, pathPolicyJson, tunnelName)
    }

    private fun updatePathRoutingStatus() {
        val binding = binding ?: return
        val context = context ?: return
        val res = context.resources
        if (pathPolicyJson.isBlank()) {
            binding.pathRoutingStatus.setText(R.string.path_routing_status_default)
            binding.pathRoutingStatus.setTextColor(context.getColor(R.color.scitra_on_surface_variant))
            binding.pathRoutingStatus.setBackgroundResource(R.drawable.scitra_chip_unselected)
            binding.pathRoutingSummary.visibility = View.GONE
            binding.cardPathRouting.contentDescription = res.getString(R.string.path_routing_open)
            return
        }
        binding.pathRoutingStatus.setText(R.string.path_routing_status_custom)
        binding.pathRoutingStatus.setTextColor(context.getColor(R.color.scitra_on_primary))
        binding.pathRoutingStatus.setBackgroundResource(R.drawable.scitra_chip_selected)

        val summary = try {
            val config = com.wireguard.android.util.PathPolicyParser.parseConfig(pathPolicyJson)
            val customPolicyCount = config.policies.keys.count { it != "default" }
            val lines = mutableListOf(PathRoutingLauncher.summaryText(res, config.matchers.size, customPolicyCount))
            config.legacyApps?.takeIf { it.packages.isNotEmpty() }?.let { apps ->
                val mode = if (apps.mode == com.wireguard.android.model.AppFilterMode.EXCLUDE) "excluded" else "included"
                lines.add("Legacy apps: ${apps.packages.size} $mode")
            }
            lines.joinToString("\n")
        } catch (e: Exception) {
            res.getString(R.string.path_routing_status_custom)
        }
        binding.pathRoutingSummary.text = summary
        binding.pathRoutingSummary.visibility = View.VISIBLE
        binding.cardPathRouting.contentDescription = PathRoutingLauncher.entryContentDescription(res, summary)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (binding != null) outState.putParcelable(KEY_LOCAL_CONFIG, binding!!.config)
        outState.putString(KEY_ORIGINAL_NAME, if (tunnel == null) null else tunnel!!.name)
        super.onSaveInstanceState(outState)
    }

    override fun onSelectedTunnelChanged(
        oldTunnel: ObservableTunnel?,
        newTunnel: ObservableTunnel?
    ) {
        tunnel = newTunnel
        if (binding == null) return
        binding!!.config = ConfigProxy()
        if (tunnel != null) {
            binding!!.name = tunnel!!.name
            lifecycleScope.launch {
                try {
                    onConfigLoaded(tunnel!!.getConfigAsync())
                } catch (_: Throwable) {
                }
            }
        } else {
            binding!!.name = ""
            pathPolicyJson = ""
            setScionMode(true)
            updatePathRoutingStatus()
        }
    }

    private fun onTunnelCreated(newTunnel: ObservableTunnel?, throwable: Throwable?) {
        val ctx = activity ?: Application.get()
        if (throwable == null) {
            tunnel = newTunnel
            val message = ctx.getString(R.string.tunnel_create_success, tunnel!!.name)
            Log.d(TAG, message)
            val binding = binding
            if (binding != null)
                ScitraNotify.success(binding.mainContainer, message)
            else
                ScitraNotify.success(ctx, message)
            onFinished()
        } else {
            val error = ErrorMessages[throwable]
            val message = ctx.getString(R.string.tunnel_create_error, error)
            Log.e(TAG, message, throwable)
            if (showNameError(throwable, message)) return
            val binding = binding
            if (binding != null)
                ScitraNotify.error(binding.mainContainer, message)
            else
                ScitraNotify.error(ctx, message)
        }
    }

    private suspend fun onTunnelRenamed(
        renamedTunnel: ObservableTunnel, newConfig: Config,
        throwable: Throwable?
    ) {
        val ctx = activity ?: Application.get()
        if (throwable == null) {
            val message = ctx.getString(R.string.tunnel_rename_success, renamedTunnel.name)
            Log.d(TAG, message)
            // Now save the rest of configuration changes.
            Log.d(TAG, "Attempting to save config of renamed tunnel " + tunnel!!.name)
            try {
                renamedTunnel.setConfigAsync(newConfig)
                onConfigSaved(renamedTunnel, null)
            } catch (e: Throwable) {
                onConfigSaved(renamedTunnel, e)
            }
        } else {
            val error = ErrorMessages[throwable]
            val message = ctx.getString(R.string.tunnel_rename_error, error)
            Log.e(TAG, message, throwable)
            if (showNameError(throwable, message)) return
            val binding = binding
            if (binding != null)
                ScitraNotify.error(binding.mainContainer, message)
            else
                ScitraNotify.error(ctx, message)
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        binding ?: return
        binding!!.fragment = this
        if (savedInstanceState == null) {
            onSelectedTunnelChanged(null, selectedTunnel)
        } else {
            tunnel = selectedTunnel
            val config = BundleCompat.getParcelable(savedInstanceState, KEY_LOCAL_CONFIG, ConfigProxy::class.java)!!
            val originalName = savedInstanceState.getString(KEY_ORIGINAL_NAME)
            if (tunnel != null && tunnel!!.name != originalName) {
                onSelectedTunnelChanged(null, tunnel)
            } else {
                binding!!.config = config
                pathPolicyJson = config.`interface`.pathPolicy
                setScionMode(config.`interface`.tunnelMode == "SCION")
                updatePathRoutingStatus()
            }
        }
        super.onViewStateRestored(savedInstanceState)
    }

    private var showingAuthenticator = false

    fun onKeyClick(view: View) = onKeyFocusChange(view, true)

    fun onKeyFocusChange(view: View, isFocused: Boolean) {
        if (!isFocused || showingAuthenticator) return
        val edit = view as? EditText ?: return
        if (edit.inputType == InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) return
        if (!haveShownKeys && edit.text.isNotEmpty()) {
            if (AdminKnobs.disableConfigExport) return
            showingAuthenticator = true
            BiometricAuthenticator.authenticate(R.string.biometric_prompt_private_key_title, this) {
                showingAuthenticator = false
                when (it) {
                    is BiometricAuthenticator.Result.Success, is BiometricAuthenticator.Result.HardwareUnavailableOrDisabled -> {
                        haveShownKeys = true
                        showPrivateKey(edit)
                    }

                    is BiometricAuthenticator.Result.Failure -> {
                        ScitraNotify.error(binding!!.mainContainer, it.message)
                    }

                    is BiometricAuthenticator.Result.Cancelled -> {}
                }
            }
        } else {
            showPrivateKey(edit)
        }
    }

    private fun showPrivateKey(edit: EditText) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        edit.inputType = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }

    companion object {
        private const val KEY_LOCAL_CONFIG = "local_config"
        private const val KEY_ORIGINAL_NAME = "original_name"
        private const val TAG = "WireGuard/TunnelEditorFragment"

        fun extractBootstrapUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""

            // Case 1: JSON payload (e.g. {"bootstrap_url": "https://..."})
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                val regex = Regex(""""(?:bootstrap_url|bootstrapUrl|bootstrap|url|link)"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
                val match = regex.find(trimmed)
                if (match != null) {
                    val candidate = match.groupValues[1].trim().trim('"', '\'')
                    if (candidate.isNotEmpty()) return candidate
                }
                try {
                    val json = JSONObject(trimmed)
                    for (key in arrayOf("bootstrap_url", "bootstrapUrl", "bootstrap", "url", "link")) {
                        if (json.has(key) && !json.isNull(key)) {
                            val candidate = json.getString(key).trim().trim('"', '\'')
                            if (candidate.isNotEmpty()) return candidate
                        }
                    }
                } catch (_: Throwable) {}
            }

            // Case 2: Config file containing "BootstrapUrl = ..." or "BootstrapURL = ..."
            for (line in trimmed.lines()) {
                val lineTrimmed = line.trim()
                if (lineTrimmed.startsWith("#") || lineTrimmed.startsWith(";")) continue
                val parts = lineTrimmed.split("=", limit = 2)
                if (parts.size == 2) {
                    val key = parts[0].trim()
                    if (key.equals("BootstrapUrl", ignoreCase = true) || key.equals("Bootstrap_Url", ignoreCase = true)) {
                        val candidate = parts[1].trim().trim('"', '\'')
                        if (candidate.isNotEmpty()) return candidate
                    }
                }
            }

            // Case 3: Direct URL string (strip surrounding quotes if any)
            return trimmed.trim('"', '\'')
        }
    }
}


