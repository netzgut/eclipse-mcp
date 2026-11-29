package net.netzgut.eclipse.mcp.internal.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ErrorCode;
import net.netzgut.eclipse.mcp.internal.protocol.Incoming;
import net.netzgut.eclipse.mcp.internal.protocol.McpRequest;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.protocol.MessageParser;
import net.netzgut.eclipse.mcp.internal.protocol.Reply;

/// The Streamable HTTP transport: one POST endpoint, `/mcp`, on the JDK's HTTP server.
///
/// Every request passes [RequestGuard] before its body is read, and [HeaderValidation] after. A `tools/call` gets an
/// event stream with progress notifications and periodic keep-alive comments; [RequestGuard] makes sure every client
/// accepts one. When a write fails or stalls, the request counts as cancelled. Every other request gets a single JSON
/// response.
///
/// A browser client whose `Origin` is allowed gets CORS answers, its preflight included.
@NullMarked
public final class McpHttpTransport implements AutoCloseable {

    static final String ENDPOINT       = "/mcp";
    static final int    MAX_BODY_BYTES = 4 * 1024 * 1024;

    /// How long one write to an event stream may block before the connection is closed.
    static final Duration STALL_LIMIT = Duration.ofSeconds(10);

    private static final int ACCEPTED              = 202;
    private static final int NO_CONTENT            = 204;
    private static final int PAYLOAD_TOO_LARGE     = 413;
    private static final int INTERNAL_SERVER_ERROR = 500;
    private static final int NO_BODY               = -1;
    private static final int CHUNKED               = 0;

    private static final int    WORKER_THREADS  = 32;
    private static final int    QUEUED_REQUESTS = 64;
    private static final String EVENT_STREAM    = "text/event-stream";
    private static final String STREAMED_METHOD = "tools/call";

    private volatile TransportConfig       config;
    private final McpServer                server;
    private final Consumer<Throwable>      errorLog;
    private final ThreadPoolExecutor       workers;
    private final ScheduledExecutorService watchdog;
    private final ThreadFactory            writers = daemonThreads("mcp-event-stream");
    private final HttpServer               httpServer;

    private McpHttpTransport(TransportConfig config,
                             McpServer server,
                             Consumer<Throwable> errorLog) throws IOException {
        this.config = config;
        this.server = server;
        this.errorLog = errorLog;

        this.workers = new ThreadPoolExecutor(WORKER_THREADS,
                                              WORKER_THREADS,
                                              30,
                                              TimeUnit.SECONDS,
                                              new LinkedBlockingQueue<>(QUEUED_REQUESTS),
                                              daemonThreads("mcp-http"));
        this.workers.allowCoreThreadTimeOut(true);
        this.watchdog = Executors.newSingleThreadScheduledExecutor(daemonThreads("mcp-watchdog"));

        InetSocketAddress address = new InetSocketAddress(config.bindAddress(), config.port());
        this.httpServer = HttpServer.create(address, 0);
        this.httpServer.setExecutor(this.workers);
        this.httpServer.createContext(ENDPOINT, this::handle);
    }

    /// Binds the configured address and port and starts serving.
    ///
    /// @param errorLog receives unexpected exceptions; a client that disconnects is not reported
    /// @throws IOException when the port cannot be bound, for example because it is taken
    public static McpHttpTransport start(TransportConfig config,
                                         McpServer server,
                                         Consumer<Throwable> errorLog) throws IOException {
        McpHttpTransport transport = new McpHttpTransport(config, server, errorLog);
        transport.httpServer.start();
        return transport;
    }

    /// The port the server listens on. Differs from the configured one only when that was 0.
    public int port() {
        return this.httpServer.getAddress().getPort();
    }

    /// Replaces the token and the allowed origins while the server keeps running. Requests already past their checks
    /// finish under the old values.
    public void reconfigure(String token, Set<String> allowedOrigins) {
        this.config = this.config.with(token, allowedOrigins);
    }

