package net.netzgut.eclipse.mcp.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

/// The action on a tier switched off.
@NullMarked
class TierWatchTest {

    private final Set<Tier>     tiers = EnumSet.of(Tier.READ, Tier.DEBUG);
    private final AtomicInteger runs  = new AtomicInteger();
    private final TierWatch     watch = new TierWatch(Tier.DEBUG, () -> Set.copyOf(this.tiers), this.runs::incrementAndGet);

    @Test
    void shouldRunWhenTheTierIsSwitchedOff() {
        // ARRANGE
        this.tiers.remove(Tier.DEBUG);

        // ACT
        this.watch.changed();

        // ASSERT
        assertEquals(1, this.runs.get());
    }

    @Test
    void shouldRunOnceForOneSwitchOff() {
        // ARRANGE
        this.tiers.remove(Tier.DEBUG);
        this.watch.changed();

        // ACT
        this.watch.changed();

        // ASSERT
        assertEquals(1, this.runs.get());
    }

    @Test
    void shouldNotRunForAnotherTierOrASwitchOn() {
        // ARRANGE
        this.tiers.remove(Tier.READ);
        this.watch.changed();
        this.tiers.remove(Tier.DEBUG);
        this.watch.changed();
        this.tiers.add(Tier.DEBUG);

        // ACT
        this.watch.changed();

        // ASSERT
        assertEquals(1, this.runs.get());
    }
}
