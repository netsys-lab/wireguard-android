package com.wireguard.android.backend;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class BootstrapTrust {
    public static final String HTTP = "http_not_allowed";
    private static final Pattern CERTIFICATE = Pattern.compile(
            "untrusted_certificate sha256=([0-9a-fA-F]{64})(?![0-9a-fA-F])");
    private final SharedPreferences preferences;

    public BootstrapTrust(final Context context) {
        this(context.getSharedPreferences("scion_bootstrap_trust", Context.MODE_PRIVATE));
    }

    BootstrapTrust(final SharedPreferences preferences) {
        this.preferences = preferences;
    }

    @Nullable
    public static String exceptionFromError(final String error) {
        if (error.startsWith("bootstrap_failed: "))
            return null;
        final var match = CERTIFICATE.matcher(error);
        if (match.find())
            return match.group(1).toLowerCase(Locale.ROOT);
        return error.contains(HTTP) ? HTTP : null;
    }

    @Nullable
    static String requiredException(final String error, final Set<String> approved) {
        final String exception = exceptionFromError(error);
        return exception == null || approved.contains(exception) ? null : exception;
    }

    public Set<String> exceptions(final String address) {
        return new HashSet<>(preferences.getStringSet(address.trim(), Collections.emptySet()));
    }

    public List<String> addresses() {
        final var addresses = new ArrayList<>(preferences.getAll().keySet());
        Collections.sort(addresses);
        return addresses;
    }

    public boolean allowHttp(final String address) {
        return allow(address, HTTP);
    }

    boolean allow(final String address, final String exception) {
        synchronized (preferences) {
            final Set<String> exceptions = exceptions(address);
            return !exceptions.add(exception)
                    || preferences.edit().putStringSet(address.trim(), exceptions).commit();
        }
    }

    public void revoke(final String address, final String exception) {
        synchronized (preferences) {
            final Set<String> exceptions = exceptions(address);
            exceptions.remove(exception);
            final var editor = preferences.edit();
            if (exceptions.isEmpty())
                editor.remove(address.trim());
            else
                editor.putStringSet(address.trim(), exceptions);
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
