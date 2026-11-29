package net.netzgut.eclipse.mcp.internal.protocol;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/// Answers the MCP methods of a stateless server with tools and resources.
///
/// Every result carries `resultType` and the server's identity in `_meta`. Discovery, list and read results also carry
/// `ttlMs` and `cacheScope`. An error inside a method is answered with HTTP status 200; only an unknown method gets 404.
/// A [ToolFailure] becomes a tool result with `isError: true`. Anything else a tool throws, an [Error] included, becomes
/// an internal error and goes to the error log.
@NullMarked
public final class McpServer {

    /// Freshness of discovery and list results. Short, because the permission tiers can change the tool list.
    static final long LIST_TTL_MS = 60_000L;

    /// Freshness of a resource read. Resources show live editor and problem state.
    static final long READ_TTL_MS = 0L;

    /// How many tool calls may run at once. The transport has more workers, so lists and reads still get an answer.
    public static final int MAX_RUNNING_TOOL_CALLS = 24;

    /// Every result depends on the workspace behind the token, so no cache may share it with another caller.
    private static final String CACHE_SCOPE = "private";

    /// Sees every answered request, for example to show the server's activity. Called on the request's thread after the
    /// answer is computed. An exception it throws is ignored.
    @FunctionalInterface
    public interface Observer {

        /// An observer that does nothing.
        Observer NONE = _ -> {
        };

        void answered(Exchange exchange);
    }

    /// What [#handle] learns about a request while answering it.
    private static final class Trace {

        private @Nullable String     tool;
        private @Nullable JsonObject arguments;
        private Exchange.Outcome     outcome = Exchange.Outcome.OK;
        private String               summary = "";
    }

    private final Implementation      serverInfo;
    private final @Nullable String    instructions;
    private final ToolCatalog         tools;
    private final ResourceCatalog     resources;
    private final Observer            observer;
    private final Consumer<Throwable> errorLog;
    private final Semaphore           toolCallSlots;
    private final int                 maxRunningToolCalls;
    private final Admission           admission;

    /// A server without an observer.
    public McpServer(Implementation serverInfo,
                     @Nullable String instructions,
                     ToolCatalog tools,
                     ResourceCatalog resources) {
        this(serverInfo, instructions, tools, resources, Observer.NONE);
    }

    /// @param serverInfo name and version reported in every result
    /// @param instructions guidance for the model on how to use the server, absent when there is none
    /// @param tools the tools, asked on every request
    /// @param resources the resources, asked on every request
    /// @param observer sees every answered request
    public McpServer(Implementation serverInfo,
                     @Nullable String instructions,
                     ToolCatalog tools,
                     ResourceCatalog resources,
                     Observer observer) {
        this(serverInfo, //
             instructions,
             tools,
             resources,
             observer,
             _ -> {
             });
    }

    /// @param errorLog receives what a tool throws besides a [ToolFailure]; the client gets an internal error
    public McpServer(Implementation serverInfo,
                     @Nullable String instructions,
                     ToolCatalog tools,
                     ResourceCatalog resources,
                     Observer observer,
                     Consumer<Throwable> errorLog) {
        this(serverInfo, //
             instructions,
             tools,
             resources,
             observer,
             errorLog,
             Admission.OPEN);
    }

    /// @param admission decides whether a tool call or a resource read may run
    public McpServer(Implementation serverInfo,
                     @Nullable String instructions,
                     ToolCatalog tools,
                     ResourceCatalog resources,
                     Observer observer,
                     Consumer<Throwable> errorLog,
                     Admission admission) {
        this(serverInfo, //
             instructions,
             tools,
             resources,
             observer,
             errorLog,
             admission,
             MAX_RUNNING_TOOL_CALLS);
    }

    /// A server that lets every request run and runs at most `maxRunningToolCalls` tool calls at once.
    McpServer(Implementation serverInfo,
              @Nullable String instructions,
              ToolCatalog tools,
              ResourceCatalog resources,
              Observer observer,
              Consumer<Throwable> errorLog,
              int maxRunningToolCalls) {
        this(serverInfo, //
             instructions,
             tools,
             resources,
             observer,
             errorLog,
             Admission.OPEN,
             maxRunningToolCalls);
    }

    /// A server that runs at most `maxRunningToolCalls` tool calls at once. Further calls get a busy answer.
    McpServer(Implementation serverInfo,
              @Nullable String instructions,
              ToolCatalog tools,
              ResourceCatalog resources,
              Observer observer,
              Consumer<Throwable> errorLog,
              Admission admission,
              int maxRunningToolCalls) {
        this.errorLog = errorLog;
        this.admission = admission;
        this.toolCallSlots = new Semaphore(maxRunningToolCalls);
        this.maxRunningToolCalls = maxRunningToolCalls;
        this.serverInfo = serverInfo;
        this.instructions = instructions;
        this.tools = tools;
        this.resources = resources;
        this.observer = observer;
    }

