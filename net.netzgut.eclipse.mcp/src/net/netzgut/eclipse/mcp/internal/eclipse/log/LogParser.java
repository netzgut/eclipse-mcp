package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Turns the text of an Eclipse log file into its entries.
///
/// An entry starts with `!ENTRY`, a child with `!SUBENTRY`. `!SESSION` blocks are skipped, because they hold the
/// command line and the system properties. Lines before the first entry are skipped, so a file read from the middle
/// works. A line the parser does not understand is added to the message or stack before it. The parser never throws.
@NullMarked
public final class LogParser {

    private static final String ENTRY    = "!ENTRY ";
    private static final String SUBENTRY = "!SUBENTRY ";
    private static final String SESSION  = "!SESSION";
    private static final String MESSAGE  = "!MESSAGE";
    private static final String STACK    = "!STACK";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private LogParser() {
    }

    /// The entries of `text`, oldest first.
    public static List<LogEntry> parse(String text) {
        List<LogEntry> entries = new ArrayList<>();
        @Nullable Builder top = null;
        @Nullable Builder current = null;
        List<Builder> path = new ArrayList<>();
        boolean skipping = true;
        boolean inStack = false;

        for (String line : text.lines().toList()) {
            if (line.startsWith(ENTRY)) {
                if (top != null) {
                    entries.add(top.build());
                }

                top = header(line.substring(ENTRY.length()), false);
                current = top;
                path.clear();
                path.add(top);
                skipping = false;
                inStack = false;
            }
            else if (line.startsWith(SESSION)) {
                if (top != null) {
                    entries.add(top.build());
                }

                top = null;
                current = null;
                path.clear();
                skipping = true;
                inStack = false;
            }
            else if (skipping || current == null) {
                continue;
            }
            else if (line.startsWith(SUBENTRY)) {
                Builder child = header(line.substring(SUBENTRY.length()), true);
                int depth = Math.clamp(child.depth, 1, path.size());
                while (path.size() > depth) {
                    path.removeLast();
                }

                path.getLast().children.add(child);
                path.add(child);
                current = child;
                inStack = false;
            }
            else if (line.startsWith(MESSAGE)) {
                current.message(line.substring(MESSAGE.length()).strip());
                inStack = false;
            }
            else if (line.startsWith(STACK)) {
                inStack = true;
            }
            else if (line.isBlank()) {
                inStack = false;
            }
            else if (inStack) {
                current.stack.add(line);
            }
            else {
                current.message(line);
            }
        }

        if (top != null) {
            entries.add(top.build());
        }

        return entries;
    }

    /// An entry from the rest of its header line: `plugin severity code date time`, with a leading depth for a child.
    private static Builder header(String rest, //
                                  boolean child) {
        String[] parts = rest.strip().split("\\s+", child ? 5 : 4);
        int index = 0;
        Builder builder = new Builder();
        if (child) {
            builder.depth = number(part(parts, index++), 1);
        }

        builder.plugin = part(parts, index++);
        builder.severity = LogEntry.Severity.of(number(part(parts, index++), 0));
        builder.code = number(part(parts, index++), 0);
        builder.time = time(part(parts, index));
        return builder;
    }

    private static String part(String[] parts, //
                               int index) {
        return index < parts.length ? parts[index] : "";
    }

    private static int number(String text, //
                              int fallback) {
        try {
            return Integer.parseInt(text);
        }
        catch (NumberFormatException _) {
            return fallback;
        }
    }

    private static @Nullable LocalDateTime time(String text) {
        try {
            return LocalDateTime.parse(text.strip(), TIME);
        }
        catch (DateTimeParseException _) {
            return null;
        }
    }

    private static final class Builder {

        private int                    depth;
        private String                 plugin   = "";
        private LogEntry.Severity      severity = LogEntry.Severity.INFO;
        private int                    code;
        private @Nullable LocalDateTime time;
        private final StringBuilder    message  = new StringBuilder();
        private final List<String>     stack    = new ArrayList<>();
        private final List<Builder>    children = new ArrayList<>();

        private void message(String line) {
            if (this.message.isEmpty() == false) {
                this.message.append('\n');
            }

            this.message.append(line);
        }

        private LogEntry build() {
            return new LogEntry(this.time,
                                this.severity,
                                this.plugin,
                                this.code,
                                this.message.toString(),
                                this.stack,
                                this.children.stream().map(Builder::build).toList());
        }
    }
}
