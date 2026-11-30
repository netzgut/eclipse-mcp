package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.debug.core.DebugPlugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.TierResources;
import net.netzgut.eclipse.mcp.internal.tools.TierTool;
import net.netzgut.eclipse.mcp.internal.tools.ToolRegistry;
import net.netzgut.eclipse.mcp.internal.tools.execute.BuildTool;
import net.netzgut.eclipse.mcp.internal.tools.read.EclipseResources;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.GetEditorContextTool;
import net.netzgut.eclipse.mcp.internal.tools.read.GetProblemsTool;

/// The security cases of the acceptance suite that need the real tools: the server as the plugin builds it, with tiers,
/// resources and path mapping, over a real socket.
@NullMarked
class SecuritySuiteTest {

    private static final String TOKEN = "suite-token-5e1c9b7d";

    private final AtomicReference<Settings> settings = new AtomicReference<>(Settings.defaults("ws"));
    private final LaunchRegistry            launches =
        LaunchRegistry.start(DebugPlugin.getDefault().getLaunchManager());
    private final List<Throwable>           errors   = new ArrayList<>();
    private @Nullable McpHttpTransport      transport;
    private @Nullable Path                  outside;

    @BeforeEach
    void start() throws IOException {
        Environment environment = new Environment(this.settings::get, //
                                                  this.launches,
                                                  Debugger.idle(this.launches),
                                                  "9.9.9");
        GetProblemsTool problems = new GetProblemsTool(environment);
        GetEditorContextTool editorContext = new GetEditorContextTool(environment);
        List<TierTool> tools = List.of(problems, editorContext, new BuildTool(environment), new FailingTool());

        ToolRegistry registry = new ToolRegistry(tools, () -> this.settings.get().tiers());
        TierResources resources = new TierResources(new EclipseResources(editorContext, problems),
                                                    Tier.READ,
                                                    () -> this.settings.get().tiers());

        McpServer server = new McpServer(new Implementation("suite", "1"),
                                         null,
                                         registry,
                                         resources,
                                         McpServer.Observer.NONE,
                                         this::logError);

        TransportConfig config = new TransportConfig(InetAddress.getLoopbackAddress(),
                                                     0,
                                                     TOKEN,
                                                     TransportConfig.LOCAL_HOSTS,
                                                     Set.of(),
                                                     Duration.ofSeconds(1));

        this.transport = McpHttpTransport.start(config, server, this::logError);
    }

    @AfterEach
    void stop() throws IOException {
        if (this.transport != null) {
            this.transport.close();
        }

        this.launches.stop();

        if (this.outside != null) {
            try (var files = Files.walk(this.outside)) {
                for (Path path : files.sorted((a, b) -> b.compareTo(a)).toList()) {
                    Files.delete(path);
                }
            }
        }

        assertEquals(List.of(), this.errors);
    }

    @Test
    void shouldRefuseACallToADisabledTier() throws IOException {
        // ARRANGE
        tiers(EnumSet.of(Tier.READ));

        // ACT
        JsonObject listed = send("tools/list", null, "{}");
        JsonObject called = send("tools/call", "build", "{\"name\":\"build\",\"arguments\":{}}");

        // ASSERT
        assertFalse(listed.toString().contains("\"build\""), listed.toString());
        assertTrue(refused(called), called.toString());
    }

    @Test
    void shouldHideAndRefuseResourcesWhileTheReadTierIsOff() throws IOException {
        // ARRANGE
        tiers(EnumSet.of(Tier.EDIT, Tier.BUILD, Tier.LAUNCH));

        // ACT
        JsonObject listed = send("resources/list", null, "{}");
        JsonObject read = send("resources/read", "eclipse://editor/active", "{\"uri\":\"eclipse://editor/active\"}");

        // ASSERT
        assertEquals(0, listed.getAsJsonObject("result").getAsJsonArray("resources").size(), listed.toString());
        assertTrue(read.has("error"), read.toString());
    }

    @Test
    void shouldRefuseAPathOutsideEveryProjectThroughAMapping() throws IOException {
        // ARRANGE
        Path directory = Files.createTempDirectory("mcp-outside");
        this.outside = directory;

        Files.writeString(directory.resolve("Secret.java"), "class Secret {}\n");
        Settings defaults = Settings.defaults("ws");
        this.settings.set(new Settings(true,
                                       "ws",
                                       defaults.bindAddress(),
                                       defaults.port(),
                                       defaults.tiers(),
                                       defaults.launchAllowlist(),
                                       List.of(),
                                       List.of(new PathMapping("/workspace", directory.toString())),
                                       false,
                                       false));

        // ACT
        JsonObject called = send("tools/call",
                                 "get_problems",
                                 "{\"name\":\"get_problems\",\"arguments\":{\"path\":\"/workspace/Secret.java\"}}");

        // ASSERT
        assertTrue(refused(called), called.toString());
    }

