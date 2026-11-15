package net.netzgut.eclipse.mcp.internal.settings;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A configured prefix pair: a path below `clientPrefix` on the client is the same path below
/// `hostPrefix` here.
///
/// Example: `/workspace` on the client and `/Users/me/dev/workspace` on the host.
@NullMarked
public record PathMapping(String clientPrefix, String hostPrefix) {

    private static final String SEPARATOR = "=";

    /// Parses `client=host`. Absent for a line without `=` or with an empty side.
    public static @Nullable PathMapping parse(String line) {
        int separator = line.indexOf(SEPARATOR);
        if (separator < 0) {
            return null;
        }

        String client = line.substring(0, separator).trim();
        String host = line.substring(separator + 1).trim();
        if (client.isEmpty() || host.isEmpty()) {
            return null;
        }

        return new PathMapping(client, //
                               host);
    }

    /// The `client=host` form that [#parse] reads.
    public String format() {
        return this.clientPrefix + SEPARATOR + this.hostPrefix;
    }
}
