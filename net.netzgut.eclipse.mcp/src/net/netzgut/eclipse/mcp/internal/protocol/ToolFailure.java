package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;

/// A tool execution error the model can act on, such as an unknown project or an argument out of
/// range.
///
/// [McpServer] turns it into a result with `isError: true` and the message as text. Any other
/// exception from a tool becomes a JSON-RPC internal error.
@NullMarked
public class ToolFailure extends Exception {

    private static final long serialVersionUID = 1L;

    public ToolFailure(String message) {
        super(message);
    }
}
