package net.netzgut.eclipse.mcp.internal.ui;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.ServerController;
import net.netzgut.eclipse.mcp.internal.activity.ActivityLog;
import net.netzgut.eclipse.mcp.internal.protocol.Exchange;

/// The texts of the status bar item and the activity view, as pure functions.
@NullMarked
final class StatusText {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private StatusText() {
        // Static functions only
    }

    /// The status bar text, such as `MCP :5189 · claude-code`.
    static String label(ServerController.Status status, List<String> clients) {
        return switch (status) {
            case ServerController.Status.Stopped _ -> "MCP off";
            case ServerController.Status.Failed _ -> "MCP failed";
            case ServerController.Status.Running running when clients.isEmpty() -> "MCP :" + running.port();
            case ServerController.Status.Running running -> "MCP :%d · %s".formatted(running.port(),
                                                                                     clientName(clients.getFirst()));
        };
    }

    /// The status bar tooltip: the state, the URL or the error, and the recent clients.
    static String tooltip(ServerController.Status status, List<String> clients) {
        String state = switch (status) {
            case ServerController.Status.Stopped _ -> "MCP server is off in this workspace.";
            case ServerController.Status.Failed(var message) -> "MCP server failed: " + message;
            case ServerController.Status.Running running -> "MCP server running at " + running.url();
        };
        String recent = "No client in the last %d minutes.".formatted(ActivityLog.RECENT.toMinutes());
        if (clients.isEmpty() == false) {
            recent = "Recent clients: " + String.join(", ", clients);
        }
        return state + "\n" + recent + "\nClick to open the MCP Activity view.";
    }

    /// A client's name without its version: `claude-code 2.1.316` becomes `claude-code`.
    static String clientName(String client) {
        int space = client.lastIndexOf(' ');
        if (space <= 0 || client.equals("unknown client")) {
            return client;
        }
        return client.substring(0, space);
    }

    /// The local time of a call, such as `14:03:27`.
    static String time(Instant instant, ZoneId zone) {
        return TIME.format(instant.atZone(zone));
    }

    /// A duration in milliseconds below ten seconds, in seconds above.
    static String duration(Duration duration) {
        long millis = duration.toMillis();
        if (millis < 10_000) {
            return millis + " ms";
        }
        return String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    }

    static String outcome(Exchange.Outcome outcome) {
        return switch (outcome) {
            case OK -> "ok";
            case TOOL_ERROR -> "tool error";
            case ERROR -> "error";
        };
    }
}
