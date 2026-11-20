package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayDeque;
import java.util.Deque;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The console output of one launch: standard output and error as they arrived, interleaved.
///
/// Keeps the last [#CAPACITY] characters as a ring of chunks, so appending never shifts the kept output. Offsets count
/// every character since the launch started, so an offset stays valid after older output was dropped. A read returns at
/// most [#MAX_RESULT] characters. `\r\n`, `\n` and a lone `\r` each end a line.
@NullMarked
public final class ConsoleBuffer {

    public static final int CAPACITY = 1_000_000;

    /// The most characters one read returns.
    public static final int MAX_RESULT = 100_000;

    /// A part of the output.
    ///
    /// @param text the lines read
    /// @param offset the offset of the first character of `text`
    /// @param nextOffset the offset to continue from
    /// @param lostBefore whether output before `offset` was asked for, or belongs to the lines asked for, but is no
    ///            longer kept
    /// @param more whether output after `nextOffset` exists already
    /// @param capped whether the lines were longer than [#MAX_RESULT] characters and were cut
    public record Slice(String text, //
                        long offset,
                        long nextOffset,
                        boolean lostBefore,
                        boolean more,
                        boolean capped) {
    }

    private final int           capacity;
    private final int           maxResult;
    private final Deque<String> chunks = new ArrayDeque<>();
    private int                 kept;
    private long                dropped;

    public ConsoleBuffer() {
        this(CAPACITY, MAX_RESULT);
    }

    ConsoleBuffer(int capacity, int maxResult) {
        this.capacity = capacity;
        this.maxResult = maxResult;
    }

    public synchronized void append(@Nullable String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }

        String added = chunk;
        if (added.length() > this.capacity) {
            this.dropped += added.length() - this.capacity;
            added = added.substring(added.length() - this.capacity);
        }

        this.chunks.addLast(added);
        this.kept += added.length();
        while (this.kept > this.capacity) {
            String oldest = this.chunks.removeFirst();
            int excess = this.kept - this.capacity;
            if (oldest.length() > excess) {
                this.chunks.addFirst(oldest.substring(excess));
                this.kept -= excess;
                this.dropped += excess;
            }
            else {
                this.kept -= oldest.length();
                this.dropped += oldest.length();
            }
        }
    }

    /// The last `maxLines` lines, or `maxLines` lines from `offset` on.
    public synchronized Slice read(@Nullable Long offset, //
                                   int maxLines) {
        String text = String.join("", this.chunks);
        long end = this.dropped + text.length();

        if (offset == null) {
            int start = tailStart(text, maxLines);
            boolean lost = start == 0 && this.dropped > 0;
            boolean capped = text.length() - start > this.maxResult;
            if (capped) {
                start = text.length() - this.maxResult;
            }

            return new Slice(text.substring(start), //
                             this.dropped + start,
                             end,
                             lost,
                             false,
                             capped);
        }

        boolean lostBefore = offset < this.dropped;
        long from = Math.max(offset, this.dropped);
        if (from >= end) {
            return new Slice("", //
                             end,
                             end,
                             lostBefore,
                             false,
                             false);
        }

        int start = (int) (from - this.dropped);
        int stop = headEnd(text, start, maxLines);
        boolean capped = stop - start > this.maxResult;
        if (capped) {
            stop = start + this.maxResult;
        }

        return new Slice(text.substring(start,
                                        stop),
                         from,
                         this.dropped + stop,
                         lostBefore,
                         stop < text.length(),
                         capped);
    }

    /// The length of the line break at `index`: 2 for `\r\n`, 1 for `\n` or a lone `\r`, else 0.
    private static int breakAt(String text, //
                               int index) {
        return switch (text.charAt(index)) {
            case '\n' -> 1;
            case '\r' -> index + 1 < text.length() && text.charAt(index + 1) == '\n' ? 2 : 1;
            default -> 0;
        };
    }

    /// Where the last `maxLines` lines begin. A trailing line break does not start another line.
    private static int tailStart(String text, //
                                 int maxLines) {
        int position = text.length();
        if (position > 0 && (text.charAt(position - 1) == '\n' || text.charAt(position - 1) == '\r')) {
            position--;
            if (position > 0 && text.charAt(position) == '\n' && text.charAt(position - 1) == '\r') {
                position--;
            }
        }

        int lines = 0;
        for (int idx = position - 1; idx >= 0; idx--) {
            char c = text.charAt(idx);
            boolean lineEnd = c == '\n' || c == '\r' && breakAt(text, idx) == 1;
            if (lineEnd) {
                lines++;
                if (lines == maxLines) {
                    return idx + 1;
                }
            }
        }

        return 0;
    }

    /// Where `maxLines` lines after `start` end, including their line breaks.
    private static int headEnd(String text, //
                               int start,
                               int maxLines) {
        int position = start;
        int lines = 0;
        while (position < text.length()) {
            int length = breakAt(text, position);
            if (length > 0) {
                position += length;
                lines++;
                if (lines == maxLines) {
                    return position;
                }
            }
            else {
                position++;
            }
        }

        return position;
    }
}
