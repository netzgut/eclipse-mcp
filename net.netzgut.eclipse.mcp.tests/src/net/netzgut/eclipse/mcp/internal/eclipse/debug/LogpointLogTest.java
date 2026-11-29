package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@NullMarked
class LogpointLogTest {

    @Nested
    class WithoutOffset {

        @Test
        void shouldReturnTheLastHits() {
            // ARRANGE
            LogpointLog log = logOf(5);

            // ACT
            LogpointLog.Slice slice = log.read(null, 2, _ -> true);

            // ASSERT
            assertEquals(List.of("3", "4"), texts(slice));
            assertEquals(5, slice.nextSequence());
            assertFalse(slice.more());
        }

        @Test
        void shouldReturnOnlyMatchingHits() {
            // ARRANGE
            LogpointLog log = new LogpointLog();
            log.add(Instant.EPOCH, "L1", "B1", "main", "a", null);
            log.add(Instant.EPOCH, "L2", "B1", "main", "b", null);
            log.add(Instant.EPOCH, "L1", "B2", "main", "c", null);

            // ACT
            LogpointLog.Slice slice = log.read(null, 10, entry -> entry.launch().equals("L1"));

            // ASSERT
            assertEquals(List.of("a", "c"), texts(slice));
        }
    }

    @Nested
    class WithOffset {

        @Test
        void shouldContinueAfterTheLastReturnedHit() {
            // ARRANGE
            LogpointLog log = logOf(5);

            // ACT
            LogpointLog.Slice slice = log.read(1L, 2, _ -> true);

            // ASSERT
            assertEquals(List.of("1", "2"), texts(slice));
            assertEquals(3, slice.nextSequence());
            assertTrue(slice.more());
        }

        @Test
        void shouldContinueAtTheEndWhenNothingMoreFollows() {
            // ARRANGE
            LogpointLog log = logOf(3);

            // ACT
            LogpointLog.Slice slice = log.read(3L, 10, _ -> true);

            // ASSERT
            assertEquals(List.of(), texts(slice));
            assertEquals(3, slice.nextSequence());
            assertFalse(slice.more());
        }

        @Test
        void shouldSayThatEvictedHitsAreLost() {
            // ARRANGE
            LogpointLog log = new LogpointLog(2);
            for (int i = 0; i < 4; i++) {
                log.add(Instant.EPOCH, "L1", "B1", "main", Integer.toString(i), null);
            }

            // ACT
            LogpointLog.Slice slice = log.read(0L, 10, _ -> true);

            // ASSERT
            assertEquals(List.of("2", "3"), texts(slice));
            assertTrue(slice.lostBefore());
        }
    }

    private static LogpointLog logOf(int hits) {
        LogpointLog log = new LogpointLog();
        for (int i = 0; i < hits; i++) {
            log.add(Instant.EPOCH, "L1", "B1", "main", Integer.toString(i), null);
        }

        return log;
    }

    private static List<String> texts(LogpointLog.Slice slice) {
        return slice.entries() //
                    .stream()
                    .map(entry -> String.valueOf(entry.text()))
                    .toList();
    }
}
