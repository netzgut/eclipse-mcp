package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class DeadlocksTest {

    @Test
    void shouldFindNoCycleInAChainOfWaits() {
        // ARRANGE: 1 waits for 2, which waits for 3, which waits for nothing
        Map<Long, Long> waitsFor = Map.of(1L, 100L, 2L, 200L);
        Map<Long, Long> owners = Map.of(100L, 2L, 200L, 3L);

        // ACT
        List<Deadlocks.Cycle> cycles = Deadlocks.find(waitsFor, owners);

        // ASSERT
        assertEquals(List.of(), cycles);
    }

    @Test
    void shouldFindACycleOfTwo() {
        // ARRANGE
        Map<Long, Long> waitsFor = Map.of(7L, 100L, 3L, 200L);
        Map<Long, Long> owners = Map.of(100L, 3L, 200L, 7L);

        // ACT
        List<Deadlocks.Cycle> cycles = Deadlocks.find(waitsFor, owners);

        // ASSERT
        assertEquals(List.of(new Deadlocks.Cycle(List.of(3L, 7L), List.of(200L, 100L))), cycles);
    }

    @Test
    void shouldFindACycleOfThreeStartingAtItsLowestThread() {
        // ARRANGE: 5 waits for 2, 2 for 9, 9 for 5
        Map<Long, Long> waitsFor = Map.of(5L, 50L, 2L, 20L, 9L, 90L);
        Map<Long, Long> owners = Map.of(50L, 2L, 20L, 9L, 90L, 5L);

        // ACT
        List<Deadlocks.Cycle> cycles = Deadlocks.find(waitsFor, owners);

        // ASSERT
        assertEquals(List.of(new Deadlocks.Cycle(List.of(2L, 9L, 5L), List.of(20L, 90L, 50L))), cycles);
    }

    @Test
    void shouldLeaveOutAThreadThatWaitsOnACycleWithoutBeingInIt() {
        // ARRANGE: 1 waits for 4, and 4 and 6 wait for each other
        Map<Long, Long> waitsFor = Map.of(1L, 40L, 4L, 60L, 6L, 40L);
        Map<Long, Long> owners = Map.of(40L, 4L, 60L, 6L);

        // ACT
        List<Deadlocks.Cycle> cycles = Deadlocks.find(waitsFor, owners);

        // ASSERT
        assertEquals(List.of(new Deadlocks.Cycle(List.of(4L, 6L), List.of(60L, 40L))), cycles);
    }

    @Test
    void shouldFindTwoSeparateCycles() {
        // ARRANGE
        Map<Long, Long> waitsFor = Map.of(1L, 10L, 2L, 20L, 3L, 30L, 4L, 40L);
        Map<Long, Long> owners = Map.of(10L, 2L, 20L, 1L, 30L, 4L, 40L, 3L);

        // ACT
        List<Deadlocks.Cycle> cycles = Deadlocks.find(waitsFor, owners);

        // ASSERT
        assertEquals(List.of(new Deadlocks.Cycle(List.of(1L, 2L), List.of(10L, 20L)),
                             new Deadlocks.Cycle(List.of(3L, 4L), List.of(30L, 40L))),
                     cycles);
    }
}
