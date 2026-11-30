package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class ProblemBaselinesTest {

    @Test
    void shouldFindAStoredBaseline() {
        // ARRANGE
        ProblemBaselines baselines = new ProblemBaselines(counting());

        // ACT
        ProblemBaseline stored = baselines.add("/p", 1, Map.of());

        // ASSERT
        ProblemBaseline found = baselines.find(stored.id());
        assertNotNull(found);
        assertEquals("/p", found.scope());
        assertEquals(1, found.minimum());
    }

    @Test
    void shouldDropTheOldestBeyondTheCapacity() {
        // ARRANGE
        ProblemBaselines baselines = new ProblemBaselines(counting());
        String first = baselines.add("/p", 1, Map.of()).id();

        // ACT
        for (int i = 0; i < ProblemBaselines.CAPACITY; i++) {
            baselines.add("/p", 1, Map.of());
        }

        // ASSERT
        assertNull(baselines.find(first));
        assertNotNull(baselines.find("b2"));
    }

    @Test
    void shouldNotFindAnUnknownId() {
        // ARRANGE
        ProblemBaselines baselines = new ProblemBaselines(counting());

        // ACT & ASSERT
        assertNull(baselines.find("nothing"));
    }

    @Test
    void shouldDrawAnotherIdWhenOneIsTaken() {
        // ARRANGE
        Iterator<String> ids = List.of("same", "same", "other").iterator();
        ProblemBaselines baselines = new ProblemBaselines(ids::next);
        String first = baselines.add("/p", 1, Map.of()).id();

        // ACT
        String second = baselines.add("/p", 1, Map.of()).id();

        // ASSERT
        assertNotEquals(first, second);
        assertEquals("other", second);
    }

    @Test
    void shouldCreateRandomIdsOfEightCharacters() {
        // ARRANGE
        ProblemBaselines baselines = new ProblemBaselines();

        // ACT
        String id = baselines.add("/p", 1, Map.of()).id();

        // ASSERT
        assertEquals(8, id.length());
    }

    private static Supplier<String> counting() {
        AtomicInteger next = new AtomicInteger(1);
        return () -> "b" + next.getAndIncrement();
    }
}
