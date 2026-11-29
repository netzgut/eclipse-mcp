package net.netzgut.eclipse.mcp.internal.settings;

import java.util.Set;
import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;

/// Runs an action when a tier goes from on to off, such as the cleanup of what the agent left behind in the debugger.
@NullMarked
public final class TierWatch {

    private final Tier              tier;
    private final Supplier<Set<Tier>> tiers;
    private final Runnable          switchedOff;
    private boolean                 on;

    /// @param tiers the tiers as they are now, read at once and on each [#changed]
    public TierWatch(Tier tier, //
                     Supplier<Set<Tier>> tiers,
                     Runnable switchedOff) {
        this.tier = tier;
        this.tiers = tiers;
        this.switchedOff = switchedOff;
        this.on = tiers.get().contains(tier);
    }

    /// Reads the tiers again, and runs the action when the tier was on and is off now.
    public void changed() {
        boolean now = this.tiers.get().contains(this.tier);
        boolean wasOn;
        synchronized (this) {
            wasOn = this.on;
            this.on = now;
        }

        if (wasOn && now == false) {
            this.switchedOff.run();
        }
    }
}
