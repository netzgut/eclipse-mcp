package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/// A JSON-RPC request with a valid envelope and valid `_meta`.
///
/// @param id the request id, a string or an integer
/// @param method the JSON-RPC method
/// @param params the parameters, empty when the request had none
/// @param meta the per-request protocol fields
@NullMarked
public record McpRequest(JsonPrimitive id, //
                         String method,
                         JsonObject params,
                         RequestMeta meta) {

    /// The value the `Mcp-Name` header mirrors: `params.name`, or else `params.uri`. Absent when
    /// neither is a string.
    public @Nullable String name() {
        String name = stringParam("name");
        if (name != null) {
            return name;
        }
        return stringParam("uri");
    }

    private @Nullable String stringParam(String key) {
        JsonElement value = this.params.get(key);
        if (value instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }

        return null;
    }
}