    /// Stops at once. Running requests lose their connection.
    @Override
    public void close() {
        this.httpServer.stop(0);
        this.watchdog.shutdownNow();
        this.workers.shutdownNow();
    }

    private void handle(HttpExchange exchange) {
        try {
            TransportConfig current = this.config;
            Headers requestHeaders = exchange.getRequestHeaders();
            HeaderLookup headers = requestHeaders::getFirst;

            if (RequestGuard.isPreflight(exchange.getRequestMethod(), headers)) {
                answerPreflight(exchange, headers, current);
                return;
            }

            RequestGuard.Refusal refusal = RequestGuard.check(exchange.getRequestMethod(), headers, current);
            addCorsHeaders(exchange, headers, current);
            if (refusal != null) {
                sendRefusal(exchange, refusal);
                return;
            }

            byte[] body = readBody(exchange);
            if (body == null) {
                sendRefusal(exchange, new RequestGuard.Refusal(PAYLOAD_TOO_LARGE, "Body exceeds 4 MB"));
                return;
            }

            String text = decodeUtf8(body);
            if (text == null) {
                sendJson(exchange,
                         Reply.error(null,
                                     ErrorCode.PARSE_ERROR,
                                     "Parse error: the body is not UTF-8",
                                     null,
                                     Reply.BAD_REQUEST));
                return;
            }

            Incoming incoming = MessageParser.parse(text);
            switch (incoming) {
                case Incoming.Rejected(var reply) -> sendJson(exchange, reply);
                case Incoming.Notification notification -> acceptNotification(exchange, notification, headers);
                case Incoming.Request(var request) -> handleRequest(exchange, request, headers);
            }
        }
        catch (IOException _) {
            // The client went away, nothing to answer.
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
        catch (Throwable e) {
            this.errorLog.accept(e);
            sendInternalError(exchange);
        }
        finally {
            exchange.close();
        }
    }

    private static void answerPreflight(HttpExchange exchange,
                                        HeaderLookup headers,
                                        TransportConfig config) throws IOException {
        RequestGuard.Refusal refusal = RequestGuard.checkPreflight(headers, config);
        if (refusal != null) {
            sendRefusal(exchange, refusal);
            return;
        }

        addCorsHeaders(exchange, headers, config);
        exchange.sendResponseHeaders(NO_CONTENT, NO_BODY);
    }

    /// Adds the CORS headers when the request comes from an allowed browser origin.
    private static void addCorsHeaders(HttpExchange exchange, //
                                       HeaderLookup headers,
                                       TransportConfig config) {
        String origin = headers.get("Origin");
        if (origin == null || config.allowedOrigins().contains(origin.toLowerCase(Locale.ROOT)) == false) {
            return;
        }

        Headers responseHeaders = exchange.getResponseHeaders();
        RequestGuard.corsHeaders(origin).forEach(responseHeaders::set);
    }

    private static void acceptNotification(HttpExchange exchange,
                                           Incoming.Notification notification,
                                           HeaderLookup headers) throws IOException {
        String mismatch = HeaderValidation.mismatch(notification.method(), headers);
        if (mismatch != null) {
            Reply reply = Reply.error(null, //
                                      ErrorCode.HEADER_MISMATCH,
                                      mismatch,
                                      null,
                                      Reply.BAD_REQUEST);
            sendJson(exchange, reply);
            return;
        }

        exchange.sendResponseHeaders(ACCEPTED, NO_BODY);
    }

    private void handleRequest(HttpExchange exchange, //
                               McpRequest request,
                               HeaderLookup headers) throws IOException, InterruptedException {
        String mismatch = HeaderValidation.mismatch(request, headers);
        if (mismatch != null) {
            Reply reply = Reply.error(request.id(), //
                                      ErrorCode.HEADER_MISMATCH,
                                      mismatch,
                                      null,
                                      Reply.BAD_REQUEST);
            sendJson(exchange, reply);
            return;
        }

        if (STREAMED_METHOD.equals(request.method())) {
            stream(exchange, request);
            return;
        }

        CallContext context = CallContext.of(request.meta(), //
                                             _ -> {
                                             },
                                             () -> false,
                                             remoteAddress(exchange));
        sendJson(exchange, this.server.handle(request, context));
    }

    private void stream(HttpExchange exchange, //
                        McpRequest request) throws IOException, InterruptedException {
        Headers responseHeaders = exchange.getResponseHeaders();
        responseHeaders.set("Content-Type", EVENT_STREAM);
        responseHeaders.set("Cache-Control", "no-cache");
        responseHeaders.set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(Reply.OK, CHUNKED);

        try (EventStream events = new EventStream(exchange.getResponseBody(), //
                                                  this.config.keepAliveInterval(),
                                                  this.writers)) {
            ScheduledFuture<?> watch = watch(events);

            try {
                CallContext context = CallContext.of(request.meta(), //
                                                     events::send,
                                                     events::isBroken,
                                                     remoteAddress(exchange));
                Reply reply = this.server.handle(request, context);
                events.finish(reply.body());
            }
            finally {
                if (watch != null) {
                    watch.cancel(false);
                }
            }
        }
    }

    /// The IP address the request came from, absent when the connection does not tell.
    private static @Nullable String remoteAddress(HttpExchange exchange) {
        InetSocketAddress remote = exchange.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return null;
        }

        return remote.getAddress().getHostAddress();
    }

