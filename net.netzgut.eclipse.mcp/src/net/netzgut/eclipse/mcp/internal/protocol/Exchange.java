package net.netzgut.eclipse.mcp.internal.protocol;

import java.time.Duration;
import java.time.Instant;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// One answered request, as [McpServer.Observer] sees it.
///
/// @param started when the server began to answer
/// @param tool the called tool, absent for every method other than `tools/call`
/// @param arguments the tool's arguments, absent for every method other than `tools/call`
/// @param summary the first line of the tool result or the error message; empty for a successful
///            list or read
@NullMarked
public record Exchange(Instant started,
                       RequestMeta meta,
                       String method,
                       @Nullable String tool,
                       @Nullable JsonObject arguments,
                       Duration duration,
                       Outcome outcome,
                       String summary) {

    /// How a request ended.
    public enum Outcome {
        /// The method succeeded.
        OK,

        /// A tool ran and reported an error the model can act on.
        TOOL_ERROR,

        /// The request was answered with a JSON-RPC error.
        ERROR
    }
}
