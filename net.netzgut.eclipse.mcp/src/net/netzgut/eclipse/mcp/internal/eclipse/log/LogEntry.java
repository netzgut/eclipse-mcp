package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// One entry of the Eclipse error log, with its child entries.
///
/// @param time the local time the entry was written, absent when the header held none
/// @param severity the severity, from the `IStatus` value in the header
/// @param plugin the id of the plug-in that wrote the entry
/// @param code the plug-in specific status code
/// @param message the message, its lines joined by line breaks
/// @param stack the lines of the stack trace, empty without one
/// @param children the child entries, from `!SUBENTRY` lines
@NullMarked
public record LogEntry(@Nullable LocalDateTime time,
                       Severity severity,
                       String plugin,
                       int code,
                       String message,
                       List<String> stack,
                       List<LogEntry> children) {

    public LogEntry {
        stack = List.copyOf(stack);
        children = List.copyOf(children);
    }

    /// The severity of an entry. Ordered from the lowest.
    public enum Severity {
        INFO,
        WARNING,
        ERROR;

        /// The severity of an `IStatus` value: 4 is an error, 2 a warning, anything else info.
        public static Severity of(int status) {
            return switch (status) {
                case 4 -> ERROR;
                case 2 -> WARNING;
                default -> INFO;
            };
        }

        /// The name in lower case, as tools take and return it.
        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// A copy with `change` applied to every message and stack line, the children's included.
    public LogEntry mapText(UnaryOperator<String> change) {
        return new LogEntry(this.time,
                            this.severity,
                            this.plugin,
                            this.code,
                            change.apply(this.message),
                            this.stack.stream().map(change).toList(),
                            this.children.stream().map(child -> child.mapText(change)).toList());
    }

    /// A copy whose stack traces, the children's included, keep at most `frames` frames per throwable.
    public LogEntry cutStacks(int frames) {
        return new LogEntry(this.time,
                            this.severity,
                            this.plugin,
                            this.code,
                            this.message,
                            StackCut.cut(this.stack, frames),
                            this.children.stream().map(child -> child.cutStacks(frames)).toList());
    }
}
