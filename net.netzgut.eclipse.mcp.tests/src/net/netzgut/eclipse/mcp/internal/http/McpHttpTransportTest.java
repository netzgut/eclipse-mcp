package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// The transport on a real socket: the security checks, the response forms and cancellation.
@NullMarked
class McpHttpTransportTest {

    private static final String   TOKEN            = "test-token";
    private static final Duration KEEP_ALIVE       = Duration.ofMillis(100);
    private static final String   STREAMING_ACCEPT = "application/json, text/event-stream";

    private final CountDownLatch  cancelSeen        = new CountDownLatch(1);
    private final CountDownLatch  waiting           = new CountDownLatch(1);
    private final AtomicLong      cancelSeenAtNanos = new AtomicLong();
    private final List<Throwable> errors            = new ArrayList<>();

    private @Nullable McpHttpTransport transport;
    private int                        port;

    @BeforeEach
    void start() throws IOException {
        McpServer server = new McpServer(new Implementation("test", "1"),
                                         null,
                                         () -> List.of(new ProgressTool(), new WaitingTool(), new RemoteTool()),
                                         ResourceCatalog.NONE);
        TransportConfig config = new TransportConfig(InetAddress.getLoopbackAddress(),
                                                     0,
                                                     TOKEN,
                                                     TransportConfig.LOCAL_HOSTS,
                                                     Set.of(),
                                                     KEEP_ALIVE);
        McpHttpTransport started = McpHttpTransport.start(config, server, this.errors::add);
        this.transport = started;
        this.port = started.port();
    }

    @AfterEach
    void stop() {
        McpHttpTransport started = this.transport;
        if (started != null) {
            started.close();
        }
        assertEquals(List.of(), this.errors);
    }

    @Nested
    class Security {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # case                 | header          | value                      | status
            no token               | Authorization   | NONE                       | 401
            wrong token            | Authorization   | Bearer wrong               | 401
            rebinding Host         | Host            | evil.example               | 403
            foreign Origin         | Origin          | https://evil.example       | 403
            """)
        void shouldRefuse(String name, String header, @Nullable String value, int status) throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header(header, value);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(status, response.status());
        }

        @Test
        void shouldAskForABearerTokenOn401() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Authorization", null);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals("Bearer", response.header("WWW-Authenticate"));
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            GET
            DELETE
            """)
        void shouldAnswerOtherMethodsWith405(String method) throws IOException {
            // ARRANGE
            RawHttp request = RawHttp.request(method) //
                                     .header("Host", "127.0.0.1") //
                                     .header("Authorization", "Bearer " + TOKEN);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(405, response.status());
        }

        @Test
        void shouldRefuseABodyOver4Megabytes() throws IOException {
            // ARRANGE
            String padding = "x".repeat(McpHttpTransport.MAX_BODY_BYTES);
            RawHttp request = validRequest("tools/list", null, "{\"pad\":\"" + padding + "\"}");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(413, response.status());
        }

