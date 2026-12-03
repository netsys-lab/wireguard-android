package com.wireguard.android.util

import com.wireguard.android.R
import com.wireguard.android.model.flowProtocolName
import com.wireguard.android.model.formatFlowEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScionFeedbackTest {
    @Test
    fun recognizesBootstrapErrorsThroughContextPrefix() {
        assertEquals(R.string.scion_init_invalid_response,
            scionInitMessage("bootstrap_failed: response exceeds 65536 bytes"))
        assertEquals(R.string.scion_init_invalid_address,
            scionInitMessage("bootstrap_failed: invalid bootstrap baseURL: missing host"))
        assertEquals(R.string.scion_init_failed, scionInitMessage("device_not_found"))
    }

    @Test
    fun rendersControlProtocolIdsInsteadOfPorts() {
        assertEquals(listOf("ICMP", "TCP", "UDP", "ICMPv6", "SCMP", "255"),
            listOf(1, 6, 17, 58, 202, 255).map(::flowProtocolName))
        assertEquals("192.0.2.1 · ID 42", formatFlowEndpoint("192.0.2.1", 42, 1))
        assertEquals("2001:db8::1 · ID 19", formatFlowEndpoint("2001:db8::1", 19, 202))
        assertEquals("[2001:db8::1]:443", formatFlowEndpoint("2001:db8::1", 443, 6))
    }

    @Test
    fun onlyTerminalOverrideFailuresCloseTheSelection() {
        assertTrue(FlowOverrideError("tunnel_not_running").closesOverrideSelection())
        assertTrue(FlowOverrideError("flow_not_found").closesOverrideSelection())
        assertFalse(FlowOverrideError("unknown_fingerprint").closesOverrideSelection())
        assertFalse(FlowOverrideError("scion_state_unavailable").closesOverrideSelection())
    }
}
