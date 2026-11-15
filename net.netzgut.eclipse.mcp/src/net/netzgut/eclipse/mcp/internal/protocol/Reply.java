package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/// A complete JSON-RPC response and the HTTP status the Streamable HTTP transport answers it with.
///
/// The body must not be changed after construction.
@NullMarked
public record Reply(int httpStatus, //
                    JsonObject body) {

    public static final int OK = 200;
    public static final int BAD_REQUEST = 400;
    public static final int NOT_FOUND = 404;

    /// A result response with status 200.
    static Reply result(JsonPrimitive id, JsonObject result) {
        JsonObject body = envelope(id);
        body.add("result", result);
        return new Reply(OK, body);
    }

    /// An error response. Without an `id`, the `id` member is left out, as for a request that could
    /// not be read.
    public static Reply error(@Nullable JsonPrimitive id,
                              ErrorCode code,
                              String message,
                              @Nullable JsonElement data,
                              int httpStatus) {
        JsonObject error = new JsonObject();
        error.addProperty("code", code.code());
        error.addProperty("message", message);
        if (data != null) {
            error.add("data", data);
        }

        JsonObject body = envelope(id);
        body.add("error", error);

        return new Reply(httpStatus, body);
    }

    private static JsonObject envelope(@Nullable JsonPrimitive id) {
        JsonObject body = new JsonObject();
        body.addProperty("jsonrpc", Protocol.JSONRPC_VERSION);
        if (id != null) {
            body.add("id", id);
        }

        return body;
    }
}
