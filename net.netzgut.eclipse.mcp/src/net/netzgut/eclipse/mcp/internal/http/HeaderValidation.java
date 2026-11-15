package net.netzgut.eclipse.mcp.internal.http;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.McpRequest;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;

/// Checks that the MCP request headers mirror the request body.
///
/// `MCP-Protocol-Version` and `Mcp-Method` are required on every request. `Mcp-Name` is required for
/// the methods that name a tool, resource or prompt. A value may be Base64-encoded
/// as `=?base64?...?=`.
@NullMarked
public final class HeaderValidation {

    static final String PROTOCOL_VERSION = "MCP-Protocol-Version";
    static final String METHOD           = "Mcp-Method";
    static final String NAME             = "Mcp-Name";

    private static final Set<String> NAMED_METHODS = Set.of("tools/call", "resources/read", "prompts/get");
    private static final String      BASE64_PREFIX = "=?base64?";
    private static final String      BASE64_SUFFIX = "?=";

    /// What does not match, or absent when the headers mirror the body.
    public static @Nullable String mismatch(McpRequest request, //
                                            HeaderLookup headers) {
        String version = headers.get(PROTOCOL_VERSION);
        if (Objects.equals(version, request.meta().protocolVersion()) == false) {
            return "%s header '%s' does not match the body's '%s'".formatted(PROTOCOL_VERSION,
                                                                             version,
                                                                             request.meta().protocolVersion());
        }

        String method = headers.get(METHOD);
        if (Objects.equals(method, request.method()) == false) {
            return "%s header '%s' does not match the body's '%s'".formatted(METHOD, method, request.method());
        }

        String nameHeader = headers.get(NAME);
        String name = request.name();
        boolean nameRequired = NAMED_METHODS.contains(request.method()) && name != null;
        if (nameHeader == null) {
            if (nameRequired) {
                return NAME + " header is missing";
            }

            return null;
        }

        String decoded = decode(nameHeader);
        if (decoded == null) {
            return NAME + " header is malformed";
        }

        if (decoded.equals(name) == false) {
            return "%s header '%s' does not match the body's '%s'".formatted(NAME, decoded, name);
        }

        return null;
    }

    /// What does not match for a notification, or absent when the headers fit.
    ///
    /// A notification has no `_meta` to compare with, so `MCP-Protocol-Version` must name a
    /// supported version.
    public static @Nullable String mismatch(String notificationMethod, //
                                            HeaderLookup headers) {
        String version = headers.get(PROTOCOL_VERSION);
        if (version == null || Protocol.SUPPORTED_VERSIONS.contains(version) == false) {
            return "%s header '%s' is not a supported version".formatted(PROTOCOL_VERSION, version);
        }

        String method = headers.get(METHOD);
        if (Objects.equals(method, notificationMethod) == false) {
            return "%s header '%s' does not match the body's '%s'".formatted(METHOD, method, notificationMethod);
        }

        return null;
    }

    /// The header value with a Base64 sentinel decoded. Absent when it contains invalid characters
    /// or bad Base64.
    static @Nullable String decode(String value) {
        if (isVisibleAscii(value) == false) {
            return null;
        }

        if (value.startsWith(BASE64_PREFIX) == false
            || value.endsWith(BASE64_SUFFIX) == false
            || value.length() < BASE64_PREFIX.length() + BASE64_SUFFIX.length()) {
            return value;
        }

        String encoded = value.substring(BASE64_PREFIX.length(), value.length() - BASE64_SUFFIX.length());
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            return new String(bytes, StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException _) {
            return null;
        }
    }

    /// Visible ASCII, space and tab: what an HTTP field value may contain.
    private static boolean isVisibleAscii(String value) {
        return value.chars().allMatch(c -> c == '\t' || (c >= 0x20 && c <= 0x7E));
    }

    private HeaderValidation() {
        // Static functions only
    }
}
