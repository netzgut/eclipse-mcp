package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;

/// JSON-RPC error codes this server sends, from JSON-RPC 2.0 and the MCP reserved range.
@NullMarked
public enum ErrorCode {

    PARSE_ERROR(-32_700),
    INVALID_REQUEST(-32_600),
    METHOD_NOT_FOUND(-32_601),
    INVALID_PARAMS(-32_602),
    INTERNAL_ERROR(-32_603),
    HEADER_MISMATCH(-32_020),
    UNSUPPORTED_PROTOCOL_VERSION(-32_022);

    private final int code;

    ErrorCode(int code) {
        this.code = code;
    }

    /// The numeric code sent in the `error.code` field.
    public int code() {
        return this.code;
    }
}