        @Test
        void shouldRefuseAClientThatCannotReadAnEventStream() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Accept", "application/json");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(406, response.status());
        }

        @Test
        void shouldAcceptTheNewTokenAfterReconfigure() throws IOException {
            // ARRANGE
            transport().reconfigure("new-token", Set.of());

            // ACT
            RawHttp.Response old = validRequest("tools/list", null, "{}").send(McpHttpTransportTest.this.port);
            RawHttp.Response fresh = validRequest("tools/list", null, "{}").header("Authorization", "Bearer new-token")
                                                                           .send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(401, old.status());
            assertEquals(200, fresh.status());
        }

        @Test
        void shouldRefuseHeadersThatDoNotMirrorTheBody() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Mcp-Method", "tools/call");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(400, response.status());
            assertEquals(-32020, errorCode(response));
        }
    }

    @Nested
    class Responses {

        @Test
        void shouldAnswerWithJson() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(200, response.status());
            assertEquals("application/json", response.header("Content-Type"));
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            assertEquals(3, body.getAsJsonObject("result").getAsJsonArray("tools").size());
        }

        @Test
        void shouldAnswerALegacyInitializeWithTheSupportedVersion() throws IOException {
            // ARRANGE
            RawHttp request = RawHttp.request("POST") //
                                     .header("Host", "localhost") //
                                     .header("Authorization", "Bearer " + TOKEN) //
                                     .header("Content-Type", "application/json") //
                                     .header("Accept", STREAMING_ACCEPT) //
                                     .body("""
                                         {"jsonrpc":"2.0","id":0,"method":"initialize",
                                          "params":{"protocolVersion":"2025-11-25","capabilities":{}}}
                                         """);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(400, response.status());
            assertEquals(-32022, errorCode(response));
        }

        @Test
        void shouldAcceptANotificationWith202() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Mcp-Method", "notifications/x");
            request.body("""
                {"jsonrpc":"2.0","method":"notifications/x"}
                """);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(202, response.status());
        }

        @Test
        void shouldRefuseANotificationWhoseHeadersDoNotMirrorIt() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}");
            request.body("""
                {"jsonrpc":"2.0","method":"notifications/x"}
                """);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(400, response.status());
        }

        @Test
        void shouldIgnoreASessionIdAndMintNone() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Mcp-Session-Id", "abc");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(200, response.status());
            assertNull(response.header("Mcp-Session-Id"));
        }

        @Test
        void shouldStreamProgressBeforeTheResult() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/call", "progress", "{\"name\":\"progress\"}");
            request.header("Accept", STREAMING_ACCEPT);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals("text/event-stream", response.header("Content-Type"));
            List<String> methodsOrResult = new ArrayList<>();
            for (String event : response.body().split("\n\n")) {
                if (event.startsWith("data: ")) {
                    JsonObject message = JsonParser.parseString(event.substring(6)).getAsJsonObject();
                    if (message.has("method")) {
                        methodsOrResult.add(message.get("method").getAsString());
                    }
                    else {
                        methodsOrResult.add("result");
                    }
                }
            }
            assertEquals("result", methodsOrResult.getLast());
            assertTrue(methodsOrResult.size() >= 2, methodsOrResult.toString());
            assertTrue(methodsOrResult.subList(0, methodsOrResult.size() - 1).stream()
                                      .allMatch("notifications/progress"::equals),
                       methodsOrResult.toString());
        }

        @Test
        void shouldTellTheToolWhereTheRequestCameFrom() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/call", "remote", "{\"name\":\"remote\"}");
            request.header("Accept", STREAMING_ACCEPT);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            String loopback = InetAddress.getLoopbackAddress().getHostAddress();
            assertTrue(response.body().contains("\"text\":\"" + loopback + "\""), response.body());
        }
    }

    @Nested
    class Cors {

        private static final String ORIGIN = "http://localhost:6274";

        @BeforeEach
        void allowTheOrigin() {
            transport().reconfigure(TOKEN, Set.of(ORIGIN));
        }

        @Test
        void shouldAnswerThePreflightOfAnAllowedOrigin() throws IOException {
            // ARRANGE
            RawHttp request = RawHttp.request("OPTIONS") //
                                     .header("Host", "localhost") //
                                     .header("Origin", ORIGIN) //
                                     .header("Access-Control-Request-Method", "POST");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(204, response.status());
            assertEquals(ORIGIN, response.header("Access-Control-Allow-Origin"));
        }

        @Test
        void shouldRefuseThePreflightOfAForeignOrigin() throws IOException {
            // ARRANGE
            RawHttp request = RawHttp.request("OPTIONS") //
                                     .header("Host", "localhost") //
                                     .header("Origin", "https://evil.example");

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(403, response.status());
            assertNull(response.header("Access-Control-Allow-Origin"));
        }

        @Test
        void shouldNameTheOriginOnTheResponse() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").header("Origin", ORIGIN);

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(200, response.status());
            assertEquals(ORIGIN, response.header("Access-Control-Allow-Origin"));
        }
    }

    @Nested
    class Body {

        @Test
        void shouldReadUtf8() {
            // ACT & ASSERT
            assertEquals("Grüße", McpHttpTransport.decodeUtf8("Grüße".getBytes(StandardCharsets.UTF_8)));
        }

        @Test
        void shouldRefuseBytesThatAreNotUtf8() {
            // ACT & ASSERT
            assertNull(McpHttpTransport.decodeUtf8(new byte[] { '"', (byte) 0xC3, '"' }));
        }
    }

    @Nested
    class ChunkedBodies {

        @Test
        void shouldReadAChunkedBody() throws IOException {
            // ARRANGE
            RawHttp request = validRequest("tools/list", null, "{}").chunked();

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(200, response.status(), response.body());
            assertTrue(response.body().contains("\"tools\""), response.body());
        }

        @Test
        void shouldRefuseAChunkedBodyOver4Megabytes() throws IOException {
            // ARRANGE
            String padding = "x".repeat(McpHttpTransport.MAX_BODY_BYTES);
            RawHttp request = validRequest("tools/list", null, "{\"pad\":\"" + padding + "\"}").chunked();

            // ACT
            RawHttp.Response response = request.send(McpHttpTransportTest.this.port);

            // ASSERT
            assertEquals(413, response.status());
        }
    }

    @Nested
    class Stop {

        @Test
        void shouldStopPromptlyDuringACall() throws InterruptedException {
            // ARRANGE
            RawHttp request = validRequest("tools/call", "wait", "{\"name\":\"wait\"}");
            Thread client = new Thread(() -> {
                try {
                    request.send(McpHttpTransportTest.this.port);
                }
                catch (IOException e) {
                    // A closed connection is an expected end of the call
                }
            });
            client.start();
            assertTrue(McpHttpTransportTest.this.waiting.await(5, TimeUnit.SECONDS));

            // ACT
            long start = System.nanoTime();
            transport().close();
            McpHttpTransportTest.this.transport = null;
            client.join(5000);

            // ASSERT
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertFalse(client.isAlive(), "The client still waits for an answer");
            assertTrue(millis < 5000, "Stopping took " + millis + " ms");
        }
    }

    @Nested
    class Cancellation {

        @Test
        void shouldCancelTheCallWhenTheClientDisconnects() throws IOException, InterruptedException {
            // ARRANGE
            RawHttp request = validRequest("tools/call", "wait", "{\"name\":\"wait\"}");
            request.header("Accept", STREAMING_ACCEPT);

            // ACT
            int status = request.sendAndDisconnect(McpHttpTransportTest.this.port);
            long disconnectedAt = System.nanoTime();
            boolean seen = McpHttpTransportTest.this.cancelSeen.await(5, TimeUnit.SECONDS);

            // ASSERT
            assertEquals(200, status);
            assertTrue(seen, "The tool never saw the cancellation");
            long millis =
                TimeUnit.NANOSECONDS.toMillis(McpHttpTransportTest.this.cancelSeenAtNanos.get() - disconnectedAt);
            System.out.println("Cancellation detected after "
                               + millis
                               + " ms with keep-alive every "
                               + KEEP_ALIVE.toMillis()
                               + " ms");
        }
    }

    private McpHttpTransport transport() {
        McpHttpTransport current = this.transport;
        if (current == null) {
            throw new IllegalStateException("No transport");
        }
        return current;
    }

    /// A request that passes every check. `name` goes into `Mcp-Name` when present.
    private static RawHttp validRequest(String method, @Nullable String name, String params) {
        JsonObject paramsObject = JsonParser.parseString(params).getAsJsonObject();
        paramsObject.add("_meta", JsonParser.parseString("""
            {"io.modelcontextprotocol/protocolVersion":"2026-07-28",
             "io.modelcontextprotocol/clientCapabilities":{},
             "progressToken":"p"}
            """));
        JsonObject body = new JsonObject();
        body.addProperty("jsonrpc", "2.0");
        body.addProperty("id", 1);
        body.addProperty("method", method);
        body.add("params", paramsObject);

        return RawHttp.request("POST") //
                      .header("Host", "127.0.0.1") //
                      .header("Authorization", "Bearer " + TOKEN) //
                      .header("Content-Type", "application/json") //
                      .header("Accept", STREAMING_ACCEPT) //
                      .header("MCP-Protocol-Version", "2026-07-28") //
                      .header("Mcp-Method", method) //
                      .header("Mcp-Name", name) //
                      .body(body.toString());
    }

    private static int errorCode(RawHttp.Response response) {
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        return body.getAsJsonObject("error").get("code").getAsInt();
    }

    private static JsonObject emptySchema() {
        return JsonParser.parseString("{\"type\":\"object\"}").getAsJsonObject();
    }

    /// Reports two progress steps, then returns.
    private static final class ProgressTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("progress", null, "Reports progress.", emptySchema(), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            context.progress(1, 2.0, "half");
            context.progress(2, 2.0, "done");
            return ToolResult.of("done", null);
        }
    }

    /// Answers with the address the request came from.
    private static final class RemoteTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("remote", null, "Names the caller's address.", emptySchema(), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            return ToolResult.of(String.valueOf(context.remoteAddress()), null);
        }
    }

    /// Waits until the call is cancelled, at most ten seconds, and records when it noticed.
    private final class WaitingTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("wait", null, "Waits for cancellation.", emptySchema(), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            McpHttpTransportTest.this.waiting.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                if (context.isCancelled()) {
                    McpHttpTransportTest.this.cancelSeenAtNanos.set(System.nanoTime());
                    McpHttpTransportTest.this.cancelSeen.countDown();
                    return ToolResult.error("cancelled");
                }
                try {
                    Thread.sleep(10);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return ToolResult.error("interrupted");
                }
            }
            return ToolResult.of("never cancelled", null);
        }
    }
}
