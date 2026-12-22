package com.wireguard.android.backend;

import androidx.annotation.Nullable;

import com.wireguard.util.NonNullForAll;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Why SCION did not start, as reported by the Go backend. Decide by {@link #code} only;
 * {@link #detail} is free text for the user. The code is empty if the backend gave none, and later
 * backends may add codes the app does not know.
 */
@NonNullForAll
public final class BootstrapError {
    public static final String INVALID_ADDRESS = "invalid_address";
    public static final String DNS_NOT_FOUND = "dns_not_found";
    public static final String UNREACHABLE = "unreachable";
    public static final String HTTP_AVAILABLE = "http_available";
    public static final String HTTP_NOT_ALLOWED = "http_not_allowed";
    public static final String REDIRECT_NOT_ALLOWED = "redirect_not_allowed";
    public static final String UNTRUSTED_CERTIFICATE = "untrusted_certificate";
    public static final String TLS_FAILED = "tls_failed";
    public static final String SERVER_ERROR = "server_error";
    public static final String INVALID_RESPONSE = "invalid_response";
    public static final String SCION_INIT_FAILED = "scion_init_failed";

    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    public final String code;
    public final String address;
    public final String detail;
    @Nullable public final String fingerprintSha256;
    @Nullable public final String certReason;
    @Nullable public final String redirectTarget;
    public final int httpStatus;

    public BootstrapError(final String code, final String address, final String detail,
                          @Nullable final String fingerprintSha256, @Nullable final String certReason,
                          @Nullable final String redirectTarget, final int httpStatus) {
        this.code = code;
        this.address = address;
        this.detail = detail;
        this.fingerprintSha256 = fingerprintSha256 != null && SHA256.matcher(fingerprintSha256).matches()
                ? fingerprintSha256.toLowerCase(Locale.ROOT) : null;
        this.certReason = certReason;
        this.redirectTarget = redirectTarget;
        this.httpStatus = httpStatus;
    }

    static BootstrapError withoutCode(final String address, final String detail) {
        return new BootstrapError("", address, detail, null, null, null, 0);
    }

    /** Never fails: a result that is not the expected JSON becomes an error without a code. */
    static BootstrapError parse(final String result, final String configuredAddress) {
        final JSONObject json;
        try {
            json = new JSONObject(result);
        } catch (final JSONException e) {
            return withoutCode(configuredAddress, result);
        }
        final String code = string(json, "code");
        final String address = string(json, "address");
        final String detail = string(json, "detail");
        return new BootstrapError(
                code == null ? "" : code,
                address == null ? configuredAddress : address,
                detail == null ? result : detail,
                string(json, "fingerprintSha256"),
                string(json, "certReason"),
                string(json, "redirectTarget"),
                json.optInt("httpStatus"));
    }

    @Nullable
    private static String string(final JSONObject json, final String name) {
        return json.opt(name) instanceof final String value && !value.isEmpty() ? value : null;
    }

    /** The exception the user could grant to get past this error, or null if there is none. */
    @Nullable
    String requiredException(final Set<String> approved) {
        final String exception = switch (code) {
            case HTTP_AVAILABLE, HTTP_NOT_ALLOWED -> BootstrapTrust.HTTP;
            case UNTRUSTED_CERTIFICATE -> fingerprintSha256;
            default -> null;
        };
        return exception == null || approved.contains(exception) ? null : exception;
    }
}
