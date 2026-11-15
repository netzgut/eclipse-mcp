package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.netzgut.eclipse.mcp.internal.ServerController;

@NullMarked
class StatusTextTest {

    private static final ServerController.Status RUNNING =
        new ServerController.Status.Running("http://127.0.0.1:5189/mcp", 5189);

    @Test
    void shouldShowThePortAndTheLatestClient() {
        assertEquals("MCP :5189 · claude-code", StatusText.label(RUNNING, List.of("claude-code 2.1.316", "other 1")));
    }

    @Test
    void shouldShowThePortAlone() {
        assertEquals("MCP :5189", StatusText.label(RUNNING, List.of()));
    }

    @Test
    void shouldShowAFailure() {
        // ARRANGE
        ServerController.Status failed = new ServerController.Status.Failed("Port 5189 is taken");

        // ACT
        String tooltip = StatusText.tooltip(failed, List.of());

        // ASSERT
        assertEquals("MCP failed", StatusText.label(failed, List.of()));
        assertTrue(tooltip.startsWith("MCP server failed: Port 5189 is taken"), tooltip);
    }

    @ParameterizedTest
    @CsvSource({ "42,42 ms", "9999,9999 ms", "12345,12.3 s" })
    void shouldFormatDurations(long millis, String expected) {
        assertEquals(expected, StatusText.duration(Duration.ofMillis(millis)));
    }

    @Test
    void shouldWriteADecimalPointInEveryLocale() {
        // ARRANGE
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.GERMANY);

        try {
            // ACT
            String duration = StatusText.duration(Duration.ofMillis(12_345));

            // ASSERT
            assertEquals("12.3 s", duration);
        }
        finally {
            Locale.setDefault(before);
        }
    }
}