    /// Checks the stream for a stalled write every second. Absent when the transport is closing.
    private @Nullable ScheduledFuture<?> watch(EventStream events) {
        try {
            return this.watchdog.scheduleAtFixedRate(() -> events.checkStalled(STALL_LIMIT), //
                                                     1,
                                                     1,
                                                     TimeUnit.SECONDS);
        }
        catch (RejectedExecutionException _) {
            return null;
        }
    }

    /// The body as text, or absent when it is not valid UTF-8.
    static @Nullable String decodeUtf8(byte[] body) {
        try {
            return StandardCharsets.UTF_8.newDecoder() //
                                         .onMalformedInput(CodingErrorAction.REPORT) //
                                         .onUnmappableCharacter(CodingErrorAction.REPORT) //
                                         .decode(ByteBuffer.wrap(body)).toString();
        }
        catch (CharacterCodingException _) {
            return null;
        }
    }

    /// The body, or absent when it exceeds [#MAX_BODY_BYTES].
    private static byte @Nullable [] readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                return null;
            }

            return body;
        }
    }

    private static void sendRefusal(HttpExchange exchange, //
                                    RequestGuard.Refusal refusal) throws IOException {
        Headers responseHeaders = exchange.getResponseHeaders();
        if (refusal.status() == RequestGuard.UNAUTHORIZED) {
            responseHeaders.set("WWW-Authenticate", "Bearer");
        }

        if (refusal.status() == RequestGuard.METHOD_NOT_ALLOWED) {
            responseHeaders.set("Allow", "POST");
        }

        Reply reply = Reply.error(null, //
                                  ErrorCode.INVALID_REQUEST,
                                  refusal.message(),
                                  null,
                                  refusal.status());
        sendJson(exchange, reply);
    }

    private static void sendJson(HttpExchange exchange, Reply reply) throws IOException {
        byte[] bytes = reply.body().toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.httpStatus(), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /// Answers 500 when the response has not started yet. Otherwise the connection just closes.
    private static void sendInternalError(HttpExchange exchange) {
        if (exchange.getResponseCode() != -1) {
            return;
        }

        Reply reply = Reply.error(null, //
                                  ErrorCode.INTERNAL_ERROR,
                                  "Internal error",
                                  null,
                                  INTERNAL_SERVER_ERROR);
        try {
            sendJson(exchange, reply);
        }
        catch (IOException _) {
            // The client went away
        }
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
