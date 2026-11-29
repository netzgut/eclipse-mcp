package net.netzgut.eclipse.mcp.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

@NullMarked
class McpServerTest {

    private static final Implementation SERVER_INFO = new Implementation("eclipse-mcp", "0.1.0");

    private static final ResourceCatalog RESOURCES = new ResourceCatalog() {

        @Override
        public List<Resource> resources() {
            return List.of(new Resource("eclipse://editor/active",
                                        "active-editor",
                                        "The active editor",
                                        "application/json"));
        }

        @Override
        public List<Template> templates() {
            return List.of(new Template("eclipse://problems/{project}",
                                        "problems",
                                        "Problems of a project",
                                        "application/json"));
        }

        @Override
        public @Nullable Contents read(String uri) {
            if (uri.equals("eclipse://editor/active")) {
                return new Contents(uri, "application/json", "{\"path\":\"/workspace/a/A.java\"}");
            }
            return null;
        }
    };

    private final List<Exchange> exchanges = new ArrayList<>();
    private final McpServer      server    =
        new McpServer(SERVER_INFO,
                      "Use client paths.",
                      () -> List.of(new EchoTool(), new FailingTool(), new CrashingTool()),
                      RESOURCES,
                      this.exchanges::add);

    @Nested
    class EveryResult {

        @ParameterizedTest
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # method                   | params
            server/discover            | `{}`
            tools/list                 | `{}`
            tools/call                 | `{"name":"echo","arguments":{"text":"hi"}}`
            resources/list             | `{}`
            resources/templates/list   | `{}`
            resources/read             | `{"uri":"eclipse://editor/active"}`
            """)
        void shouldCarryResultTypeAndServerInfo(String method, String params) {
            // ACT
            JsonObject result = result(method, params);

            // ASSERT
            assertEquals("complete", result.get("resultType").getAsString());
            assertEquals(JsonParser.parseString("""
                {"name":"eclipse-mcp","version":"0.1.0"}
                """), result.getAsJsonObject("_meta").get("io.modelcontextprotocol/serverInfo"));
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # method                   | params                                | ttlMs
            server/discover            | `{}`                                  | 60000
            tools/list                 | `{}`                                  | 60000
            resources/list             | `{}`                                  | 60000
            resources/templates/list   | `{}`                                  | 60000
            resources/read             | `{"uri":"eclipse://editor/active"}`   | 0
            """)
        void shouldCarryCachingHintsWhereTheSpecRequiresThem(String method, String params, long ttlMs) {
            // ACT
            JsonObject result = result(method, params);

            // ASSERT
            assertEquals(ttlMs, result.get("ttlMs").getAsLong());
            assertEquals("private", result.get("cacheScope").getAsString());
        }

