package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.Incoming;
import net.netzgut.eclipse.mcp.internal.protocol.McpRequest;
import net.netzgut.eclipse.mcp.internal.protocol.MessageParser;

@NullMarked
class HeaderValidationTest {

    @Nested
    class Mismatch {

        @Test
        void shouldAcceptMatchingHeaders() {
            // ARRANGE
            McpRequest request = request("tools/call", "get_problems");
            Map<String, String> headers = headers("tools/call", "get_problems");

            // ACT
            String mismatch = HeaderValidation.mismatch(request, headers::get);

            // ASSERT
            assertNull(mismatch);
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            nullValues = "NONE",
            textBlock = """
                # case                    | header                 | value              | message
                no protocol version       | MCP-Protocol-Version   | NONE               | MCP-Protocol-Version header 'null' does not match
                other protocol version    | MCP-Protocol-Version   | 2025-11-25         | MCP-Protocol-Version header '2025-11-25' does not match
                no method                 | Mcp-Method             | NONE               | Mcp-Method header 'null' does not match
                other method              | Mcp-Method             | tools/list         | Mcp-Method header 'tools/list' does not match
                no name                   | Mcp-Name               | NONE               | Mcp-Name header is missing
                other name                | Mcp-Name               | build              | Mcp-Name header 'build' does not match
                bad base64                | Mcp-Name               | =?base64?***?=     | Mcp-Name header is malformed
                control character         | Mcp-Name               | get\u0001problems  | Mcp-Name header is malformed
                """)
        void shouldReportAMismatch(String name, String header, @Nullable String value, String message) {
            // ARRANGE
            McpRequest request = request("tools/call", "get_problems");
            Map<String, String> headers = headers("tools/call", "get_problems");
            headers.remove(header);
            if (value != null) {
                headers.put(header, value.replace("\\u0001", "\u0001"));
            }

            // ACT
            String mismatch = HeaderValidation.mismatch(request, headers::get);

            // ASSERT
            assertNotNull(mismatch);
            assertTrue(mismatch.startsWith(message), mismatch);
        }

        @Test
        void shouldAcceptABase64EncodedName() {
            // ARRANGE
            McpRequest request = request("resources/read", " padded ");
            Map<String, String> headers = headers("resources/read", null);
            String encoded = Base64.getEncoder().encodeToString(" padded ".getBytes(StandardCharsets.UTF_8));
            headers.put("Mcp-Name", "=?base64?" + encoded + "?=");

            // ACT
            String mismatch = HeaderValidation.mismatch(request, headers::get);

            // ASSERT
            assertNull(mismatch);
        }

        @Test
        void shouldNotRequireANameForAListMethod() {
            // ARRANGE
            McpRequest request = request("tools/list", null);
            Map<String, String> headers = headers("tools/list", null);

            // ACT
            String mismatch = HeaderValidation.mismatch(request, headers::get);

            // ASSERT
            assertNull(mismatch);
        }
    }

    @Nested
    class Notifications {

        @Test
        void shouldAcceptMatchingHeaders() {
            // ARRANGE
            Map<String, String> headers = headers("notifications/cancelled", null);

            // ACT
            String mismatch = HeaderValidation.mismatch("notifications/cancelled", headers::get);

            // ASSERT
            assertNull(mismatch);
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # case                    | header                 | value
            no protocol version       | MCP-Protocol-Version   | NONE
            unsupported version       | MCP-Protocol-Version   | 2025-11-25
            no method                 | Mcp-Method             | NONE
            other method              | Mcp-Method             | notifications/progress
            """)
        void shouldReportAMismatch(String name, String header, @Nullable String value) {
            // ARRANGE
            Map<String, String> headers = headers("notifications/cancelled", null);
            headers.remove(header);
            if (value != null) {
                headers.put(header, value);
            }

            // ACT
            String mismatch = HeaderValidation.mismatch("notifications/cancelled", headers::get);

            // ASSERT
            assertNotNull(mismatch);
        }
    }

    @Nested
    class Decode {

        @ParameterizedTest
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # header value                          | decoded
            plain                                   | plain
            =?base64?SGVsbG8sIOS4lueVjA==?=         | Hello, 世界
            =?base64??=                             | ''
            =?base64?not base64!?=                  | NONE
            """)
        void shouldDecodeTheSentinelForm(String value, @Nullable String expected) {
            // ACT
            String decoded = HeaderValidation.decode(value);

            // ASSERT
            assertEquals(expected, decoded);
        }
    }

    /// A request for `method` whose name parameter is `name`, or without one.
    private static McpRequest request(String method, @Nullable String name) {
        JsonObject meta = new JsonObject();
        meta.addProperty("io.modelcontextprotocol/protocolVersion", "2026-07-28");
        meta.add("io.modelcontextprotocol/clientCapabilities", new JsonObject());

        JsonObject params = new JsonObject();
        params.add("_meta", meta);
        if (name != null) {
            String key = "name";
            if (method.equals("resources/read")) {
                key = "uri";
            }
            params.addProperty(key, name);
        }

        JsonObject body = new JsonObject();
        body.addProperty("jsonrpc", "2.0");
        body.addProperty("id", 1);
        body.addProperty("method", method);
        body.add("params", params);

        Incoming incoming = MessageParser.parse(body.toString());
        return assertInstanceOf(Incoming.Request.class, incoming).request();
    }

    private static Map<String, String> headers(String method, @Nullable String name) {
        Map<String, String> headers = new HashMap<>();
        headers.put("MCP-Protocol-Version", "2026-07-28");
        headers.put("Mcp-Method", method);
        if (name != null) {
            headers.put("Mcp-Name", name);
        }
        return headers;
    }
}
