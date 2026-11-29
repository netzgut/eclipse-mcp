package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/// The [CallContext] built by [CallContext#of]. Safe for use from several threads.
@NullMarked
final class StreamingCallContext implements CallContext {

    private final RequestMeta          meta;
    private final Consumer<JsonObject> sink;
    private final BooleanSupplier      cancelled;
    private final @Nullable String     remoteAddress;

    private double lastProgress = Double.NEGATIVE_INFINITY;

    StreamingCallContext(RequestMeta meta,
                         Consumer<JsonObject> sink,
                         BooleanSupplier cancelled,
                         @Nullable String remoteAddress) {
        this.meta = meta;
        this.sink = sink;
        this.cancelled = cancelled;
        this.remoteAddress = remoteAddress;
    }

    @Override
    public RequestMeta meta() {
        return this.meta;
    }

    @Override
    public synchronized void progress(double progress, //
                                      @Nullable Double total,
                                      @Nullable String message) {
        JsonPrimitive token = this.meta.progressToken();
        if (token == null || progress <= this.lastProgress) {
            return;
        }

        this.lastProgress = progress;
        this.sink.accept(notification(token, progress, total, message));
    }

    @Override
    public boolean isCancelled() {
        return this.cancelled.getAsBoolean();
    }

    @Override
    public @Nullable String remoteAddress() {
        return this.remoteAddress;
    }

    private static JsonObject notification(JsonPrimitive token,
                                           double progress,
                                           @Nullable Double total,
                                           @Nullable String message) {
        JsonObject params = new JsonObject();
        params.add("progressToken", token);
        params.addProperty("progress", progress);
        if (total != null) {
            params.addProperty("total", total);
        }

        if (message != null) {
            params.addProperty("message", message);
        }

        JsonObject notification = new JsonObject();
        notification.addProperty("jsonrpc", Protocol.JSONRPC_VERSION);
        notification.addProperty("method", "notifications/progress");
        notification.add("params", params);

        return notification;
    }
}
