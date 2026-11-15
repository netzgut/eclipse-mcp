package net.netzgut.eclipse.mcp.internal.tools;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// A tool that belongs to a permission tier. [ToolRegistry] lists it only while its tier
/// is enabled.
@NullMarked
public interface TierTool extends Tool {

    Tier tier();
}
