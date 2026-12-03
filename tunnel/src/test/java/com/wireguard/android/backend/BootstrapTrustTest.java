package com.wireguard.android.backend;

import android.content.SharedPreferences;
import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class BootstrapTrustTest {
    private static final String OLD = "a".repeat(64);
    private static final String NEW = "b".repeat(64);

    @Test
    public void detectsWrappedTrustErrors() {
        assertEquals(BootstrapTrust.HTTP, BootstrapTrust.exceptionFromError("bootstrap: http_not_allowed"));
        assertEquals(OLD, BootstrapTrust.exceptionFromError("bootstrap: untrusted_certificate sha256=" +
                "A".repeat(64) + ": x509"));
        assertNull(BootstrapTrust.exceptionFromError("untrusted_certificate sha256=abcd"));
        assertNull(BootstrapTrust.exceptionFromError("invalid bootstrap baseURL: missing host"));
        assertNull(BootstrapTrust.exceptionFromError("bootstrap_failed: http 500: http_not_allowed"));
    }

    @Test
    public void storesAndRevokesExceptionsByAddress() throws Exception {
        final SharedPreferences preferences = inMemoryPreferences();
        final BootstrapTrust store = new BootstrapTrust(preferences);
        assertTrue(store.allow("http://server", BootstrapTrust.HTTP));
        assertTrue(store.allow("https://server", OLD));
        final BootstrapTrust restored = new BootstrapTrust(preferences);
        assertTrue(new JSONObject(restored.toJson(restored.exceptions("http://server"))).getBoolean("allowHttp"));
        final JSONObject tls = new JSONObject(restored.toJson(restored.exceptions("https://server")));
        assertFalse(tls.getBoolean("allowHttp"));
        assertFalse(tls.getBoolean("allowInsecureTls"));
        assertEquals(OLD, tls.getJSONArray("trustedCertSha256").getString(0));
        assertEquals("", restored.toJson(restored.exceptions("https://other")));
        restored.revoke("https://server", OLD);
        assertTrue(store.exceptions("https://server").isEmpty());
    }

    @Test
    public void changedFingerprintNeedsItsOwnApproval() {
        final BootstrapTrust store = new BootstrapTrust(inMemoryPreferences());
        final String address = "https://server";
        assertTrue(store.allow(address, OLD));
        final String error = "untrusted_certificate sha256=" + NEW + ": x509";
        assertEquals(NEW, BootstrapTrust.requiredException(error, store.exceptions(address)));
        assertTrue(store.allow(address, NEW));
        assertEquals(Set.of(OLD, NEW), store.exceptions(address));
        assertNull(BootstrapTrust.requiredException(error, store.exceptions(address)));
    }

    private static SharedPreferences inMemoryPreferences() {
        final Map<String, Object> values = new HashMap<>();
        final ClassLoader loader = BootstrapTrustTest.class.getClassLoader();
        return (SharedPreferences) Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAll" -> new HashMap<>(values);
                    case "getStringSet" -> values.getOrDefault(args[0], args[1]);
                    case "edit" -> Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.Editor.class},
                            (editor, operation, parameters) -> switch (operation.getName()) {
                                case "putStringSet" -> {
                                    values.put((String) parameters[0], parameters[1]);
                                    yield editor;
                                }
                                case "remove" -> {
                                    values.remove(parameters[0]);
                                    yield editor;
                                }
                                case "commit" -> true;
                                case "apply" -> null;
                                default -> throw new UnsupportedOperationException(operation.getName());
                            });
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
