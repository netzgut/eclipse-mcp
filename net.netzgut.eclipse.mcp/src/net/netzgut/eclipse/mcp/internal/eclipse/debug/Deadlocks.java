package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The deadlocks in a wait graph of threads and monitors.
///
/// Each thread waits for at most one monitor, and each monitor has at most one owner. So each thread waits for at most
/// one other thread, and every deadlock is a cycle along those waits.
@NullMarked
public final class Deadlocks {

    /// One deadlock.
    ///
    /// @param threads the threads in wait order, starting with the lowest id: each waits for a monitor the next one
    ///            holds, and the last waits for one the first holds
    /// @param monitors the monitor each thread of `threads` waits for, at the same index
    public record Cycle(List<Long> threads, //
                        List<Long> monitors) {

        public Cycle {
            threads = List.copyOf(threads);
            monitors = List.copyOf(monitors);
        }
    }

    private Deadlocks() {
        // Static functions only
    }

    /// The cycles of the graph, ordered by their first thread.
    ///
    /// @param waitsFor the monitor each blocked thread waits to enter, by thread id
    /// @param owners the thread that holds each monitor, by monitor id
    public static List<Cycle> find(Map<Long, Long> waitsFor, //
                                   Map<Long, Long> owners) {
        List<Cycle> cycles = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        for (Long start : new TreeSet<>(waitsFor.keySet())) {
            List<Long> path = new ArrayList<>();
            @Nullable Long current = start;
            while (current != null && visited.contains(current) == false) {
                visited.add(current);
                path.add(current);
                current = next(current, waitsFor, owners);
            }

            // A walk that ends on a thread of its own path closed a cycle; one that ends elsewhere joined an older walk
            if (current != null && path.contains(current)) {
                cycles.add(cycle(path.subList(path.indexOf(current), path.size()), waitsFor));
            }
        }

        cycles.sort(Comparator.comparing(cycle -> cycle.threads().getFirst()));
        return List.copyOf(cycles);
    }

    private static @Nullable Long next(Long thread, //
                                       Map<Long, Long> waitsFor,
                                       Map<Long, Long> owners) {
        Long monitor = waitsFor.get(thread);
        return monitor == null ? null : owners.get(monitor);
    }

    /// The cycle of `threads`, rotated to start at its lowest thread id.
    private static Cycle cycle(List<Long> threads, //
                               Map<Long, Long> waitsFor) {
        int first = threads.indexOf(threads.stream().min(Long::compare).orElseThrow());
        List<Long> ordered = new ArrayList<>(threads.subList(first, threads.size()));
        ordered.addAll(threads.subList(0, first));

        return new Cycle(ordered, ordered.stream().map(waitsFor::get).toList());
    }
}
