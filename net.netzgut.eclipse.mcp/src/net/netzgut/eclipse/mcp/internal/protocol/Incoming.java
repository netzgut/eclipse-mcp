package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;

/// What a request body turned out to be.
@NullMarked
public sealed interface Incoming {

    /// A valid request, ready for [McpServer#handle].
    record Request(McpRequest request) implements Incoming {
    }

    /// A notification. It gets no JSON-RPC response; the transport answers it with 202.
    record Notification(String method) implements Incoming {
    }

    /// A body that cannot be processed. The reply says why.
    record Rejected(Reply reply) implements Incoming {
    }
}
