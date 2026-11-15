package net.netzgut.eclipse.mcp.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

@NullMarked
class MessageParserTest {

    private static final String VALID_META = """
        "_meta": {
          "io.modelcontextprotocol/protocolVersion": "2026-07-28",
          "io.modelcontextprotocol/clientCapabilities": {}
        }
        """;

    @Nested
    class Envelope {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # case                    | body                                                | code
            not JSON                  | `not json`                                          | -32700
            content after the object  | `{"jsonrpc":"2.0","id":1,"method":"x"} {}`          | -32700
            single quotes             | `{'jsonrpc':'2.0','id':1,'method':'x'}`             | -32700
            batch                     | `[{"jsonrpc":"2.0","id":1,"method":"x"}]`           | -32600
            wrong jsonrpc version     | `{"jsonrpc":"1.0","id":1,"method":"x"}`             | -32600
            missing method            | `{"jsonrpc":"2.0","id":1}`                          | -32600
            params as array           | `{"jsonrpc":"2.0","id":1,"method":"x","params":[]}`	| -32600
            null id                   | `{"jsonrpc":"2.0","id":null,"method":"x"}`          | -32600
            fractional id             | `{"jsonrpc":"2.0","id":1.5,"method":"x"}`           | -32600
            object id                 | `{"jsonrpc":"2.0","id":{},"method":"x"}`            | -32600
            huge exponent id          | `{"jsonrpc":"2.0","id":1e2147483648,"method":"x"}`  | -32600
            """)
        void shouldRejectMalformedMessagesWith400(String name, String body, int code) {
            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            assertEquals(Reply.BAD_REQUEST, reply.httpStatus());
            assertEquals(code, errorCode(reply));
        }

        @Test
        void shouldIgnoreAProgressTokenItCannotRead() {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{
                 "io.modelcontextprotocol/protocolVersion":"2026-07-28",
                 "io.modelcontextprotocol/clientCapabilities":{},
                 "progressToken":1e2147483648}}}
                """;

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            assertInstanceOf(Incoming.Request.class, incoming);
        }

        @Test
        void shouldKeepAReadableIdInTheError() {
            // ACT
            Incoming incoming = MessageParser.parse("""
                {"jsonrpc":"1.0","id":"abc","method":"x"}
                """);

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            assertEquals("abc", reply.body().get("id").getAsString());
        }

        @Test
        void shouldOmitTheIdWhenItCannotBeRead() {
            // ACT
            Incoming incoming = MessageParser.parse("not json");

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            assertFalse(reply.body().has("id"));
        }

        @Test
        void shouldTreatAMessageWithoutIdAsNotification() {
            // ACT
            Incoming incoming = MessageParser.parse("""
                {"jsonrpc":"2.0","method":"notifications/cancelled"}
                """);

            // ASSERT
            Incoming.Notification notification = assertInstanceOf(Incoming.Notification.class, incoming);
            assertEquals("notifications/cancelled", notification.method());
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # id
            `"abc"`
            `42`
            `-7`
            `3.0`
            """)
        void shouldAcceptStringAndIntegerIds(String id) {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":%s,"method":"tools/list","params":{%s}}
                """.formatted(id, VALID_META);

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            assertInstanceOf(Incoming.Request.class, incoming);
        }
    }

    @Nested
    class Meta {

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock = """
                # case                       | params
                no params                    | `null`
                no _meta                     | `{}`
                _meta not an object          | `{"_meta":"x"}`
                no protocol version          | `{"_meta":{"io.modelcontextprotocol/clientCapabilities":{}}}`
                no client capabilities       | `{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}`
                capabilities not an object   | `{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":[]}}`
                """)
        void shouldRejectMissingRequiredFieldsAsInvalidParamsWith400(String name, String params) {
            // ARRANGE
            String paramsMember = "";
            if (params.equals("null") == false) {
                paramsMember = ",\"params\":" + params;
            }
            String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"%s}".formatted(paramsMember);

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            assertEquals(Reply.BAD_REQUEST, reply.httpStatus());
            assertEquals(ErrorCode.INVALID_PARAMS.code(), errorCode(reply));
        }

        @Test
        void shouldRejectAnUnsupportedVersionAndListTheSupportedOnes() {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{
                  "io.modelcontextprotocol/protocolVersion":"2025-11-25",
                  "io.modelcontextprotocol/clientCapabilities":{}}}}
                """;

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            assertEquals(Reply.BAD_REQUEST, reply.httpStatus());
            assertEquals(JsonParser.parseString("""
                {"code":-32022,"message":"Unsupported protocol version. This server supports 2026-07-28",
                 "data":{"supported":["2026-07-28"],"requested":"2025-11-25"}}
                """), reply.body().get("error"));
        }

        @Test
        void shouldAnswerInitializeWithTheSupportedVersions() {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":0,"method":"initialize","params":{
                  "protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"old","version":"1"}}}
                """;

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            Reply reply = assertInstanceOf(Incoming.Rejected.class, incoming).reply();
            JsonObject data = reply.body().getAsJsonObject("error").getAsJsonObject("data");
            assertEquals(JsonParser.parseString("""
                {"supported":["2026-07-28"],"requested":"2025-11-25"}
                """), data);
        }

        @Test
        void shouldReadClientInfoAndProgressToken() {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{
                  "io.modelcontextprotocol/protocolVersion":"2026-07-28",
                  "io.modelcontextprotocol/clientCapabilities":{},
                  "io.modelcontextprotocol/clientInfo":{"name":"claude-code","version":"2.1.316"},
                  "progressToken":"p-1"}}}
                """;

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            RequestMeta meta = assertInstanceOf(Incoming.Request.class, incoming).request().meta();
            assertEquals(new Implementation("claude-code", "2.1.316"), meta.clientInfo());
            assertEquals(new JsonPrimitive("p-1"), meta.progressToken());
        }

        @Test
        void shouldDropMalformedClientInfo() {
            // ARRANGE
            String body = """
                {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{
                  "io.modelcontextprotocol/protocolVersion":"2026-07-28",
                  "io.modelcontextprotocol/clientCapabilities":{},
                  "io.modelcontextprotocol/clientInfo":{"name":42}}}}
                """;

            // ACT
            Incoming incoming = MessageParser.parse(body);

            // ASSERT
            RequestMeta meta = assertInstanceOf(Incoming.Request.class, incoming).request().meta();
            assertNull(meta.clientInfo());
        }
    }

    @Nested
    class Name {

        @ParameterizedTest
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # params                                | name
            `{"name":"get_problems"}`               | get_problems
            `{"uri":"eclipse://editor/active"}`		| eclipse://editor/active
            `{"name":"a","uri":"b"}`                | a
            """)
        void shouldMirrorNameOrUri(String params, String expected) {
            // ARRANGE
            McpRequest request = TestRequests.request("tools/call", params);

            // ACT
            String name = request.name();

            // ASSERT
            assertEquals(expected, name);
        }

        @Test
        void shouldBeAbsentWithoutNameOrUri() {
            // ARRANGE
            McpRequest request = TestRequests.request("tools/list", "{}");

            // ACT
            String name = request.name();

            // ASSERT
            assertNull(name);
        }
    }

    private static int errorCode(Reply reply) {
        return reply.body().getAsJsonObject("error").get("code").getAsInt();
    }
}
