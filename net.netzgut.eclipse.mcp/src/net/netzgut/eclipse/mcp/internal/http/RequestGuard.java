package net.netzgut.eclipse.mcp.internal.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Decides whether an HTTP request may reach the MCP endpoint, before its body is read.
///
/// The checks run in this order: `Host` (DNS rebinding), `Origin` (web pages), method, bearer token,
/// content type, `Accept`. A browser's CORS preflight is checked by [#checkPreflight] instead: it
/// carries no token.
@NullMarked
public final class RequestGuard {

    /// Why a request was refused, and the HTTP status that says so.
    public record Refusal(int status, String message) {
    }

    static final int UNAUTHORIZED           = 401;
    static final int FORBIDDEN              = 403;
    static final int METHOD_NOT_ALLOWED     = 405;
    static final int NOT_ACCEPTABLE         = 406;
    static final int UNSUPPORTED_MEDIA_TYPE = 415;

    private static final String BEARER_SCHEME           = "Bearer ";
    private static final String JSON_MEDIA_TYPE         = "application/json";
    private static final String EVENT_STREAM_MEDIA_TYPE = "text/event-stream";
    private static final String UTF_8                   = "utf-8";

    /// The request headers a browser client sends, for `Access-Control-Allow-Headers`.
    private static final String ALLOWED_HEADERS = String.join(", ",
                                                              "Authorization",
                                                              "Content-Type",
                                                              "Accept",
                                                              "MCP-Protocol-Version",
                                                              "Mcp-Method",
                                                              "Mcp-Name",
                                                              "Last-Event-ID");

    /// How long a browser may cache a preflight answer, in seconds.
    private static final String PREFLIGHT_MAX_AGE = "600";

    private RequestGuard() {
        // Static functions only
    }

    /// The refusal for a request, or absent when the request may proceed.
    public static @Nullable Refusal check(String method, //
                                          HeaderLookup headers,
                                          TransportConfig config) {
        Refusal hostOrOrigin = checkHostAndOrigin(headers, config);
        if (hostOrOrigin != null) {
            return hostOrOrigin;
        }

        if ("POST".equals(method) == false) {
            return new Refusal(METHOD_NOT_ALLOWED, "Only POST is supported");
        }

        if (hasToken(headers.get("Authorization"), config.token()) == false) {
            return new Refusal(UNAUTHORIZED, "Missing or wrong bearer token");
        }

        if (isUtf8Json(headers.get("Content-Type")) == false) {
            return new Refusal(UNSUPPORTED_MEDIA_TYPE, "Content-Type must be application/json in UTF-8");
        }

        String accept = headers.get("Accept");
        if (accepts(accept, JSON_MEDIA_TYPE) == false || accepts(accept, EVENT_STREAM_MEDIA_TYPE) == false) {
            return new Refusal(NOT_ACCEPTABLE, "Accept must include application/json and text/event-stream");
        }
        return null;
    }

    /// Whether a request is a browser's CORS preflight: `OPTIONS` with an `Origin`.
    public static boolean isPreflight(String method, //
                                      HeaderLookup headers) {
        return "OPTIONS".equals(method) && headers.get("Origin") != null;
    }

    /// The refusal for a CORS preflight, or absent when its origin is allowed. A preflight carries
    /// no token.
    public static @Nullable Refusal checkPreflight(HeaderLookup headers, //
                                                   TransportConfig config) {
        return checkHostAndOrigin(headers, config);
    }

    /// The CORS response headers for an allowed origin, on a preflight answer and on
    /// every response.
    public static Map<String, String> corsHeaders(String origin) {
        Map<String, String> headers = LinkedHashMap.newLinkedHashMap(5);
        headers.put("Access-Control-Allow-Origin", origin);
        headers.put("Access-Control-Allow-Methods", "POST");
        headers.put("Access-Control-Allow-Headers", ALLOWED_HEADERS);
        headers.put("Access-Control-Max-Age", PREFLIGHT_MAX_AGE);
        headers.put("Vary", "Origin");
        return headers;
    }

