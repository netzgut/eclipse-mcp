package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/// Where the time of a tool call went, written to the result's `_meta` for benchmarks.
///
/// A tool call runs on the request's thread, so the phases are collected per thread. Outside a call, [#add] and
/// [#changed] do nothing.
@NullMarked
public final class CallTimings {

    /// The `_meta` key of the timings in a tool result.
    public static final String META_KEY = "net.netzgut.eclipse.mcp/timings";

    /// Refreshing resources from disk.
    public static final String REFRESH = "refreshMillis";

    /// Waiting for the auto-build, or building.
    public static final String BUILD = "buildMillis";

    /// How many workspace changes [#changed] lists at most.
    public static final int MAX_CHANGES = 20;

    /// What one call collected.
    private static final class Collected {

        private final Map<String, Long> phases  = new LinkedHashMap<>();
        private final List<String>      changes = new ArrayList<>();
        private int                     changeCount;
    }

    private static final ThreadLocal<@Nullable Collected> CURRENT = new ThreadLocal<>();

    /// Adds `nanos` to `phase` of the call running on this thread.
    public static void add(String phase, long nanos) {
        Collected collected = CURRENT.get();
        if (collected == null) {
            return;
        }

        collected.phases.merge(phase, //
                               nanos,
                               Long::sum);
    }

    /// Adds workspace changes seen during the call, such as `/p/src/A.java content`.
    ///
    /// @param changes the first changes, in order
    /// @param count how many there were in total
    public static void changed(List<String> changes, int count) {
        Collected collected = CURRENT.get();
        if (collected != null) {
            for (String change : changes) {
                if (collected.changes.size() < MAX_CHANGES) {
                    collected.changes.add(change);
                }
            }

            collected.changeCount += count;
        }
    }

    /// Starts collecting for a call on this thread.
    static void begin() {
        CURRENT.set(new Collected());
    }

    /// Stops collecting and returns each phase and the total in milliseconds, and the changes seen.
    static JsonObject end(long totalNanos) {
        Collected collected = CURRENT.get();
        CURRENT.remove();

        JsonObject json = new JsonObject();
        json.addProperty("totalMillis", TimeUnit.NANOSECONDS.toMillis(totalNanos));

        if (collected != null) {
            collected.phases.forEach((phase, nanos) -> json.addProperty(phase, TimeUnit.NANOSECONDS.toMillis(nanos)));
            if (collected.changeCount > 0) {
                json.addProperty("changeCount", collected.changeCount);
                JsonArray changes = new JsonArray();
                collected.changes.forEach(changes::add);
                json.add("changes", changes);
            }
        }

        return json;
    }

    private CallTimings() {
        // Static functions only
    }
}
