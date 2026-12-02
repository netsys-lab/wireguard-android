/*
 * Copyright © 2017-2025 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.wireguard.android.backend;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import android.util.Log;

import com.wireguard.android.backend.BackendException.Reason;
import com.wireguard.android.backend.Tunnel.State;
import com.wireguard.android.tunnel.BuildConfig;
import com.wireguard.android.util.SharedLibraryLoader;
import com.wireguard.config.Config;
import com.wireguard.config.InetEndpoint;
import com.wireguard.config.InetNetwork;
import com.wireguard.config.Peer;
import com.wireguard.crypto.Key;
import com.wireguard.crypto.KeyFormatException;
import com.wireguard.util.NonNullForAll;

import java.io.File;
import java.net.InetAddress;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import androidx.annotation.Nullable;
import androidx.collection.ArraySet;

/**
 * Implementation of {@link Backend} that uses the wireguard-go userspace implementation to provide
 * WireGuard tunnels.
 */
@NonNullForAll
public final class GoBackend implements Backend {
    private static final int DNS_RESOLUTION_RETRIES = 10;
    private static final String TAG = "WireGuard/GoBackend";
    private static final String TAG_SCION = "WireGuard/GoBackend/SCION";

    // SCION logging configuration: values generated from gradle/scion-logging.properties.
    // Debug builds use project-configured values; release builds are hardcoded to safe defaults.
    private static final String SCION_LOG_LEVEL = BuildConfig.SCION_LOG_LEVEL;
    private static final String SCION_LOG_COMPONENTS = BuildConfig.SCION_LOG_COMPONENTS;
    private static final boolean SCION_LOG_FULL_TOPOLOGY = BuildConfig.SCION_LOG_FULL_TOPOLOGY;
    private static final boolean SCION_LOG_PACKET_BYTES = BuildConfig.SCION_LOG_PACKET_BYTES;
    private static final boolean SCION_LOG_PATH_BYTES = BuildConfig.SCION_LOG_PATH_BYTES;
    private static final boolean SCION_LOG_INTERNAL_STRUCTS = BuildConfig.SCION_LOG_INTERNAL_STRUCTS;

    // Core WireGuard daemon log level. Values: "verbose", "error", "silent".
    private static final String WIREGUARD_CORE_LOG_LEVEL = BuildConfig.WIREGUARD_CORE_LOG_LEVEL;
    @Nullable private static AlwaysOnCallback alwaysOnCallback;
    private static CompletableFuture<VpnService> vpnService = new CompletableFuture<>();
    private final Context context;
    private final BootstrapTrust bootstrapTrust;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    @Nullable private volatile Object bootstrapAttempt;
    @Nullable private BootstrapFailure bootstrapFailure;
    @Nullable private Runnable bootstrapListener;
    @Nullable private Config currentConfig;
    @Nullable private Tunnel currentTunnel;
    private int currentTunnelHandle = -1;
    /** Attributes flows to apps; {@code null} below Android 10 (no lookup API). */
    @Nullable private final FlowOwnerTracker flowOwnerTracker;