    @Test
    void shouldKeepTheTokenOutOfTheErrorLog() throws IOException {
        // ARRANGE
        IPath location = Platform.getLogFileLocation();
        assertNotNull(location);
        Path log = location.toPath();

        // ACT
        send("tools/list", null, "{}");
        JsonObject failed = send("tools/call", FailingTool.NAME, "{\"name\":\"fail\",\"arguments\":{}}");
        RawHttp.Response wrong = post("tools/list", null, "{}", "Bearer wrong-" + TOKEN);

        // ASSERT
        assertTrue(refused(failed), failed.toString());
        assertEquals(401, wrong.status(), wrong.body());
        String text = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        assertTrue(text.contains(FailingTool.MESSAGE), "The failure was not logged");
        assertFalse(text.contains(TOKEN), "The token reached the error log");
        this.errors.removeIf(SecuritySuiteTest::isPlannedFailure);
    }

    /// Whether `error` is the failure of [FailingTool], or wraps it.
    private static boolean isPlannedFailure(Throwable error) {
        for (@Nullable Throwable current = error; current != null; current = current.getCause()) {
            if (FailingTool.MESSAGE.equals(current.getMessage())) {
                return true;
            }
        }

        return false;
    }

    /// Records what the server reports, and logs it as the plugin does.
    private void logError(Throwable error) {
        this.errors.add(error);
        Activator.logError("MCP tool failed", error);
    }

    private void tiers(Set<Tier> tiers) {
        Settings defaults = Settings.defaults("ws");
        this.settings.set(new Settings(true,
                                       "ws",
                                       defaults.bindAddress(),
                                       defaults.port(),
                                       tiers,
                                       defaults.launchAllowlist(),
                                       List.of(),
                                       List.of(),
                                       false,
                                       false));
    }

    /// Whether the answer is a JSON-RPC error or a tool result marked as an error.
    private static boolean refused(JsonObject answer) {
        if (answer.has("error")) {
            return true;
        }

        JsonElement isError = answer.getAsJsonObject("result").get("isError");
        return isError != null && isError.getAsBoolean();
    }

    private JsonObject send(String method, @Nullable String name, String params) throws IOException {
        RawHttp.Response response = post(method, name, params, "Bearer " + TOKEN);
        assertEquals(200, response.status(), response.body());
        return JsonParser.parseString(lastMessage(response.body())).getAsJsonObject();
    }

    private RawHttp.Response post(String method, //
                                  @Nullable String name,
                                  String params,
                                  String authorization) throws IOException {
        JsonObject paramsObject = JsonParser.parseString(params).getAsJsonObject();
        paramsObject.add("_meta", JsonParser.parseString("""
            {"io.modelcontextprotocol/protocolVersion":"2026-07-28",
             "io.modelcontextprotocol/clientCapabilities":{}}
            """));
        JsonObject body = new JsonObject();
        body.addProperty("jsonrpc", "2.0");
        body.addProperty("id", 1);
        body.addProperty("method", method);
        body.add("params", paramsObject);

        McpHttpTransport current = this.transport;
        if (current == null) {
            throw new IllegalStateException("No transport");
        }
        return RawHttp.request("POST") //
                      .header("Host", "127.0.0.1") //
                      .header("Authorization", authorization) //
                      .header("Content-Type", "application/json") //
                      .header("Accept", "application/json, text/event-stream") //
                      .header("MCP-Protocol-Version", "2026-07-28") //
                      .header("Mcp-Method", method) //
                      .header("Mcp-Name", name) //
                      .body(body.toString()) //
                      .send(current.port());
    }

    /// The body itself for a JSON answer; the last `data:` line for an event stream.
    private static String lastMessage(String body) {
        if (body.stripLeading().startsWith("{")) {
            return body;
        }
        String last = "";
        for (String line : body.split("\\R")) {
            if (line.startsWith("data:")) {
                last = line.substring("data:".length()).strip();
            }
        }
        return last;
    }

    /// A tool that fails with an unexpected exception, which the server logs.
    private static final class FailingTool extends BaseTool {

        private static final String NAME    = "fail";
        private static final String MESSAGE = "Failing on purpose for the token test";

        private FailingTool() {
            super(NAME, "Fail", "Always fails.", Tier.READ, "{\"type\": \"object\", \"properties\": {}, \"additionalProperties\": false}", null);
        }

        @Override
        protected ToolResult run(Arguments arguments, //
                                 CallContext context) {
            throw new IllegalStateException(MESSAGE);
        }
    }
}
