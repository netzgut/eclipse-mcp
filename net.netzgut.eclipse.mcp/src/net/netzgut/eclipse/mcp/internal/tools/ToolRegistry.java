package net.netzgut.eclipse.mcp.internal.tools;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolCatalog;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// The tools of the server, filtered by the enabled permission tiers on every request.
///
/// The order is the registration order, so `tools/list` stays stable while the tiers do not change.
@NullMarked
public final class ToolRegistry implements ToolCatalog {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    private final List<TierTool>      tools;
    private final Supplier<Set<Tier>> enabledTiers;

    /// @param tools every tool, in listing order
    /// @param enabledTiers asked on every request
    /// @throws IllegalArgumentException for a duplicate name or one outside the `verb_noun` form
    public ToolRegistry(List<TierTool> tools, Supplier<Set<Tier>> enabledTiers) {
        Set<String> names = new HashSet<>();
        for (TierTool tool : tools) {
            String name = tool.definition().name();
            if (NAME.matcher(name).matches() == false) {
                throw new IllegalArgumentException("Tool name must be lower-case snake case: " + name);
            }

            if (names.add(name) == false) {
                throw new IllegalArgumentException("Duplicate tool name: " + name);
            }
        }

        this.tools = List.copyOf(tools);
        this.enabledTiers = enabledTiers;
    }

    @Override
    public List<Tool> tools() {
        Set<Tier> enabled = this.enabledTiers.get();
        return this.tools.stream() //
                         .filter(tool -> enabled.contains(tool.tier())) //
                         .map(Tool.class::cast) //
                         .toList();
    }
}
