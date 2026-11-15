package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.activity.ActivityLog;
import net.netzgut.eclipse.mcp.internal.protocol.Exchange;

@NullMarked
class ActivityColumnsTest {

    private static final ActivityLog.Call CALL = new ActivityLog.Call(Instant.parse("2026-11-14T09:30:05Z"),
                                                                      "claude-code 2.1",
                                                                      "get_outline",
                                                                      "{\"path\":\"/p/A.java\"}",
                                                                      Duration.ofMillis(42),
                                                                      Exchange.Outcome.OK,
                                                                      "Outline of A.java");

    @Test
    void shouldCopyRowsUnderTheColumnTitles() {
        // ACT
        String copied = ActivityColumns.rows(List.of(CALL), ZoneOffset.UTC);

        // ASSERT
        List<String> lines = copied.lines().toList();
        assertEquals(List.of("Time\tClient\tTool\tArguments\tDuration\tOutcome\tResult",
                             String.join("\t",
                                         "09:30:05",
                                         "claude-code 2.1",
                                         "get_outline",
                                         "{\"path\":\"/p/A.java\"}",
                                         StatusText.duration(Duration.ofMillis(42)),
                                         StatusText.outcome(Exchange.Outcome.OK),
                                         "Outline of A.java")),
                     lines);
    }

    @Test
    void shouldTurnTabsAndLineBreaksInAValueIntoSpaces() {
        // ARRANGE
        ActivityLog.Call call = new ActivityLog.Call(CALL.time(),
                                                     CALL.client(),
                                                     CALL.tool(),
                                                     CALL.arguments(),
                                                     CALL.duration(),
                                                     Exchange.Outcome.TOOL_ERROR,
                                                     "a\tb\r\nc");

        // ACT
        String copied = ActivityColumns.rows(List.of(call), ZoneOffset.UTC);

        // ASSERT
        assertEquals("a b c", copied.lines().toList().getLast().split("\t")[6]);
    }

    @Test
    void shouldCopyOneValuePerLine() {
        // ARRANGE
        ActivityLog.Call other = new ActivityLog.Call(CALL.time(),
                                                      CALL.client(),
                                                      "list_projects",
                                                      "{}",
                                                      CALL.duration(),
                                                      CALL.outcome(),
                                                      CALL.summary());

        // ACT
        String copied = ActivityColumns.values(List.of(CALL, other), ActivityLog.Call::arguments);

        // ASSERT
        assertEquals("{\"path\":\"/p/A.java\"}\n{}", copied);
    }
}
