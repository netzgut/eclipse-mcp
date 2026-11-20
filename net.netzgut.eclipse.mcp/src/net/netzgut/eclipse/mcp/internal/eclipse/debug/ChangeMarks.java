package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;

import org.eclipse.debug.core.model.IThread;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Says which local variables of a stop's top frame changed since the thread's previous stop in the same method. The
/// first stop of a thread, or one in another method, has none.
@NullMarked
public final class ChangeMarks {

    /// How many stops keep their marks, so rendering a stop again gives the same marks.
    private static final int KEPT = 500;

    /// The locals of a thread's latest stop, compared by [Values#fingerprint].
    private record Snapshot(String stop, //
                            String method,
                            Map<String, String> values) {
    }

    private final Map<IThread, Snapshot>   latest = new WeakHashMap<>();
    private final Map<String, Set<String>> marks  = new LinkedHashMap<>() {

                                                      @Override
                                                      protected boolean removeEldestEntry(Map.@Nullable Entry<String, Set<String>> eldest) {
                                                          return size() > KEPT;
                                                      }
                                                  };

    /// The names of the locals that changed. Computed once per stop.
    ///
    /// @param method the top frame's method, such as `app.Counter.main(String[])`
    /// @param locals the top frame's locals by name, each as its fingerprint
    public synchronized Set<String> changed(Stops.Stop stop, //
                                            String method,
                                            Map<String, String> locals) {
        Set<String> known = this.marks.get(stop.id());
        if (known != null) {
            return known;
        }

        Snapshot previous = this.latest.get(stop.thread());
        Set<String> changed = Set.of();
        if (previous != null && previous.method().equals(method)) {
            changed = diff(previous.values(), locals);
        }

        this.latest.put(stop.thread(), new Snapshot(stop.id(), method, Map.copyOf(locals)));
        this.marks.put(stop.id(), changed);

        return changed;
    }

    /// The names whose value differs, or that appeared. A name that went out of scope is not one.
    static Set<String> diff(Map<String, String> before, //
                            Map<String, String> after) {
        Set<String> changed = new TreeSet<>();
        for (var entry : after.entrySet()) {
            if (Objects.equals(before.get(entry.getKey()), entry.getValue()) == false) {
                changed.add(entry.getKey());
            }
        }

        return Set.copyOf(changed);
    }

    /// The fingerprints of slots by name, for [#changed].
    public static Map<String, String> fingerprints(List<Values.Slot> slots) {
        Map<String, String> values = new HashMap<>();
        for (Values.Slot slot : slots) {
            values.put(slot.name(), Values.fingerprint(slot.value()));
        }

        return values;
    }
}