    /// The host name of a `Host` header value, lower case and without port. Absent for a malformed
    /// value.
    ///
    /// `localhost:5189` gives `localhost`, `[::1]:5189` gives `::1`.
    static @Nullable String hostName(@Nullable String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return null;
        }

        String value = hostHeader.trim().toLowerCase(Locale.ROOT);

        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            if (end < 0) {
                return null;
            }

            return value.substring(1, end);
        }

        int colon = value.indexOf(':');
        if (colon < 0) {
            return value;
        }

        if (value.indexOf(':', colon + 1) >= 0) {
            return null;
        }

        return value.substring(0, colon);
    }

    /// Whether an `Accept` header accepts a media type, through the type itself, `type/*` or `*/*`.
    /// The most specific range decides, so `*/*, text/event-stream;q=0` refuses the stream.
    static boolean accepts(@Nullable String accept, //
                           String mediaType) {
        if (accept == null) {
            return false;
        }

        Map<String, Double> ranges = new HashMap<>();
        for (String part : accept.split(",")) {
            String[] pieces = part.split(";");
            String range = pieces[0].trim().toLowerCase(Locale.ROOT);
            double quality = 1;
            for (int idx = 1; idx < pieces.length; idx++) {
                String parameter = pieces[idx].trim().toLowerCase(Locale.ROOT);
                if (parameter.startsWith("q=")) {
                    quality = quality(parameter.substring(2));
                }
            }

            ranges.put(range, quality);
        }

        String type = mediaType.substring(0, mediaType.indexOf('/'));
        for (String candidate : new String[] { mediaType, type + "/*", "*/*" }) {
            Double quality = ranges.get(candidate);
            if (quality != null) {
                return quality > 0;
            }
        }

        return false;
    }

    private static double quality(String value) {
        try {
            return Double.parseDouble(value.trim());
        }
        catch (NumberFormatException _) {
            return 0;
        }
    }

    private static @Nullable Refusal checkHostAndOrigin(HeaderLookup headers, TransportConfig config) {
        String host = hostName(headers.get("Host"));
        if (host == null || config.allowedHosts().contains(TransportConfig.canonicalHost(host)) == false) {
            return new Refusal(FORBIDDEN, "Host not allowed");
        }

        String origin = headers.get("Origin");
        if (origin != null && config.allowedOrigins().contains(origin.toLowerCase(Locale.ROOT)) == false) {
            return new Refusal(FORBIDDEN, "Origin not allowed");
        }

        return null;
    }

    /// Compares in constant time for tokens of equal length, so the time taken does not reveal a
    /// prefix. The scheme is case-insensitive, as HTTP defines it.
    private static boolean hasToken(@Nullable String authorization, String token) {
        if (authorization == null
            || authorization.regionMatches(true, //
                                           0,
                                           BEARER_SCHEME,
                                           0,
                                           BEARER_SCHEME.length()) == false) {
            return false;
        }

        byte[] presented = authorization.substring(BEARER_SCHEME.length()) //
                                        .getBytes(StandardCharsets.UTF_8);
        byte[] expected = token.getBytes(StandardCharsets.UTF_8);

        return MessageDigest.isEqual(presented, expected);
    }

    /// `application/json` without a charset, or with UTF-8: the only encoding JSON allows
    /// between systems.
    private static boolean isUtf8Json(@Nullable String contentType) {
        if (contentType == null) {
            return false;
        }

        String[] pieces = contentType.split(";");
        if (JSON_MEDIA_TYPE.equals(pieces[0].trim().toLowerCase(Locale.ROOT)) == false) {
            return false;
        }

        for (int idx = 1; idx < pieces.length; idx++) {
            String parameter = pieces[idx].trim().toLowerCase(Locale.ROOT);
            if (parameter.startsWith("charset=")) {
                String charset = parameter.substring("charset=".length()) //
                                          .replace("\"", "") //
                                          .trim();
                if (charset.equals(UTF_8) == false && charset.equals("utf8") == false) {
                    return false;
                }
            }
        }

        return true;
    }
}
