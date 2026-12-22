package com.wireguard.android.backend;

import android.content.SharedPreferences;
import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class BootstrapTrustTest {
    private static final String OLD = "a".repeat(64);
    private static final String NEW = "b".repeat(64);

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
    public void keepsSeveralFingerprintsPerAddress() {
        final BootstrapTrust store = new BootstrapTrust(inMemoryPreferences());
        assertTrue(store.allow("https://server", OLD));
        assertTrue(store.allow("https://server", NEW));
        assertEquals(Set.of(OLD, NEW), store.exceptions("https://server"));
    }

    @Test
    public void normalizesAddresses() {
        final Map<String, String> addresses = Map.ofEntries(
                Map.entry("  HTTP://Boot.Example.org:8041/ ", "http://boot.example.org:8041"),
                Map.entry("Boot.example.org:8041", "https://boot.example.org:8041"),
                Map.entry("https://h/Path//", "https://h/Path"),
                Map.entry("https://h/?Q=1", "https://h?Q=1"),
                Map.entry("http://[FE80::1]:80/", "http://[fe80::1]:80"),
                Map.entry("https://User:Secret@H/", "https://User:xxxxx@h"),
                Map.entry("https://User:a@b@H", "https://User:xxxxx@h"),
                Map.entry(" ftp://H/ ", "ftp://H/"),
                Map.entry("https://", "https://"),
                Map.entry(" ", ""));
        addresses.forEach((raw, normalized) -> {
            assertEquals(normalized, BootstrapTrust.normalize(raw));
            assertEquals(normalized, BootstrapTrust.normalize(normalized));
        });
    }

    @Test
    public void spellingsOfOneAddressShareTheirExceptions() {
        final BootstrapTrust store = new BootstrapTrust(inMemoryPreferences());
        assertTrue(store.allow("http://h:1/", BootstrapTrust.HTTP));
        assertEquals(Set.of(BootstrapTrust.HTTP), store.exceptions("HTTP://H:1"));
        assertEquals(List.of("http://h:1"), store.addresses());
        // Neither another scheme nor another port is the same server.
        assertTrue(store.exceptions("https://h:1").isEmpty());
        assertTrue(store.exceptions("http://h:2").isEmpty());
        store.revoke("http://H:1//", BootstrapTrust.HTTP);
        assertTrue(store.addresses().isEmpty());
    }

    @Test
    public void movesExceptionsStoredUnderTheTypedAddress() {
        final SharedPreferences preferences = inMemoryPreferences();
        preferences.edit().putStringSet("H", Set.of(OLD)).putStringSet("https://h/", Set.of(NEW))
                .putStringSet("https://h", Set.of("c".repeat(64)))
                .putStringSet("http://other", Set.of(BootstrapTrust.HTTP)).apply();
        final BootstrapTrust store = new BootstrapTrust(preferences);
        assertEquals(List.of("http://other", "https://h"), store.addresses());
        assertEquals(Set.of(OLD, NEW, "c".repeat(64)), store.exceptions("h"));
        assertEquals(Set.of(BootstrapTrust.HTTP), store.exceptions("http://other"));
        assertEquals(List.of("http://other", "https://h"), new BootstrapTrust(preferences).addresses());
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
