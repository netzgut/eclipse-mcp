package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// What a running request can see of its caller: the request's `_meta`, its remote address, progress reporting and
/// cancellation.
@NullMarked
public interface CallContext {

    /// The per-request protocol fields.
    RequestMeta meta();

    /// Reports progress to the client.
    ///
    /// Sends nothing when the request carried no progress token. Drops a value that does not exceed the last one sent,
    /// because progress must increase.
    ///
    /// @param progress the work done so far
    /// @param total the total work, absent when unknown
    /// @param message a short human-readable status, absent when there is none
    void progress(double progress, //
                  @Nullable Double total,
                  @Nullable String message);

    /// Whether the client gave up on the request. A tool checks this between steps and stops early.
    boolean isCancelled();

    /// The address the request came from, such as `172.17.0.2`. Absent when the transport did not tell.
    default @Nullable String remoteAddress() {
        return null;
    }

    /// A context that hands progress notifications to `sink` as complete JSON-RPC notifications.
    ///
    /// @param meta the request's `_meta`
    /// @param sink receives each `notifications/progress` message; the transport writes it to the stream
    /// @param cancelled answers whether the client gave up
    static CallContext of(RequestMeta meta, //
                          Consumer<JsonObject> sink,
                          BooleanSupplier cancelled) {
        return of(meta, sink, cancelled, null);
    }

    /// The same, for a request from a known address.
    ///
    /// @param remoteAddress the address the request came from, absent when unknown
    static CallContext of(RequestMeta meta,
                          Consumer<JsonObject> sink,
                          BooleanSupplier cancelled,
                          @Nullable String remoteAddress) {
        return new StreamingCallContext(meta, //
                                        sink,
                                        cancelled,
                                        remoteAddress);
    }
}
