package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The hits of the agent's logpoints, oldest first.
///
/// Each hit gets a sequence number, starting at 0 and never reused while Eclipse runs. The log keeps the last
/// [#CAPACITY] hits of all logpoints together.
@NullMarked
public final class LogpointLog {

    /// How many hits are kept.
    public static final int CAPACITY = 10_000;

    /// One hit of a logpoint.
    ///
    /// @param sequence the number of the hit in the log
    /// @param launch the id of the launch, such as `L4`
    /// @param breakpoint the id of the logpoint, such as `B2`
    /// @param thread the name of the thread that hit it
    /// @param text the value of the expression, absent when it has none
    /// @param error why the expression has no value, absent when it has one
    public record Entry(long sequence,
                        Instant time,
                        String launch,
                        String breakpoint,
                        String thread,
                        @Nullable String text,
                        @Nullable String error) {
    }

    /// What a read returns.
    ///
    /// @param entries the matching hits, oldest first
    /// @param nextSequence where the next read continues
    /// @param lostBefore whether hits before the requested sequence are no longer kept
    /// @param more whether more matching hits follow
    public record Slice(List<Entry> entries, //
                        long nextSequence,
                        boolean lostBefore,
                        boolean more) {
    }

    private final int          capacity;
    private final Deque<Entry> entries = new ArrayDeque<>();
    private long               next;

    public LogpointLog() {
        this(CAPACITY);
    }

    LogpointLog(int capacity) {
        this.capacity = capacity;
    }

    /// Adds a hit and returns it with its sequence number.
    public synchronized Entry add(Instant time,
                                  String launch,
                                  String breakpoint,
                                  String thread,
                                  @Nullable String text,
                                  @Nullable String error) {
        Entry entry = new Entry(this.next++, time, launch, breakpoint, thread, text, error);
        this.entries.addLast(entry);
        if (this.entries.size() > this.capacity) {
            this.entries.removeFirst();
        }

        return entry;
    }

    /// Reads matching hits.
    ///
    /// @param from the first sequence number to read; absent for the last `limit` matching hits
    /// @param limit how many hits at most
    public synchronized Slice read(@Nullable Long from, //
                                   int limit,
                                   Predicate<Entry> filter) {
        List<Entry> matching = new ArrayList<>();
        for (Entry entry : this.entries) {
            if ((from == null || entry.sequence() >= from) && filter.test(entry)) {
                matching.add(entry);
            }
        }

        long oldest = this.entries.isEmpty() ? this.next : this.entries.getFirst().sequence();
        boolean lostBefore = from != null && from < oldest;

        if (from == null) {
            List<Entry> last = matching.subList(Math.max(0, matching.size() - limit), matching.size());
            return new Slice(List.copyOf(last), this.next, false, false);
        }

        if (matching.size() <= limit) {
            return new Slice(List.copyOf(matching), this.next, lostBefore, false);
        }

        List<Entry> first = matching.subList(0, limit);
        return new Slice(List.copyOf(first), first.getLast().sequence() + 1, lostBefore, true);
    }
}
