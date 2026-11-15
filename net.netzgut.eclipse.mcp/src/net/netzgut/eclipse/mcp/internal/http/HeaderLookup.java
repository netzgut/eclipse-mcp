package net.netzgut.eclipse.mcp.internal.http;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Reads a request header by name, case-insensitively. Absent when the request lacks it.
@NullMarked
@FunctionalInterface
public interface HeaderLookup {

    @Nullable
    String get(String name);
}
