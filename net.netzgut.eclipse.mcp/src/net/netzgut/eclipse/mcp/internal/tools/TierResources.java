package net.netzgut.eclipse.mcp.internal.tools;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// Resources that exist only while their permission tier is enabled, checked on every request.
///
/// With the tier off, both lists are empty and every read answers "not found", as for an
/// unknown URI.
@NullMarked
public final class TierResources implements ResourceCatalog {

    private final ResourceCatalog     resources;
    private final Tier                tier;
    private final Supplier<Set<Tier>> enabledTiers;

    /// @param resources the resources while the tier is on
    /// @param tier the tier of the tools the resources mirror
    /// @param enabledTiers asked on every request
    public TierResources(ResourceCatalog resources, //
                         Tier tier,
                         Supplier<Set<Tier>> enabledTiers) {
        this.resources = resources;
        this.tier = tier;
        this.enabledTiers = enabledTiers;
    }

    @Override
    public List<Resource> resources() {
        if (enabled() == false) {
            return List.of();
        }
        return this.resources.resources();
    }

    @Override
    public List<Template> templates() {
        if (enabled() == false) {
            return List.of();
        }
        return this.resources.templates();
    }

    @Override
    public @Nullable Contents read(String uri) {
        if (enabled() == false) {
            return null;
        }
        return this.resources.read(uri);
    }

    private boolean enabled() {
        return this.enabledTiers.get().contains(this.tier);
    }
}
