package com.wireguard.android.backend;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Exceptions the user granted, stored per normalized bootstrap address. */
public final class BootstrapTrust {
    /** Stored value of the HTTP exception; every other stored value is a certificate fingerprint. */
    public static final String HTTP = "http_not_allowed";
    // scheme, authority, path, query and fragment
    private static final Pattern URL = Pattern.compile("(?i)(https?)://([^/?#]+)([^?#]*)(.*)");
    private final SharedPreferences preferences;

    public BootstrapTrust(final Context context) {
        this(context.getSharedPreferences("scion_bootstrap_trust", Context.MODE_PRIVATE));
    }

    BootstrapTrust(final SharedPreferences preferences) {
        this.preferences = preferences;
        migrate();
    }

    /**
     * Spells equal addresses equally, by the same rules as the address the backend reports: "https://"
     * if there is no scheme, lower case host, no "/" at the end, no password. An address that is not
     * usable is only trimmed.
     */
    static String normalize(final String address) {
        final String trimmed = address.trim();
        final var url = URL.matcher(trimmed.contains("://") ? trimmed : "https://" + trimmed);
        if (!url.matches())
            return trimmed;
        final String authority = url.group(2);
        final int hostStart = authority.lastIndexOf('@') + 1;
        return url.group(1).toLowerCase(Locale.ROOT) + "://"
                + authority.substring(0, hostStart).replaceFirst(":.*@", ":xxxxx@")
                + authority.substring(hostStart).toLowerCase(Locale.ROOT)
                + url.group(3).replaceFirst("/+$", "") + url.group(4);
    }

    /** Earlier versions stored exceptions under the address as it was typed. */
    private void migrate() {
        synchronized (preferences) {
            final Map<String, Set<String>> moved = new HashMap<>();
            final var editor = preferences.edit();
            for (final String stored : addresses()) {
                final String address = normalize(stored);
                if (address.equals(stored))
                    continue;
                moved.computeIfAbsent(address, this::read).addAll(read(stored));
                editor.remove(stored);
            }
            if (moved.isEmpty())
                return;
            moved.forEach(editor::putStringSet);
            editor.apply();
        }
    }

    private Set<String> read(final String key) {
        return new HashSet<>(preferences.getStringSet(key, Collections.emptySet()));
    }

    public Set<String> exceptions(final String address) {
        return read(normalize(address));
    }

    public List<String> addresses() {
        final var addresses = new ArrayList<>(preferences.getAll().keySet());
        Collections.sort(addresses);
        return addresses;
    }

    boolean allow(final String address, final String exception) {
        synchronized (preferences) {
            final Set<String> exceptions = exceptions(address);
            return !exceptions.add(exception)
                    || preferences.edit().putStringSet(normalize(address), exceptions).commit();
        }
    }

    public void revoke(final String address, final String exception) {
        synchronized (preferences) {
            final Set<String> exceptions = exceptions(address);
            exceptions.remove(exception);
            final var editor = preferences.edit();
            if (exceptions.isEmpty())
                editor.remove(normalize(address));
            else
                editor.putStringSet(normalize(address), exceptions);
            editor.apply();
        }
    }

    String toJson(final Set<String> exceptions) {
        if (exceptions.isEmpty())
            return "";
        final var fingerprints = new JSONArray();
        for (final String exception : exceptions)
            if (!HTTP.equals(exception))
                fingerprints.put(exception);
        try {
            return new JSONObject().put("allowHttp", exceptions.contains(HTTP))
                    .put("allowInsecureTls", false)
                    .put("trustedCertSha256", fingerprints).toString();
        } catch (final JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
