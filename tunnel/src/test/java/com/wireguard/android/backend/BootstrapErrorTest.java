package com.wireguard.android.backend;

import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.*;

public class BootstrapErrorTest {
    private static final String ADDRESS = "http://H:1/";
    private static final String OLD = "a".repeat(64);
    private static final String NEW = "b".repeat(64);

    private static BootstrapError parse(final String json) {
        return BootstrapError.parse(json, ADDRESS);
    }

    @Test
    public void readsAllFields() {
        final BootstrapError error = parse("{\"code\":\"untrusted_certificate\",\"address\":\"http://h:1\"," +
                "\"detail\":\"x509\",\"fingerprintSha256\":\"" + "A".repeat(64) + "\",\"certReason\":\"expired\"," +
                "\"redirectTarget\":\"https://other\",\"httpStatus\":503,\"future\":{}}");
        assertEquals(BootstrapError.UNTRUSTED_CERTIFICATE, error.code);
        assertEquals("http://h:1", error.address);
        assertEquals("x509", error.detail);
        assertEquals(OLD, error.fingerprintSha256);
        assertEquals("expired", error.certReason);
        assertEquals("https://other", error.redirectTarget);
        assertEquals(503, error.httpStatus);
    }

    @Test
    public void brokenResultsBecomeErrorsWithoutCode() {
        for (final String result : new String[]{"", "device_not_found", "{\"code\":", "[]", "{}",
                "{\"code\":null,\"address\":7,\"detail\":[]}",
                // The old text format must not be recognized any more.
                "http_not_allowed", "untrusted_certificate sha256=" + OLD + ": x509"}) {
            final BootstrapError error = parse(result);
            assertEquals(result, "", error.code);
            assertEquals(result, ADDRESS, error.address);
            assertEquals(result, error.detail);
            assertNull(result, error.requiredException(Set.of()));
        }
    }

    @Test
    public void onlyTrustErrorsAskForAnException() {
        for (final String code : new String[]{BootstrapError.HTTP_AVAILABLE, BootstrapError.HTTP_NOT_ALLOWED}) {
            final BootstrapError error = parse("{\"code\":\"" + code + "\"}");
            assertEquals(BootstrapTrust.HTTP, error.requiredException(Set.of(OLD)));
            assertNull(error.requiredException(Set.of(BootstrapTrust.HTTP)));
        }
        for (final String code : new String[]{"invalid_address", "dns_not_found", "unreachable",
                "redirect_not_allowed", "tls_failed", "server_error", "invalid_response", "scion_init_failed",
                "code_of_a_later_backend"})
            assertNull(code, parse("{\"code\":\"" + code + "\",\"detail\":\"http_not_allowed\"}")
                    .requiredException(Set.of()));
    }

    @Test
    public void changedFingerprintNeedsItsOwnApproval() {
        final BootstrapError error = parse("{\"code\":\"untrusted_certificate\",\"fingerprintSha256\":\"" + NEW + "\"}");
        // An HTTP exception does not help against a rejected certificate.
        assertEquals(NEW, error.requiredException(Set.of(OLD, BootstrapTrust.HTTP)));
        assertNull(error.requiredException(Set.of(OLD, NEW)));
        assertNull(parse("{\"code\":\"untrusted_certificate\",\"fingerprintSha256\":\"abcd\"}")
                .requiredException(Set.of()));
    }
}
