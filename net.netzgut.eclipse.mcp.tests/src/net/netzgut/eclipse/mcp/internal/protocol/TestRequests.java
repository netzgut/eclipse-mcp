package net.netzgut.eclipse.mcp.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/// Builds request bodies with valid `_meta` for the protocol tests.
@NullMarked
final class TestRequests {

    /// A request body with id 1 whose params are `params` plus valid `_meta`.
    static String body(String method, String params) {
        JsonObject paramsObject = JsonParser.parseString(params).getAsJsonObject();
        paramsObject.add("_meta", JsonParser.parseString("""
            {
              "io.modelcontextprotocol/protocolVersion": "2026-07-28",
              "io.modelcontextprotocol/clientInfo": { "name": "test-client", "version": "1.0" },
              "io.modelcontextprotocol/clientCapabilities": {}
            }
            """));

        JsonObject body = new JsonObject();
        body.addProperty("jsonrpc", "2.0");
        body.addProperty("id", 1);
        body.addProperty("method", method);
        body.add("params", paramsObject);

        return body.toString();
    }

    /// A parsed request with valid `_meta`.
    static McpRequest request(String method, String params) {
        Incoming incoming = MessageParser.parse(body(method, params));
        return assertInstanceOf(Incoming.Request.class, incoming).request();
    }

    private TestRequests() {
        // Static helpers only
    }
}