    /**
     * Public constructor for GoBackend.
     *
     * @param context An Android {@link Context}
     */
    public GoBackend(final Context context) {
        SharedLibraryLoader.loadSharedLibrary(context, "wg-go");
        this.context = context;
        bootstrapTrust = new BootstrapTrust(context);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            flowOwnerTracker = new FlowOwnerTracker(new FlowOwnerTracker.NativeBridge() {
                @Override
                public int setNewFlowEventsEnabled(final int tunnelHandle, final boolean enabled) {
                    return wgSetNewFlowEventsEnabled(tunnelHandle, enabled);
                }

                @Override
                @Nullable
                public String waitNewFlows(final int tunnelHandle, final int timeoutMs, final int maxEvents) {
                    return wgWaitNewFlows(tunnelHandle, timeoutMs, maxEvents);
                }
            }, new ConnectivityOwnerLookup(context));
        } else {
            flowOwnerTracker = null;
        }
    }

    /**
     * Set a {@link AlwaysOnCallback} to be invoked when {@link VpnService} is started by the
     * system's Always-On VPN mode.
     *
     * @param cb Callback to be invoked
     */
    public static void setAlwaysOnCallback(final AlwaysOnCallback cb) {
        alwaysOnCallback = cb;
    }

    @Nullable private static native String wgGetConfig(int handle);

    private static native int wgGetSocketV4(int handle);

    private static native int wgGetSocketV6(int handle);

    private static native void wgTurnOff(int handle);

    private static native int wgTurnOn(String ifName, int tunFd, String settings);

    private static native void wgSetCoreLogLevel(int level);

    private static native void wgSetMockMode(boolean enabled, String scenario);

    private static boolean isMockMode = false;
    private static String currentMockScenario = "default";

    public static boolean isMockMode() {
        return isMockMode;
    }

    public static String getCurrentMockScenario() {
        return currentMockScenario;
    }

    public static void setMockMode(final boolean enabled, @Nullable final String scenario) {
        isMockMode = enabled;
        currentMockScenario = scenario != null ? scenario : "default";
        wgSetMockMode(enabled, currentMockScenario);
    }

    public static void setMockMode(final boolean enabled) {
        setMockMode(enabled, "default");
    }

    private static native String wgVersion();

    @Nullable private static native String wgScionTestBridge(String inputPath);

    private static native String wgScionBootstrap(String configDir, String bootstrapURL);
    private static native String wgInitScion(int handle, String configDir, String interfaceName);
    private static native String wgGetScionStatus(int handle);
    private static native String wgGetSCIONInfo(int handle);
    @Nullable private static native String wgGetFlows(int handle);
    @Nullable private static native String wgGetFlowPaths(int handle, long flowId);
    @Nullable private static native String wgSetFlowPathOverride(int handle, long flowId, String fingerprint);
    @Nullable private static native String wgClearFlowPathOverride(int handle, long flowId);
    private static native int wgSetNewFlowEventsEnabled(int handle, boolean enabled);
    /** Blocks up to timeoutMs; only call from {@link FlowOwnerTracker}'s worker thread. */
    @Nullable private static native String wgWaitNewFlows(int handle, int timeoutMs, int maxEvents);
    @Nullable private static native String wgReloadPolicy(int handle, String policyJSON);
    private static native String wgInitScionWithBootstrapRetry(
        int tunnelHandle,
        String configDir,
        String interfaceName,
        String bootstrapUrl,
        String localIPv4,
        String localIPv6,
        String logLevel,
        String logComponents,
        boolean logFullTopology,
        boolean logPacketBytes,
        boolean logPathBytes,
        boolean logInternalStructs,
        String bootstrapTrustJson
    );

    /**
     * This gives a path like /data/data/com.wireguard.android.debug/files/scion/
     */
    public String getScionConfigDir() {
        File scionDir = new File(context.getFilesDir(), "scion");
        scionDir.mkdirs();
        return scionDir.getAbsolutePath();
    }

    /**
     * public Java methods that use currentTunnelHandle
     */
    public String scionBootstrap(final String configDir, final String bootstrapURL) {
        return wgScionBootstrap(configDir, bootstrapURL);
    }
    public String initScion(final String configDir) {
        if (currentTunnelHandle == -1)
            return "no tunnel running";
        return wgInitScion(currentTunnelHandle, configDir, currentTunnel != null ? currentTunnel.getName() : "");
    }
    public String getScionStatus() {
        if (currentTunnelHandle == -1)
            return "{}";
        return wgGetScionStatus(currentTunnelHandle);
    }
    public String getSCIONInfo() {
        if (currentTunnelHandle == -1)
            return "{}";
        return wgGetSCIONInfo(currentTunnelHandle);
    }
    @Override
    @Nullable
    public String getFlows(final Tunnel tunnel) {
        if (tunnel != currentTunnel || currentTunnelHandle == -1) {
            android.util.Log.w(TAG, "[FLOW-DEBUG] [GoBackend] getFlows: tunnel inactive or mismatch! requested=" +
                    (tunnel != null ? tunnel.getName() : "null") + ", current=" +
                    (currentTunnel != null ? currentTunnel.getName() : "null") + ", handle=" + currentTunnelHandle);
            return "{\"flows\":[],\"error\":\"tunnel_not_running\"}";
        }
        final String json = wgGetFlows(currentTunnelHandle);
        final int len = json != null ? json.length() : 0;
        final String preview = (json != null && json.length() > 200) ? json.substring(0, 200) + "..." : json;
        android.util.Log.d(TAG, "[FLOW-DEBUG] [GoBackend] getFlows(handle=" + currentTunnelHandle + ") returned len=" + len + ": " + preview);
        return json;
    }
    @Override
    @Nullable
    public String getFlowPaths(final Tunnel tunnel, final long flowId) {
        if (tunnel != currentTunnel || currentTunnelHandle == -1) {
            android.util.Log.w(TAG, "[FLOW-DEBUG] [GoBackend] getFlowPaths: tunnel inactive or mismatch! handle=" + currentTunnelHandle);
            return "{\"error\":\"tunnel_not_running\"}";
        }
        if (flowId < 0) {
            android.util.Log.w(TAG, "[FLOW-DEBUG] [GoBackend] getFlowPaths: invalid flowId=" + flowId);
            return "{\"error\":\"invalid_flow_id\"}";
        }
        final String json = wgGetFlowPaths(currentTunnelHandle, flowId);
        android.util.Log.d(TAG, "[FLOW-DEBUG] [GoBackend] getFlowPaths(flowId=" + flowId + ") returned: " + json);
        return json;
    }
    @Override
    @Nullable
    public String setFlowPathOverride(final Tunnel tunnel, final long flowId, final String fingerprint) {
        if (tunnel != currentTunnel || currentTunnelHandle == -1) {
            android.util.Log.w(TAG, "[FLOW-DEBUG] [GoBackend] setFlowPathOverride: tunnel inactive or mismatch! handle=" + currentTunnelHandle);
            return "{\"error\":\"tunnel_not_running\"}";
        }
        if (flowId < 0)
            return "{\"error\":\"invalid_flow_id\"}";
        if (fingerprint == null || fingerprint.isEmpty())
            return "{\"error\":\"empty_fingerprint\"}";
        android.util.Log.d(TAG, "[FLOW-DEBUG] [GoBackend] setFlowPathOverride: flowId=" + flowId + ", fingerprint=" + fingerprint);
        return wgSetFlowPathOverride(currentTunnelHandle, flowId, fingerprint);
    }
    @Override
    @Nullable
    public String clearFlowPathOverride(final Tunnel tunnel, final long flowId) {
        if (tunnel != currentTunnel || currentTunnelHandle == -1)
            return "{\"error\":\"tunnel_not_running\"}";
        if (flowId < 0)
            return "{\"error\":\"invalid_flow_id\"}";
        return wgClearFlowPathOverride(currentTunnelHandle, flowId);
    }

    @Override
    public Map<Long, FlowOwner> getFlowOwners(final Tunnel tunnel) {
        if (flowOwnerTracker == null || tunnel != currentTunnel || currentTunnelHandle == -1)
            return Collections.emptyMap();
        return flowOwnerTracker.getOwners();
    }

    @Override
    public FlowOwnerTrackingState getFlowOwnerTrackingState() {
        if (flowOwnerTracker == null)
            return FlowOwnerTrackingState.UNSUPPORTED;
        return flowOwnerTracker.isActive() ? FlowOwnerTrackingState.ACTIVE : FlowOwnerTrackingState.INACTIVE;
    }

    @Override
    public void retainFlowOwners(final Tunnel tunnel, final Set<Long> flowIds) {
        if (flowOwnerTracker != null && tunnel == currentTunnel)
            flowOwnerTracker.retainOnly(flowIds);
    }

    /** Starts app attribution for the freshly started tunnel (Android 10+, real backend only). */
    private void startFlowOwnerTracking(final int tunnelHandle) {
        if (flowOwnerTracker == null) {
            Log.i(TAG, "Flow owner tracking unsupported below Android 10");
            return;
        }
        if (isMockMode) {
            Log.d(TAG, "Flow owner tracking skipped in mock mode");
            return;
        }
        try {
            flowOwnerTracker.start(tunnelHandle);
        } catch (final Throwable t) {
            Log.e(TAG, "Failed to start flow owner tracking", t);
        }
    }

    @Override
    @Nullable
    public String reloadPolicy(final Tunnel tunnel, final String policyJson) {
        if (tunnel != currentTunnel || currentTunnelHandle == -1)
            return "{\"error\":\"tunnel_not_running\"}";
        final String configDir = getScionConfigDir();
        final File policyFile = new File(configDir, "policy.json");
        try {
            if (policyJson != null && !policyJson.trim().isEmpty()) {
                java.nio.file.Files.write(policyFile.toPath(), policyJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                Log.i(TAG_SCION, "Wrote path policy to " + policyFile.getAbsolutePath());
            } else if (policyFile.exists()) {
                policyFile.delete();
                Log.i(TAG_SCION, "Deleted path policy file " + policyFile.getAbsolutePath());
            }
        } catch (final Exception e) {
            Log.e(TAG_SCION, "Failed to write path policy file on reload: " + e.getMessage(), e);
        }
        return wgReloadPolicy(currentTunnelHandle, policyJson != null ? policyJson : "");
    }
    private static boolean isOnlyPolicyChange(final Config oldConfig, final Config newConfig) {
        if (oldConfig == newConfig)
            return false;
        final com.wireguard.config.Interface oldIface = oldConfig.getInterface();
        final com.wireguard.config.Interface newIface = newConfig.getInterface();
        if (!oldIface.getKeyPair().equals(newIface.getKeyPair())) return false;
        if (!oldIface.getAddresses().equals(newIface.getAddresses())) return false;
        if (!oldIface.getDnsServers().equals(newIface.getDnsServers())) return false;
        if (!oldIface.getDnsSearchDomains().equals(newIface.getDnsSearchDomains())) return false;
        if (oldIface.getListenPort().orElse(0) != newIface.getListenPort().orElse(0)) return false;
        if (oldIface.getMtu().orElse(0) != newIface.getMtu().orElse(0)) return false;
        if (!oldIface.getExcludedApplications().equals(newIface.getExcludedApplications())) return false;
        if (!oldIface.getIncludedApplications().equals(newIface.getIncludedApplications())) return false;
        if (oldIface.getTunnelMode() != newIface.getTunnelMode()) return false;
        if (!oldIface.getBootstrapUrl().equals(newIface.getBootstrapUrl())) return false;
        if (!oldConfig.getPeers().equals(newConfig.getPeers())) return false;
        return !oldIface.getPathPolicy().equals(newIface.getPathPolicy());
    }
    private String initScionWithBootstrapRetry(
            final int tunnelHandle,
            final String configDir,
            final String interfaceName,
            final String bootstrapUrl,
            final String localIPv4,
            final String localIPv6,
            final String bootstrapTrustJson
    ) {
        if (tunnelHandle == -1)
            return "no tunnel running";

        Log.d(TAG_SCION, "SCION native init configuration:");
        Log.d(TAG_SCION, "  level=" + SCION_LOG_LEVEL);
        Log.d(TAG_SCION, "  components=" + SCION_LOG_COMPONENTS);
        Log.d(TAG_SCION, "  fullTopology=" + SCION_LOG_FULL_TOPOLOGY);
        Log.d(TAG_SCION, "  packetBytes=" + SCION_LOG_PACKET_BYTES);
        Log.d(TAG_SCION, "  pathBytes=" + SCION_LOG_PATH_BYTES);
        Log.d(TAG_SCION, "  internalStructs=" + SCION_LOG_INTERNAL_STRUCTS);

        return wgInitScionWithBootstrapRetry(
                tunnelHandle,
                configDir,
                interfaceName,
                bootstrapUrl,
                localIPv4,
                localIPv6,
                SCION_LOG_LEVEL,
                SCION_LOG_COMPONENTS,
                SCION_LOG_FULL_TOPOLOGY,
                SCION_LOG_PACKET_BYTES,
                SCION_LOG_PATH_BYTES,
                SCION_LOG_INTERNAL_STRUCTS,
                bootstrapTrustJson
        );
    }

    /**
     * Method to get the names of running tunnels.
     *
     * @return A set of string values denoting names of running tunnels.
     */
    @Override
    public Set<String> getRunningTunnelNames() {
        if (currentTunnel != null) {
            final Set<String> runningTunnels = new ArraySet<>();
            runningTunnels.add(currentTunnel.getName());
            return runningTunnels;
        }
        return Collections.emptySet();
    }

    /**
     * Get the associated {@link State} for a given {@link Tunnel}.
     *
     * @param tunnel The tunnel to examine the state of.
     * @return {@link State} associated with the given tunnel.
     */
    @Override
    public State getState(final Tunnel tunnel) {
        return currentTunnel == tunnel ? State.UP : State.DOWN;
    }

    /**
     * Get the associated {@link Statistics} for a given {@link Tunnel}.
     *
     * @param tunnel The tunnel to retrieve statistics for.
     * @return {@link Statistics} associated with the given tunnel.
     */
    @Override
    public Statistics getStatistics(final Tunnel tunnel) {
        final Statistics stats = new Statistics();
        if (tunnel != currentTunnel || currentTunnelHandle == -1)
            return stats;
        final String config = wgGetConfig(currentTunnelHandle);
        if (config == null)
            return stats;
        Key key = null;
        long rx = 0;
        long tx = 0;
        long latestHandshakeMSec = 0;
        for (final String line : config.split("\\n")) {
            if (line.startsWith("public_key=")) {
                if (key != null)
                    stats.add(key, rx, tx, latestHandshakeMSec);
                rx = 0;
                tx = 0;
                latestHandshakeMSec = 0;
                try {
                    key = Key.fromHex(line.substring(11));
                } catch (final KeyFormatException ignored) {
                    key = null;
                }
            } else if (line.startsWith("rx_bytes=")) {
                if (key == null)
                    continue;
                try {
                    rx = Long.parseLong(line.substring(9));
                } catch (final NumberFormatException ignored) {
                    rx = 0;
                }
            } else if (line.startsWith("tx_bytes=")) {
                if (key == null)
                    continue;
                try {
                    tx = Long.parseLong(line.substring(9));
                } catch (final NumberFormatException ignored) {
                    tx = 0;
                }
            } else if (line.startsWith("last_handshake_time_sec=")) {
                if (key == null)
                    continue;
                try {
                    latestHandshakeMSec += Long.parseLong(line.substring(24)) * 1000;
                } catch (final NumberFormatException ignored) {
                    latestHandshakeMSec = 0;
                }
            } else if (line.startsWith("last_handshake_time_nsec=")) {
                if (key == null)
                    continue;
                try {
                    latestHandshakeMSec += Long.parseLong(line.substring(25)) / 1000000;
                } catch (final NumberFormatException ignored) {
                    latestHandshakeMSec = 0;
                }
            }
        }
        if (key != null)
            stats.add(key, rx, tx, latestHandshakeMSec);
        return stats;
    }

    /**
     * Get the version of the underlying wireguard-go library.
     *
     * @return {@link String} value of the version of the wireguard-go library.
     */
    @Override
    public String getVersion() {
        return wgVersion();
    }

    /**
     * Determines if the service is running in always-on VPN mode.
     * @return {@link boolean} whether the service is running in always-on VPN mode.
     */
    @Override
    public boolean isAlwaysOn() throws ExecutionException, InterruptedException, TimeoutException {
        return vpnService.get(0, TimeUnit.NANOSECONDS).isAlwaysOn();
    }

    /**
     * Determines if the service is running in always-on VPN lockdown mode.
     * @return {@link boolean} whether the service is running in always-on VPN lockdown mode.
     */
    @Override
    public boolean isLockdownEnabled() throws ExecutionException, InterruptedException, TimeoutException {
        return vpnService.get(0, TimeUnit.NANOSECONDS).isLockdownEnabled();
    }

    /**
     * Change the state of a given {@link Tunnel}, optionally applying a given {@link Config}.
     *
     * @param tunnel The tunnel to control the state of.
     * @param state  The new state for this tunnel. Must be {@code UP}, {@code DOWN}, or
     *               {@code TOGGLE}.
     * @param config The configuration for this tunnel, may be null if state is {@code DOWN}.
     * @return {@link State} of the tunnel after state changes are applied.
     * @throws Exception Exception raised while changing tunnel state.
     */
    @Override
    public State setState(final Tunnel tunnel, State state, @Nullable final Config config) throws Exception {
        final State originalState = getState(tunnel);

        if (state == State.TOGGLE)
            state = originalState == State.UP ? State.DOWN : State.UP;
        if (state == originalState && tunnel == currentTunnel && config == currentConfig)
            return originalState;
        if (state == State.UP && tunnel == currentTunnel && currentTunnelHandle != -1 && currentConfig != null && config != null && isOnlyPolicyChange(currentConfig, config)) {
            Log.i(TAG_SCION, "Dynamic path policy reload requested on running tunnel");
            reloadPolicy(tunnel, config.getInterface().getPathPolicy());
            currentConfig = config;
            return State.UP;
        }
        if (state == State.UP) {
            final Config originalConfig = currentConfig;
            final Tunnel originalTunnel = currentTunnel;
            if (currentTunnel != null)
                setStateInternal(currentTunnel, null, State.DOWN);
            try {
                setStateInternal(tunnel, config, state);
            } catch (final Exception e) {
                if (originalTunnel != null)
                    setStateInternal(originalTunnel, originalConfig, State.UP);
                throw e;
            }
        } else if (state == State.DOWN && tunnel == currentTunnel) {
            setStateInternal(tunnel, null, State.DOWN);
        }
        return getState(tunnel);
    }

    private void setStateInternal(final Tunnel tunnel, @Nullable final Config config, final State state)
            throws Exception {
        Log.i(TAG, "Bringing tunnel " + tunnel.getName() + ' ' + state);

        if (state == State.UP) {
            if (config == null)
                throw new BackendException(Reason.TUNNEL_MISSING_CONFIG);

            if (VpnService.prepare(context) != null)
                throw new BackendException(Reason.VPN_NOT_AUTHORIZED);

            final VpnService service;
            if (!vpnService.isDone()) {
                Log.d(TAG, "Requesting to start VpnService");
                context.startService(new Intent(context, VpnService.class));
            }

            try {
                service = vpnService.get(2, TimeUnit.SECONDS);
            } catch (final TimeoutException e) {
                final Exception be = new BackendException(Reason.UNABLE_TO_START_VPN);
                be.initCause(e);
                throw be;
            }
            service.setOwner(this);

            if (currentTunnelHandle != -1) {
                Log.w(TAG, "Tunnel already up");
                return;
            }


            dnsRetry: for (int i = 0; i < DNS_RESOLUTION_RETRIES; ++i) {
                // Pre-resolve IPs so they're cached when building the userspace string
                for (final Peer peer : config.getPeers()) {
                    final InetEndpoint ep = peer.getEndpoint().orElse(null);
                    if (ep == null)
                        continue;
                    if (ep.getResolved().orElse(null) == null) {
                        if (i < DNS_RESOLUTION_RETRIES - 1) {
                            Log.w(TAG, "DNS host \"" + ep.getHost() + "\" failed to resolve; trying again");
                            Thread.sleep(1000);
                            continue dnsRetry;
                        } else
                            throw new BackendException(Reason.DNS_RESOLUTION_FAILURE, ep.getHost());
                    }
                }
                break;
            }

            // Build config
            final String goConfig = config.toWgUserspaceString();

            // Create the vpn tunnel with android API
            final VpnService.Builder builder = service.getBuilder();
            builder.setSession(tunnel.getName());

            for (final String excludedApplication : config.getInterface().getExcludedApplications())
                builder.addDisallowedApplication(excludedApplication);

            for (final String includedApplication : config.getInterface().getIncludedApplications())
                builder.addAllowedApplication(includedApplication);

            for (final InetNetwork addr : config.getInterface().getAddresses())
                builder.addAddress(addr.getAddress(), addr.getMask());

            for (final InetAddress addr : config.getInterface().getDnsServers())
                builder.addDnsServer(addr.getHostAddress());

            for (final String dnsSearchDomain : config.getInterface().getDnsSearchDomains())
                builder.addSearchDomain(dnsSearchDomain);

            boolean sawDefaultRoute = false;
            for (final Peer peer : config.getPeers()) {
                for (final InetNetwork addr : peer.getAllowedIps()) {
                    if (addr.getMask() == 0)
                        sawDefaultRoute = true;
                    builder.addRoute(addr.getAddress(), addr.getMask());
                }
            }

            // "Kill-switch" semantics
            if (!(sawDefaultRoute && config.getPeers().size() == 1)) {
                builder.allowFamily(OsConstants.AF_INET);
                builder.allowFamily(OsConstants.AF_INET6);
            }

            builder.setMtu(config.getInterface().getMtu().orElse(1280));

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                builder.setMetered(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                service.setUnderlyingNetworks(null);

            builder.setBlocking(true);
            try (final ParcelFileDescriptor tun = builder.establish()) {
                if (tun == null)
                    throw new BackendException(Reason.TUN_CREATION_ERROR);
                Log.d(TAG, "Go backend " + wgVersion() + " coreLogLevel=" + WIREGUARD_CORE_LOG_LEVEL);
                wgSetCoreLogLevel(parseCoreLogLevel(WIREGUARD_CORE_LOG_LEVEL));
                currentTunnelHandle = wgTurnOn(tunnel.getName(), tun.detachFd(), goConfig);
            }
            if (currentTunnelHandle < 0)
                throw new BackendException(Reason.GO_ACTIVATION_ERROR_CODE, currentTunnelHandle);

            currentTunnel = tunnel;
            currentConfig = config;

            service.protect(wgGetSocketV4(currentTunnelHandle));
            service.protect(wgGetSocketV6(currentTunnelHandle));

            startFlowOwnerTracking(currentTunnelHandle);

            // === SCION Init (Schritt 2) ===
            if (config.getInterface().isScionEnabled()) {
                final String bootstrapUrl = config.getInterface().getBootstrapUrl();
                if (bootstrapUrl != null && !bootstrapUrl.isEmpty()) {
                    final String configDir = getScionConfigDir();
                    final String pathPolicy = config.getInterface().getPathPolicy();
                    final File policyFile = new File(configDir, "policy.json");
                    try {
                        if (pathPolicy != null && !pathPolicy.trim().isEmpty()) {
                            java.nio.file.Files.write(policyFile.toPath(), pathPolicy.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            Log.i(TAG_SCION, "Wrote initial path policy to " + policyFile.getAbsolutePath());
                        } else if (policyFile.exists()) {
                            policyFile.delete();
                        }
                    } catch (final Exception e) {
                        Log.e(TAG_SCION, "Failed to write initial path policy file: " + e.getMessage(), e);
                    }

                    // Extract local addresses from the tunnel config for the Go backend.
                    // These bypass net.InterfaceByName which is unavailable on Android.
                    String localIPv4 = null;
                    String localIPv6 = null;
                    for (final InetNetwork addr : config.getInterface().getAddresses()) {
                        final java.net.InetAddress a = addr.getAddress();
                        if (a instanceof java.net.Inet4Address) {
                            localIPv4 = a.getHostAddress();
                        } else if (a instanceof java.net.Inet6Address) {
                            localIPv6 = a.getHostAddress();
                        }
                    }

                    Log.i(TAG_SCION, "SCION tunnel detected, starting backend bootstrap/init retry...");
                    Log.d(TAG_SCION, "ConfigDir: " + configDir);
                    Log.d(TAG_SCION, "BootstrapURL: " + bootstrapUrl);
                    Log.d(TAG_SCION, "LocalIPv4: " + localIPv4);
                    Log.d(TAG_SCION, "LocalIPv6: " + localIPv6);
                    Log.d(TAG_SCION, "LogLevel: " + SCION_LOG_LEVEL);
                    Log.d(TAG_SCION, "LogComponents: " + SCION_LOG_COMPONENTS);

                    // Bootstrap + Init in Go backend with retry.
                    final int scionTunnelHandle = currentTunnelHandle;
                    final String scionInterfaceName = tunnel.getName();
                    final String scionLocalIPv4 = localIPv4;
                    final String scionLocalIPv6 = localIPv6;

                    final Object attempt = new Object();
                    bootstrapAttempt = attempt;
                    final BootstrapTrust store = isMockMode ? new BootstrapTrust(
                            context.getSharedPreferences("scion_bootstrap_mock_trust", Context.MODE_PRIVATE)) : bootstrapTrust;
                    runBootstrap(attempt, bootstrapUrl, store, trustJson -> initScionWithBootstrapRetry(
                            scionTunnelHandle, configDir, scionInterfaceName, bootstrapUrl,
                            scionLocalIPv4, scionLocalIPv6, trustJson));
                } else {
                    Log.w(TAG_SCION, "TunnelMode=SCION but BootstrapURL is empty");
                }
            } else {
                Log.d(TAG, "TunnelMode=IP, skipping SCION init");
            }
        } else {
            if (currentTunnelHandle == -1) {
                Log.w(TAG, "Tunnel already down");
                return;
            }
            int handleToClose = currentTunnelHandle;
            cancelBootstrap();
            currentTunnel = null;
            currentTunnelHandle = -1;
            currentConfig = null;
            // Stop app attribution while the backend device still exists.
            if (flowOwnerTracker != null)
                flowOwnerTracker.stop();
            wgTurnOff(handleToClose);
            try {
                vpnService.get(0, TimeUnit.NANOSECONDS).stopSelf();
            } catch (final TimeoutException ignored) { }
        }

        tunnel.onStateChange(state);
    }

    public static final class BootstrapFailure {
        public final String address;
        public final String error;
        @Nullable public final String exception;
        private final Object attempt;
        private final Runnable retry;

        private BootstrapFailure(final Object attempt, final String address, final String error,
                                 @Nullable final String exception, final Runnable retry) {
            this.attempt = attempt;
            this.address = address;
            this.error = error;
            this.exception = exception;
            this.retry = retry;
        }
    }

    // The listener and dialog state are accessed on the main thread.
    public void setBootstrapListener(final Runnable listener) {
        bootstrapListener = listener;
        listener.run();
    }

    @Nullable
    public BootstrapFailure getBootstrapFailure() {
        return bootstrapFailure != null && bootstrapFailure.attempt == bootstrapAttempt
                ? bootstrapFailure : null;
    }

    public void resolveBootstrapFailure(final BootstrapFailure failure, final boolean allow) {
        if (getBootstrapFailure() != failure)
            return;
        bootstrapFailure = null;
        if (allow && failure.exception != null)
            failure.retry.run();
    }

    private void runBootstrap(final Object attempt, final String address, final BootstrapTrust store,
                              final java.util.function.Function<String, String> init) {
        CompletableFuture.runAsync(() -> {
            if (bootstrapAttempt != attempt)
                return;
            final Set<String> exceptions = store.exceptions(address);
            final String result = init.apply(store.toJson(exceptions));
            if ("ok".equals(result)) {
                Log.i(TAG_SCION, "SCION bootstrap/init completed successfully");
                return;
            }
            Log.e(TAG_SCION, "SCION bootstrap/init failed: " + result);
            final String exception = BootstrapTrust.requiredException(result, exceptions);
            publishBootstrapFailure(new BootstrapFailure(attempt, address, result, exception, () ->
                    CompletableFuture.runAsync(() -> {
                        if (bootstrapAttempt != attempt || exception == null)
                            return;
                        if (store.allow(address, exception)) {
                            runBootstrap(attempt, address, store, init);
                        } else {
                            publishBootstrapFailure(new BootstrapFailure(attempt, address, result, null, () -> { }));
                        }
                    })));
        }).exceptionally(error -> {
            Log.e(TAG_SCION, "SCION bootstrap/init error", error);
            publishBootstrapFailure(new BootstrapFailure(attempt, address, error.toString(), null, () -> { }));
            return null;
        });
    }

    private void publishBootstrapFailure(final BootstrapFailure failure) {
        mainHandler.post(() -> {
            if (bootstrapAttempt != failure.attempt)
                return;
            bootstrapFailure = failure;
            if (bootstrapListener != null)
                bootstrapListener.run();
        });
    }

    private void cancelBootstrap() {
        bootstrapAttempt = null;
        mainHandler.post(() -> {
            if (getBootstrapFailure() == null)
                bootstrapFailure = null;
            if (bootstrapListener != null)
                bootstrapListener.run();
        });
    }

    /**
     * Maps a core log level string to the integer constant expected by wgSetCoreLogLevel.
     * 0=verbose, 1=error, 2=silent.
     */
    private static int parseCoreLogLevel(final String level) {
        if ("error".equals(level)) return 1;
        if ("silent".equals(level)) return 2;
        return 0; // verbose (default)
    }

    /**
     * Test the JNI Bridge for SCION by sending a path down and expecting a mutated path back
     *
     * @param inputPath A seed path to send to Go safely over JNI
     * @return {@link String} mutated path returned by go, showcasing bridge integrity.
     */
    @Nullable
    public String scionTestBridge(final String inputPath) {
        return wgScionTestBridge(inputPath);
    }

    /**
     * Callback for {@link GoBackend} that is invoked when {@link VpnService} is started by the
     * system's Always-On VPN mode.
     */
    public interface AlwaysOnCallback {
        void alwaysOnTriggered();
    }

    /**
     * {@link android.net.VpnService} implementation for {@link GoBackend}
     */
    public static class VpnService extends android.net.VpnService {
        @Nullable private GoBackend owner;

        public Builder getBuilder() {
            return new Builder();
        }

        @Override
        public void onCreate() {
            vpnService.complete(this);
            super.onCreate();
        }

        @Override
        public void onDestroy() {
            if (owner != null) {
                final Tunnel tunnel = owner.currentTunnel;
                if (tunnel != null) {
                    if (owner.flowOwnerTracker != null)
                        owner.flowOwnerTracker.stop();
                    owner.cancelBootstrap();
                    if (owner.currentTunnelHandle != -1)
                        wgTurnOff(owner.currentTunnelHandle);
                    owner.currentTunnel = null;
                    owner.currentTunnelHandle = -1;
                    owner.currentConfig = null;
                    tunnel.onStateChange(State.DOWN);
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                vpnService = vpnService.newIncompleteFuture();
            else
                vpnService = new CompletableFuture<>();
            super.onDestroy();
        }

        @Override
        public int onStartCommand(@Nullable final Intent intent, final int flags, final int startId) {
            vpnService.complete(this);
            if (intent == null || intent.getComponent() == null || !intent.getComponent().getPackageName().equals(getPackageName())) {
                Log.d(TAG, "Service started by Always-on VPN feature");
                if (alwaysOnCallback != null)
                    alwaysOnCallback.alwaysOnTriggered();
            }
            return super.onStartCommand(intent, flags, startId);
        }

        public void setOwner(final GoBackend owner) {
            this.owner = owner;
        }
    }
}
