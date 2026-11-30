package net.netzgut.eclipse.mcp.internal.eclipse.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDateTime;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class LogParserTest {

    @Test
    void shouldParseOneEntry() {
        // ARRANGE
        String text = """
            !ENTRY org.eclipse.m2e.core 4 7 2026-11-30 10:11:12.345
            !MESSAGE Could not resolve dependencies
            """;

        // ACT
        List<LogEntry> entries = LogParser.parse(text);

        // ASSERT
        assertEquals(List.of(new LogEntry(LocalDateTime.of(2026, 11, 30, 10, 11, 12, 345_000_000),
                                          LogEntry.Severity.ERROR,
                                          "org.eclipse.m2e.core",
                                          7,
                                          "Could not resolve dependencies",
                                          List.of(),
                                          List.of())),
                     entries);
    }

    @Test
    void shouldReadAStackUpToTheBlankLine() {
        // ARRANGE
        String text = """
            !ENTRY org.a 4 0 2026-11-30 10:00:00.000
            !MESSAGE boom
            !STACK 0
            java.lang.IllegalStateException: boom
            \tat a.A.one(A.java:1)

            """;

        // ACT
        LogEntry entry = LogParser.parse(text).getFirst();

        // ASSERT
        assertEquals(List.of("java.lang.IllegalStateException: boom", "\tat a.A.one(A.java:1)"), entry.stack());
        assertEquals("boom", entry.message());
    }

    @Test
    void shouldNestSubentriesByDepth() {
        // ARRANGE
        String text = """
            !ENTRY org.a 4 0 2026-11-30 10:00:00.000
            !MESSAGE parent
            !SUBENTRY 1 org.b 4 0 2026-11-30 10:00:00.001
            !MESSAGE child
            !SUBENTRY 2 org.c 2 0 2026-11-30 10:00:00.002
            !MESSAGE grandchild
            !SUBENTRY 1 org.d 1 0 2026-11-30 10:00:00.003
            !MESSAGE second child
            """;

        // ACT
        LogEntry entry = LogParser.parse(text).getFirst();

        // ASSERT
        assertEquals(List.of("child", "second child"), entry.children().stream().map(LogEntry::message).toList());
        LogEntry grandchild = entry.children().getFirst().children().getFirst();
        assertEquals("grandchild", grandchild.message());
        assertEquals(LogEntry.Severity.WARNING, grandchild.severity());
    }

    @Test
    void shouldSkipASessionBlock() {
        // ARRANGE
        String text = """
            !SESSION 2026-11-30 09:00:00.000 ---------------
            eclipse.buildId=4.41.0
            Command-line arguments:  -password hunter2

            !ENTRY org.a 4 0 2026-11-30 10:00:00.000
            !MESSAGE after the session
            """;

        // ACT
        List<LogEntry> entries = LogParser.parse(text);

        // ASSERT
        assertEquals(List.of("after the session"), entries.stream().map(LogEntry::message).toList());
    }

    @Test
    void shouldSkipTextBeforeTheFirstEntry() {
        // ARRANGE
        String text = """
            \tat a.A.cut(A.java:9)

            !ENTRY org.a 2 0 2026-11-30 10:00:00.000
            !MESSAGE whole
            """;

        // ACT
        List<LogEntry> entries = LogParser.parse(text);

        // ASSERT
        assertEquals(List.of("whole"), entries.stream().map(LogEntry::message).toList());
    }

    @Test
    void shouldKeepABrokenHeaderAndAddUnknownLinesToTheMessage() {
        // ARRANGE
        String text = """
            !ENTRY org.a
            !MESSAGE first line
            second line
            """;

        // ACT
        LogEntry entry = LogParser.parse(text).getFirst();

        // ASSERT
        assertEquals("org.a", entry.plugin());
        assertEquals(LogEntry.Severity.INFO, entry.severity());
        assertNull(entry.time());
        assertEquals("first line\nsecond line", entry.message());
    }

    @Test
    void shouldParseAnEmptyText() {
        // ACT
        List<LogEntry> entries = LogParser.parse("");

        // ASSERT
        assertEquals(List.of(), entries);
    }
}
