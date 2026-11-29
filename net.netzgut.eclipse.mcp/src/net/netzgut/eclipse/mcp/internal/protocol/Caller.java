package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Who sent a request, as far as the server can tell.
///
/// The name and version are what the client declared in `clientInfo`. Any client can declare any name.
///
/// @param name the client's name, [#UNNAMED] when it declared none
/// @param version the client's version, absent when it declared none
/// @param remoteAddress the address the request came from, absent when the transport did not tell
@NullMarked
public record Caller(String name,
                     @Nullable String version,
                     @Nullable String remoteAddress) {

    /// The name of every client that declared no name.
    public static final String UNNAMED = "unnamed";

    /// The caller of a request.
    public static Caller of(CallContext context) {
        Implementation info = context.meta().clientInfo();
        if (info == null || info.name().isBlank()) {
            return new Caller(UNNAMED, null, context.remoteAddress());
        }

        return new Caller(info.name(), info.version(), context.remoteAddress());
    }

    /// Whether the client declared no name.
    public boolean isUnnamed() {
        return this.version == null && UNNAMED.equals(this.name);
    }
}
