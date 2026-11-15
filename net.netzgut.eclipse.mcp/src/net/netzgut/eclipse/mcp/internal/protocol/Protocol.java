package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.List;

import org.jspecify.annotations.NullMarked;

/// Constants of the MCP protocol revision this server speaks.
@NullMarked
public final class Protocol {

    /// The only protocol revision this server supports.
    public static final String VERSION = "2026-07-28";

    /// The versions announced by `server/discover` and in version errors.
    public static final List<String> SUPPORTED_VERSIONS = List.of(VERSION);

    static final String JSONRPC_VERSION = "2.0";

    static final String META                     = "_meta";
    static final String META_PROTOCOL_VERSION    = "io.modelcontextprotocol/protocolVersion";
    static final String META_CLIENT_INFO         = "io.modelcontextprotocol/clientInfo";
    static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
    static final String META_SERVER_INFO         = "io.modelcontextprotocol/serverInfo";
    static final String META_PROGRESS_TOKEN      = "progressToken";

    private Protocol() {
        // Constants only
    }
}
