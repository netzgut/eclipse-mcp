package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

/// A tool the server offers.
@NullMarked
public interface Tool {

    /// The definition listed by `tools/list`.
    ToolDefinition definition();

    /// Runs the tool.
    ///
    /// @param arguments the arguments object, empty when the client sent none; not yet validated
    /// @param context progress reporting and cancellation for this call
    /// @throws ToolFailure for an error the model can act on
    ToolResult call(JsonObject arguments, //
                    CallContext context) throws ToolFailure;
}
