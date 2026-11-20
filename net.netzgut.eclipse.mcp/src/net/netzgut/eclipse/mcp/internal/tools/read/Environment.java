package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// What the tools need from the plugin: the current settings, the launch registry, the debug support and the server
/// version.
///
/// @param settings read on every call, so a changed preference takes effect at once
@NullMarked
public record Environment(Supplier<Settings> settings,
                          LaunchRegistry launches,
                          Debugger debugger,
                          String serverVersion) {

    /// A path context for one call, with the configured mappings.
    public PathContext paths() {
        return PathContext.forWorkspace(this.settings.get().pathMappings());
    }

    /// Whether a call may build when "Build Automatically" is off: only while the build and test tier is on.
    public Freshness.Build build() {
        if (this.settings.get().tiers().contains(Tier.BUILD)) {
            return Freshness.Build.ALLOWED;
        }

        return Freshness.Build.NOT_ALLOWED;
    }
}
