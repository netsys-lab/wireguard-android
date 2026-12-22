package com.wireguard.android.util

import com.wireguard.android.R
import com.wireguard.android.backend.BootstrapError
import com.wireguard.android.model.flowProtocolName
import com.wireguard.android.model.formatFlowEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScionFeedbackTest {
    @Test
    fun everyBootstrapCodeHasItsMessage() {
        val messages = mapOf(
            "invalid_address" to R.string.scion_init_invalid_address,
            "dns_not_found" to R.string.scion_init_dns_not_found,
            "unreachable" to R.string.scion_init_unreachable,
            "http_available" to R.string.scion_init_http_not_allowed,
            "http_not_allowed" to R.string.scion_init_http_not_allowed,
            "redirect_not_allowed" to R.string.scion_init_redirect,
            "untrusted_certificate" to R.string.scion_init_untrusted_certificate,
            "tls_failed" to R.string.scion_init_tls_failed,
            "server_error" to R.string.scion_init_server_error,
            "invalid_response" to R.string.scion_init_invalid_response,
            "scion_init_failed" to R.string.scion_init_after_bootstrap,
            "code_of_a_later_backend" to R.string.scion_init_failed,
            "" to R.string.scion_init_failed,
        )
        messages.forEach { (code, message) ->
            assertEquals(code, message, scionInitMessage(bootstrapError(code, "https://other", 404)))
        }
    }

    @Test
    fun missingFieldsFallBackToTheGeneralMessage() {
        assertEquals(R.string.scion_init_failed, scionInitMessage(bootstrapError("redirect_not_allowed", null, 0)))
        assertEquals(R.string.scion_init_failed, scionInitMessage(bootstrapError("server_error", null, 0)))
    }

    @Test
    fun namesTheCertificateProblem() {
        assertEquals(R.string.bootstrap_certificate_unknown_authority, certificateReason("unknown_authority"))
        assertEquals(R.string.bootstrap_certificate_expired, certificateReason("expired"))
        assertEquals(R.string.bootstrap_certificate_name_mismatch, certificateReason("name_mismatch"))
        assertEquals(R.string.bootstrap_certificate_invalid, certificateReason("other"))
        assertEquals(R.string.bootstrap_certificate_invalid, certificateReason(null))
    }

    private fun bootstrapError(code: String, redirectTarget: String?, httpStatus: Int) =
        BootstrapError(code, "https://h", "detail", null, null, redirectTarget, httpStatus)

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
