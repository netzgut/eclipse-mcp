package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// One parameter of a changed signature, in its new place.
@NullMarked
public sealed interface NewParameter {

    /// An old parameter that stays.
    ///
    /// @param index its position in the old signature, from 0
    /// @param name its new name, or `null` to keep the name
    /// @param type its new type, or `null` to keep the type
    record Kept(int index, @Nullable String name, @Nullable String type) implements NewParameter {}

    /// A new parameter.
    ///
    /// @param defaultValue the expression every caller passes
    record Added(String type, String name, String defaultValue) implements NewParameter {}
}