        @Test
        void shouldAnswerAnUnknownMethodWith404() {
            // ACT
            Reply reply = handle("prompts/list", "{}");

            // ASSERT
            assertEquals(Reply.NOT_FOUND, reply.httpStatus());
            assertEquals(ErrorCode.METHOD_NOT_FOUND.code(), errorCode(reply));
        }
    }

    @Nested
    class Discover {

        @Test
        void shouldAnnounceVersionsCapabilitiesAndInstructions() {
            // ACT
            JsonObject result = result("server/discover", "{}");

            // ASSERT
            JsonObject expected = JsonParser.parseString("""
                {"supportedVersions":["2026-07-28"],
                 "capabilities":{"tools":{},"resources":{}},
                 "instructions":"Use client paths."}
                """).getAsJsonObject();
            for (var entry : expected.entrySet()) {
                assertEquals(entry.getValue(), result.get(entry.getKey()), entry.getKey());
            }
        }
    }

    @Nested
    class ToolsList {

        @Test
        void shouldListToolsInCatalogOrder() {
            // ACT
            JsonObject result = result("tools/list", "{}");

            // ASSERT
            List<String> names = result.getAsJsonArray("tools") //
                                       .asList() //
                                       .stream() //
                                       .map(tool -> tool.getAsJsonObject().get("name").getAsString()) //
                                       .toList();
            assertEquals(List.of("echo", "fails", "crashes"), names);
        }

        @Test
        void shouldListTheFullDefinition() {
            // ACT
            JsonObject result = result("tools/list", "{}");

            // ASSERT
            assertEquals(JsonParser.parseString("""
                {"name":"echo","title":"Echo","description":"Returns its text.",
                 "inputSchema":{"type":"object","properties":{"text":{"type":"string"}}},
                 "outputSchema":{"type":"object","properties":{"text":{"type":"string"}}},
                 "annotations":{"readOnlyHint":true}}
                """), result.getAsJsonArray("tools").get(0));
        }

        @Test
        void shouldRejectACursorAsInvalidParams() {
            // ACT
            Reply reply = handle("tools/list", "{\"cursor\":\"\"}");

            // ASSERT
            assertEquals(ErrorCode.INVALID_PARAMS.code(), errorCode(reply));
        }
    }

    @Nested
    class ToolsCall {

        @Test
        void shouldReturnTextAndStructuredContent() {
            // ACT
            JsonObject result = result("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}");

            // ASSERT
            assertEquals(JsonParser.parseString("""
                [{"type":"text","text":"hi"}]
                """), result.get("content"));
            assertEquals(JsonParser.parseString("{\"text\":\"hi\"}"), result.get("structuredContent"));
            assertFalse(result.get("isError").getAsBoolean());
        }

        @Test
        void shouldReportWhereTheTimeWentInMeta() {
            // ACT
            JsonObject result = result("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}");

            // ASSERT
            JsonObject timings = result.getAsJsonObject("_meta").getAsJsonObject(CallTimings.META_KEY);
            assertEquals(5, timings.get(CallTimings.REFRESH).getAsLong(), timings.toString());
            assertTrue(timings.get("totalMillis").getAsLong() >= 0, timings.toString());
        }

        @Test
        void shouldTurnAToolFailureIntoAnErrorResult() {
            // ACT
            JsonObject result = result("tools/call", "{\"name\":\"fails\"}");

            // ASSERT
            assertTrue(result.get("isError").getAsBoolean());
            assertEquals("Project not found: x", text(result));
        }

        @Test
        void shouldAnswerBusyWhenTheLimitOfRunningCallsIsReached() throws InterruptedException {
            // ARRANGE
            BlockingTool blocking = new BlockingTool();
            McpServer limited = new McpServer(SERVER_INFO,
                                              null,
                                              () -> List.of(blocking, new EchoTool()),
                                              RESOURCES,
                                              McpServer.Observer.NONE,
                                              _ -> {
                                              },
                                              1);

            McpRequest first = TestRequests.request("tools/call", "{\"name\":\"blocks\"}");
            Thread running = Thread.ofVirtual().start(() -> limited.handle(first, //
                                                                           CallContext.of(first.meta(), _ -> {
                                                                           }, () -> false)));
            assertTrue(blocking.entered.await(10, TimeUnit.SECONDS));

            // ACT
            McpRequest second = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");
            Reply reply = limited.handle(second, //
                                         CallContext.of(second.meta(), _ -> {
                                         }, () -> false));

            // ASSERT
            blocking.release.countDown();
            running.join();
            JsonObject result = reply.body().getAsJsonObject("result");
            assertTrue(result.get("isError").getAsBoolean());
            assertTrue(text(result).contains("busy"), text(result));
        }

        @Test
        void shouldFreeTheSlotWhenACallEnds() {
            // ARRANGE
            McpServer limited = new McpServer(SERVER_INFO,
                                              null,
                                              () -> List.of(new EchoTool(), new CrashingTool()),
                                              RESOURCES,
                                              McpServer.Observer.NONE,
                                              _ -> {
                                              },
                                              1);

            McpRequest crash = TestRequests.request("tools/call", "{\"name\":\"crashes\"}");
            limited.handle(crash,
                           CallContext.of(crash.meta(), //
                                          _ -> {
                                          },
                                          () -> false));

            // ACT
            McpRequest echo = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");
            Reply reply = limited.handle(echo, //
                                         CallContext.of(echo.meta(), //
                                                        _ -> {
                                                        },
                                                        () -> false));

            // ASSERT
            assertFalse(reply.body().getAsJsonObject("result").get("isError").getAsBoolean());
        }

        @Test
        void shouldTurnAnErrorIntoALoggedInternalError() {
            // ARRANGE
            List<Throwable> logged = new ArrayList<>();
            McpServer server = new McpServer(SERVER_INFO,
                                             null,
                                             () -> List.of(new ErrorTool()),
                                             RESOURCES,
                                             McpServer.Observer.NONE,
                                             logged::add);
            McpRequest request = TestRequests.request("tools/call", "{\"name\":\"errs\"}");

            // ACT
            Reply reply = server.handle(request,
                                        CallContext.of(request.meta(), //
                                                       _ -> {
                                                       },
                                                       () -> false));

            // ASSERT
            assertEquals(ErrorCode.INTERNAL_ERROR.code(), errorCode(reply));
            assertEquals(1, logged.size());
        }

        @Test
        void shouldTurnAnUnexpectedExceptionIntoAnInternalError() {
            // ACT
            Reply reply = handle("tools/call", "{\"name\":\"crashes\"}");

            // ASSERT
            assertEquals(Reply.OK, reply.httpStatus());
            assertEquals(ErrorCode.INTERNAL_ERROR.code(), errorCode(reply));
        }

        @Test
        void shouldNotCarryCachingHints() {
            // ACT
            JsonObject result = result("tools/call", "{\"name\":\"echo\"}");

            // ASSERT
            assertFalse(result.has("ttlMs"));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            # case                   | params
            unknown tool             | `{"name":"nope"}`
            missing name             | `{}`
            arguments not an object  | `{"name":"echo","arguments":[]}`
            """)
        void shouldRejectABadCallAsInvalidParams(String name, String params) {
            // ACT
            Reply reply = handle("tools/call", params);

            // ASSERT
            assertEquals(ErrorCode.INVALID_PARAMS.code(), errorCode(reply));
        }
    }

    @Nested
    class Resources {

        @Test
        void shouldListResourcesAndTemplates() {
            // ACT
            JsonObject resources = result("resources/list", "{}");
            JsonObject templates = result("resources/templates/list", "{}");

            // ASSERT
            JsonObject resource = resources.getAsJsonArray("resources").get(0).getAsJsonObject();
            JsonObject template = templates.getAsJsonArray("resourceTemplates").get(0).getAsJsonObject();
            assertEquals("eclipse://editor/active", resource.get("uri").getAsString());
            assertEquals("eclipse://problems/{project}", template.get("uriTemplate").getAsString());
        }

        @Test
        void shouldReadAResource() {
            // ACT
            JsonObject result = result("resources/read", "{\"uri\":\"eclipse://editor/active\"}");

            // ASSERT
            assertEquals(JsonParser.parseString("""
                [{"uri":"eclipse://editor/active","mimeType":"application/json",
                  "text":"{\\"path\\":\\"/workspace/a/A.java\\"}"}]
                """), result.get("contents"));
        }

        @Test
        void shouldAnswerAnUnknownUriWithInvalidParamsAndTheUri() {
            // ACT
            Reply reply = handle("resources/read", "{\"uri\":\"eclipse://nothing\"}");

            // ASSERT
            JsonObject error = reply.body().getAsJsonObject("error");
            assertEquals(ErrorCode.INVALID_PARAMS.code(), error.get("code").getAsInt());
            assertEquals("eclipse://nothing", error.getAsJsonObject("data").get("uri").getAsString());
        }
    }

    @Nested
    class Admissions {

        private final List<String> asked = new ArrayList<>();

        @ParameterizedTest
        @CsvSource(textBlock = """
            server/discover
            tools/list
            resources/list
            resources/templates/list
            """)
        void shouldNotAskForAList(String method) {
            // ARRANGE
            McpServer guarded = guarded((caller, target, _) -> {
                asked.add(target);
                return "refused";
            });

            // ACT
            Reply reply = guarded.handle(TestRequests.request(method, "{}"), context(method));

            // ASSERT
            assertTrue(reply.body().has("result"), reply.body().toString());
            assertEquals(List.of(), asked);
        }

        @Test
        void shouldAnswerARefusedToolCallWithAnErrorResult() {
            // ARRANGE
            McpServer guarded = guarded((caller, target, _) -> {
                asked.add(caller.name() + " " + target);
                return "Approval for test-client is pending in Eclipse. Retry the call.";
            });
            McpRequest request = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");

            // ACT
            Reply reply = guarded.handle(request, context("tools/call"));

            // ASSERT
            JsonObject result = reply.body().getAsJsonObject("result");
            assertTrue(result.get("isError").getAsBoolean());
            assertEquals("Approval for test-client is pending in Eclipse. Retry the call.", text(result));
            assertEquals(List.of("test-client echo"), asked);
        }

        @Test
        void shouldAnswerARefusedResourceReadWithAnInvalidRequest() {
            // ARRANGE
            McpServer guarded = guarded((_, _, _) -> "refused");
            McpRequest request = TestRequests.request("resources/read", "{\"uri\":\"eclipse://editor/active\"}");

            // ACT
            Reply reply = guarded.handle(request, context("resources/read"));

            // ASSERT
            assertEquals(ErrorCode.INVALID_REQUEST.code(), errorCode(reply));
        }

        @Test
        void shouldRunAToolCallItAdmits() {
            // ARRANGE
            McpServer guarded = guarded(Admission.OPEN);
            McpRequest request = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");

            // ACT
            Reply reply = guarded.handle(request, context("tools/call"));

            // ASSERT
            assertFalse(reply.body().getAsJsonObject("result").get("isError").getAsBoolean());
        }

        @Test
        void shouldHoldNoSlotWhileACallWaitsForAdmission() throws InterruptedException {
            // ARRANGE
            CountDownLatch waiting = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            McpServer limited = new McpServer(SERVER_INFO,
                                              null,
                                              () -> List.of(new EchoTool()),
                                              RESOURCES,
                                              McpServer.Observer.NONE,
                                              _ -> {
                                              },
                                              (_, _, _) -> {
                                                  if (calls.incrementAndGet() == 1) {
                                                      waiting.countDown();
                                                      awaitQuietly(release);
                                                  }
                                                  return null;
                                              },
                                              1);
            McpRequest first = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");
            Thread held = Thread.ofVirtual().start(() -> limited.handle(first, context("tools/call")));
            assertTrue(waiting.await(10, TimeUnit.SECONDS));

            // ACT
            McpRequest second = TestRequests.request("tools/call", "{\"name\":\"echo\",\"arguments\":{}}");
            Reply reply = limited.handle(second, context("tools/call"));

            // ASSERT
            release.countDown();
            held.join();
            assertFalse(reply.body().getAsJsonObject("result").get("isError").getAsBoolean(), reply.body().toString());
        }

        private McpServer guarded(Admission admission) {
            return new McpServer(SERVER_INFO,
                                 null,
                                 () -> List.of(new EchoTool()),
                                 RESOURCES,
                                 McpServer.Observer.NONE,
                                 _ -> {
                                 },
                                 admission);
        }

        private static CallContext context(String method) {
            McpRequest request = TestRequests.request(method, "{}");
            return CallContext.of(request.meta(), //
                                  _ -> {
                                  },
                                  () -> false);
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Nested
    class Observer {

        @Test
        void shouldSeeAToolCallWithClientAndArguments() {
            // ACT
            handle("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}");

            // ASSERT
            Exchange exchange = McpServerTest.this.exchanges.getLast();
            assertEquals("echo", exchange.tool());
            assertEquals(JsonParser.parseString("{\"text\":\"hi\"}"), exchange.arguments());
            assertEquals(new Implementation("test-client", "1.0"), exchange.meta().clientInfo());
            assertEquals(Exchange.Outcome.OK, exchange.outcome());
        }

        @Test
        void shouldSeeAToolError() {
            // ACT
            handle("tools/call", "{\"name\":\"fails\"}");

            // ASSERT
            Exchange exchange = McpServerTest.this.exchanges.getLast();
            assertEquals(Exchange.Outcome.TOOL_ERROR, exchange.outcome());
            assertEquals("Project not found: x", exchange.summary());
        }

        @Test
        void shouldSeeAnUnknownMethodAsAnError() {
            // ACT
            handle("prompts/list", "{}");

            // ASSERT
            Exchange exchange = McpServerTest.this.exchanges.getLast();
            assertEquals(Exchange.Outcome.ERROR, exchange.outcome());
            assertNull(exchange.tool());
        }

        @Test
        void shouldAnswerWhenTheObserverThrows() {
            // ARRANGE
            McpServer throwing = new McpServer(SERVER_INFO, //
                                               null,
                                               List::of,
                                               RESOURCES,
                                               _ -> {
                                                   throw new IllegalStateException("observer broke");
                                               });
            McpRequest request = TestRequests.request("tools/list", "{}");

            // ACT
            Reply reply = throwing.handle(request,
                                          CallContext.of(request.meta(), //
                                                         _ -> {
                                                         },
                                                         () -> false));

            // ASSERT
            assertEquals(Reply.OK, reply.httpStatus());
        }
    }

    private Reply handle(String method, String params) {
        McpRequest request = TestRequests.request(method, params);
        CallContext context = CallContext.of(request.meta(), //
                                             _ -> {
                                             },
                                             () -> false);
        return this.server.handle(request, context);
    }

    private JsonObject result(String method, String params) {
        Reply reply = handle(method, params);
        assertEquals(Reply.OK, reply.httpStatus(), reply.body().toString());
        assertEquals("1", reply.body().get("id").getAsString());
        return reply.body().getAsJsonObject("result");
    }

    private static int errorCode(Reply reply) {
        return reply.body().getAsJsonObject("error").get("code").getAsInt();
    }

    private static String text(JsonObject result) {
        return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static final class EchoTool implements Tool {

        @Override
        public ToolDefinition definition() {
            JsonObject schema = json("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}");
            return new ToolDefinition("echo",
                                      "Echo",
                                      "Returns its text.",
                                      schema,
                                      schema,
                                      json("{\"readOnlyHint\":true}"));
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            JsonElement text = arguments.get("text");
            String value = "";
            if (text != null) {
                value = text.getAsString();
            }

            JsonObject structured = new JsonObject();
            structured.addProperty("text", value);

            CallTimings.add(CallTimings.REFRESH, TimeUnit.MILLISECONDS.toNanos(5));

            return ToolResult.of(value, structured);
        }
    }

    private static final class FailingTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("fails", null, "Always fails.", json("{\"type\":\"object\"}"), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) throws ToolFailure {
            throw new ToolFailure("Project not found: x");
        }
    }

    /// Blocks until released, to hold a call slot.
    private static final class BlockingTool implements Tool {

        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("blocks", null, "Blocks.", json("{\"type\":\"object\"}"), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            this.entered.countDown();
            try {
                this.release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            return ToolResult.of("done", null);
        }
    }

    /// Throws an [Error], as a missing class or a deep recursion would.
    private static final class ErrorTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("errs", null, "Throws an error.", json("{\"type\":\"object\"}"), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            throw new NoClassDefFoundError("org/example/Missing");
        }
    }

    private static final class CrashingTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("crashes", null, "Always crashes.", json("{\"type\":\"object\"}"), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            throw new IllegalStateException("boom");
        }
    }
}