    /// Answers a request and tells the observer. Never throws.
    public Reply handle(McpRequest request, //
                        CallContext context) {
        Instant started = Instant.now();
        long start = System.nanoTime();
        Trace trace = new Trace();

        Reply reply = answer(request, context, trace);

        Exchange exchange = new Exchange(started,
                                         context.meta(),
                                         request.method(),
                                         trace.tool,
                                         trace.arguments,
                                         Duration.ofNanos(System.nanoTime() - start),
                                         trace.outcome,
                                         trace.summary);
        try {
            this.observer.answered(exchange);
        }
        catch (RuntimeException _) {
            // An observer must not change the answer
        }

        return reply;
    }

    private Reply answer(McpRequest request, //
                         CallContext context,
                         Trace trace) {
        JsonPrimitive id = request.id();
        JsonObject params = request.params();
        try {
            return switch (request.method()) {
                case "server/discover" -> cacheable(id, discover(), LIST_TTL_MS);
                case "tools/list" -> cacheable(id, listTools(params), LIST_TTL_MS);
                case "tools/call" -> complete(id, callTool(params, context, trace));
                case "resources/list" -> cacheable(id, listResources(params), LIST_TTL_MS);
                case "resources/templates/list" -> cacheable(id, listTemplates(params), LIST_TTL_MS);
                case "resources/read" -> cacheable(id, readResource(params, context), READ_TTL_MS);
                default -> unknownMethod(id, request.method(), trace);
            };
        }
        catch (Refused e) {
            failed(trace, e.getMessage());

            return Reply.error(id, //
                               ErrorCode.INVALID_REQUEST,
                               e.getMessage(),
                               null,
                               Reply.OK);
        }
        catch (InvalidParams e) {
            failed(trace, e.getMessage());

            return Reply.error(id, //
                               ErrorCode.INVALID_PARAMS,
                               e.getMessage(),
                               e.data,
                               Reply.OK);
        }
        catch (Throwable e) {
            String message = "Internal error: " + e;
            failed(trace, message);
            try {
                this.errorLog.accept(e);
            }
            catch (RuntimeException _) {
                // A failing log must not change the answer
            }

            return Reply.error(id, //
                               ErrorCode.INTERNAL_ERROR,
                               message,
                               null,
                               Reply.OK);
        }
    }

    private static Reply unknownMethod(JsonPrimitive id, String method, Trace trace) {
        String message = "Method not found: " + method;
        failed(trace, message);

        return Reply.error(id, //
                           ErrorCode.METHOD_NOT_FOUND,
                           message,
                           null,
                           Reply.NOT_FOUND);
    }

    private static void failed(Trace trace, @Nullable String message) {
        trace.outcome = Exchange.Outcome.ERROR;
        if (message != null) {
            trace.summary = message;
        }
    }

    private JsonObject discover() {
        JsonArray versions = new JsonArray();
        Protocol.SUPPORTED_VERSIONS.forEach(versions::add);

        JsonObject capabilities = new JsonObject();
        capabilities.add("tools", new JsonObject());
        capabilities.add("resources", new JsonObject());

        JsonObject result = new JsonObject();
        result.add("supportedVersions", versions);
        result.add("capabilities", capabilities);

        if (this.instructions != null) {
            result.addProperty("instructions", this.instructions);
        }

        return result;
    }

    private JsonObject listTools(JsonObject params) throws InvalidParams {
        rejectCursor(params);

        List<ToolDefinition> definitions = this.tools.tools() //
                                                     .stream() //
                                                     .map(Tool::definition) //
                                                     .toList();

        return list("tools", //
                    definitions,
                    ToolDefinition::toJson);
    }

