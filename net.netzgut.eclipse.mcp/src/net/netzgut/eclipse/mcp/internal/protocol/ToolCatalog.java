package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.List;

import org.jspecify.annotations.NullMarked;

/// The tools currently offered.
///
/// Asked on every request, so a change such as a disabled permission tier takes effect at once. The order must be stable
/// while the set does not change. Names must be unique.
@NullMarked
@FunctionalInterface
public interface ToolCatalog {

    List<Tool> tools();
}