    private JsonObject callTool(JsonObject params, //
                                CallContext context,
                                Trace trace) throws InvalidParams {
        String name = requireString(params, "name");
        trace.tool = name;

        Tool tool = findTool(name);
        if (tool == null) {
            throw new InvalidParams("Unknown tool: " + name, null);
        }

        JsonObject arguments = new JsonObject();
        JsonElement argumentsElement = params.get("arguments");
        if (argumentsElement instanceof JsonObject argumentsObject) {
            arguments = argumentsObject.deepCopy();
        }
        else if (argumentsElement != null) {
            throw new InvalidParams("arguments must be an object", null);
        }

        trace.arguments = arguments.deepCopy();

        ToolResult result;
        long start = System.nanoTime();
        JsonObject timings;
        // Before a slot is taken, so a call waiting for approval holds none
        String refusal = this.admission.refusal(Caller.of(context), name, context);
        if (refusal != null) {
            result = ToolResult.error(refusal);
            timings = CallTimings.end(System.nanoTime() - start);
        }
        else if (this.toolCallSlots.tryAcquire()) {
            CallTimings.begin();
            try {
                result = tool.call(arguments, context);
            }
            catch (ToolFailure failure) {
                result = ToolResult.error(failure.getMessage());
            }
            finally {
                timings = CallTimings.end(System.nanoTime() - start);
                this.toolCallSlots.release();
            }
        }
        else {
            result = ToolResult.error(("The server is busy: %d tool calls are running. Try again when one has "
                                       + "finished.").formatted(this.maxRunningToolCalls));
            timings = CallTimings.end(System.nanoTime() - start);
        }

        if (result.isError()) {
            trace.outcome = Exchange.Outcome.TOOL_ERROR;
        }

        trace.summary = result.text().lines().findFirst().orElse("");

        JsonObject meta = new JsonObject();
        meta.add(CallTimings.META_KEY, timings);

        JsonObject json = result.toJson();
        json.add(Protocol.META, meta);

        return json;
    }

    private @Nullable Tool findTool(String name) {
        for (Tool tool : this.tools.tools()) {
            if (tool.definition().name().equals(name)) {
                return tool;
            }
        }

        return null;
    }

    private JsonObject listResources(JsonObject params) throws InvalidParams {
        rejectCursor(params);

        return list("resources", //
                    this.resources.resources(),
                    ResourceCatalog.Resource::toJson);
    }

    private JsonObject listTemplates(JsonObject params) throws InvalidParams {
        rejectCursor(params);
        return list("resourceTemplates", //
                    this.resources.templates(),
                    ResourceCatalog.Template::toJson);
    }

    private JsonObject readResource(JsonObject params, //
                                    CallContext context) throws InvalidParams, Refused {
        String uri = requireString(params, "uri");
        String refusal = this.admission.refusal(Caller.of(context), uri, context);
        if (refusal != null) {
            throw new Refused(refusal);
        }
        ResourceCatalog.Contents contents = this.resources.read(uri);
        if (contents == null) {
            JsonObject data = new JsonObject();
            data.addProperty("uri", uri);
            throw new InvalidParams("Resource not found", data);
        }

        JsonArray array = new JsonArray();
        array.add(contents.toJson());

        JsonObject result = new JsonObject();
        result.add("contents", array);

        return result;
    }

    private static <T> JsonObject list(String key, List<T> items, Function<T, JsonObject> toJson) {
        JsonArray array = new JsonArray();
        items.stream() //
             .map(toJson) //
             .forEach(array::add);
        JsonObject result = new JsonObject();
        result.add(key, array);
        return result;
    }

    /// Every list fits on one page, so this server never hands out a cursor. Any cursor is therefore invalid.
    private static void rejectCursor(JsonObject params) throws InvalidParams {
        if (params.has("cursor")) {
            throw new InvalidParams("Invalid cursor: this server returns every list on one page", null);
        }
    }

    private static String requireString(JsonObject params, String key) throws InvalidParams {
        if (params.get(key) instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }

        throw new InvalidParams(key + " must be a string", null);
    }

    private Reply complete(JsonPrimitive id, JsonObject result) {
        JsonObject meta = new JsonObject();
        if (result.get(Protocol.META) instanceof JsonObject existing) {
            meta = existing;
        }

        meta.add(Protocol.META_SERVER_INFO, this.serverInfo.toJson());
        result.addProperty("resultType", "complete");
        result.add(Protocol.META, meta);

        return Reply.result(id, result);
    }

    private Reply cacheable(JsonPrimitive id, JsonObject result, long ttlMs) {
        result.addProperty("ttlMs", ttlMs);
        result.addProperty("cacheScope", CACHE_SCOPE);

        return complete(id, result);
    }

    /// Ends a method early with a JSON-RPC invalid params error.
    /// A request the [Admission] refused.
    private static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message,
                  null, //
                  false,
                  false);
        }
    }

    private static final class InvalidParams extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient @Nullable JsonElement data;

        InvalidParams(String message, @Nullable JsonElement data) {
            super(message,
                  null, //
                  false,
                  false);
            this.data = data;
        }
    }
}
