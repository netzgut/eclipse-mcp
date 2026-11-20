package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.debug.core.DebugException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Renders variables for the agent: a tree of names, types and values, cut to a depth and a size.
///
/// The rules work on [Value] and [Slot], so they run without a debugged JVM. [JdiValues] adapts JDT's variables to them.
@NullMarked
public final class Values {

    /// Children listed per value. The rest are counted.
    public static final int LISTED_CHILDREN = 100;

    /// Characters of a string shown. A longer string is cut and marked.
    public static final int STRING_LIMIT = 1000;

    /// Values rendered per call, across every level. Beyond it, values are listed without children.
    public static final int NODE_BUDGET = 500;

    /// The deepest `depth` a call may ask for.
    public static final int MAX_DEPTH = 3;

    /// What a value is, which decides how it is shown.
    public enum Kind {

        NULL,

        PRIMITIVE,

        STRING,

        /// A boxed primitive or an enum constant: shown by its value, without children.
        SIMPLE,

        ARRAY,

        /// A collection or map, shown by its elements.
        COLLECTION,

        OBJECT
    }

    /// A value in the debugged program.
    public interface Value {

        Kind kind();

        /// The runtime type, such as `java.util.ArrayList`; `null` for the null value.
        String type();

        /// The value of a primitive, string or simple value; a summary such as `int[3]` otherwise.
        String text();

        /// The number of children: elements of an array or collection, fields of an object.
        int size() throws DebugException;

        /// Children from `offset` on, at most `length` of them.
        List<Slot> children(int offset, //
                            int length) throws DebugException;
    }

    /// What `toString()` returned for a value, or why it gave nothing.
    public sealed interface Description {

        /// The text `toString()` returned.
        ///
        /// @param truncated the full length of a text that was cut, absent when it was not
        record Text(String text, //
                    @Nullable Integer truncated)
            implements
                Description {
        }

        /// Why there is no text, such as an exception or a timeout.
        record Failed(String reason) implements Description {
        }
    }

    /// Describes objects and collections by their `toString()`.
    @FunctionalInterface
    public interface Describer {

        /// The description of a value, absent when it has none to give. A text may be of any length.
        @Nullable
        Description describe(Value value) throws DebugException;
    }

    /// Describes nothing: no method is called.
    public static final Describer NO_DESCRIPTION = _ -> null;

    /// A named value: a variable, a field or an element.
    ///
    /// @param declaredType the type the variable was declared with, absent for an element
    public record Slot(String name, //
                       @Nullable String declaredType,
                       Value value) {
    }

    /// A rendered value.
    ///
    /// @param size the number of children, absent for a value without any
    /// @param truncated the full length of a string that was cut, absent when it was not
    /// @param children the listed children, empty when the value was not expanded
    /// @param moreChildren children that exist beyond the listed ones
    /// @param changed whether the value differs from the thread's previous stop
    /// @param description what `toString()` returned, absent when it was not called
    public record Node(String name,
                       @Nullable String declaredType,
                       String type,
                       String value,
                       @Nullable Integer size,
                       @Nullable Integer truncated,
                       List<Node> children,
                       int moreChildren,
                       boolean changed,
                       @Nullable Description description) {

        public Node {
            children = List.copyOf(children);
        }

        /// A copy marked as changed.
        public Node asChanged() {
            return new Node(this.name,
                            this.declaredType,
                            this.type,
                            this.value,
                            this.size,
                            this.truncated,
                            this.children,
                            this.moreChildren,
                            true,
                            this.description);
        }
    }

    /// A step of a path: a field or local by name, or an element by index.
    sealed interface Step {

        record Named(String name) implements Step {
        }

        record Indexed(int index) implements Step {
        }
    }

    private static final Pattern STEP = Pattern.compile("\\.?([\\p{L}_$][\\p{L}\\p{N}_$]*)|\\[(\\d+)\\]");

    private Values() {
        // Static functions only
    }

    /// Renders slots to `depth` levels: 1 lists them, 2 adds their children, and so on.
    public static List<Node> render(List<Slot> slots, //
                                    int depth) throws DebugException {
        return render(slots, depth, NO_DESCRIPTION);
    }

    /// Renders slots to `depth` levels, and describes each object and collection with `describer`. A description is cut
    /// at [#STRING_LIMIT] characters.
    public static List<Node> render(List<Slot> slots, //
                                    int depth,
                                    Describer describer) throws DebugException {
        int[] budget = { NODE_BUDGET };
        List<Node> nodes = new ArrayList<>();
        for (Slot slot : slots) {
            nodes.add(node(slot, depth - 1, budget, describer));
        }

        return nodes;
    }

    /// The text a value is compared by between two stops.
    public static String fingerprint(Value value) {
        return value.type() + ':' + value.text();
    }

    /// Parses a path such as `this.items[3].name`.
    ///
    /// @return absent when the path is malformed
    static @Nullable List<Step> parse(String path) {
        List<Step> steps = new ArrayList<>();
        Matcher matcher = STEP.matcher(path);
        int at = 0;
        while (at < path.length()) {
            if (matcher.find(at) == false || matcher.start() != at) {
                return null;
            }

            String name = matcher.group(1);
            if (name != null) {
                if (at == 0 && path.startsWith(".")) {
                    return null;
                }
                steps.add(new Step.Named(name));
            }
            else {
                steps.add(new Step.Indexed(Integer.parseInt(matcher.group(2))));
            }

            at = matcher.end();
        }

        if (steps.isEmpty() || steps.getFirst() instanceof Step.Named == false) {
            return null;
        }

        return steps;
    }

    /// The slot a path names among the roots, such as `this` and the locals of a frame.
    ///
    /// @throws IllegalArgumentException with a message for the agent when the path is malformed or names nothing
    public static Slot resolve(List<Slot> roots, //
                               String path) throws DebugException {
        List<Step> steps = parse(path);
        if (steps == null) {
            throw new IllegalArgumentException("'%s' is not a path such as this.items[3].name.".formatted(path));
        }

        String first = ((Step.Named) steps.getFirst()).name();
        Slot slot = null;
        for (Slot root : roots) {
            if (root.name().equals(first)) {
                slot = root;
            }
        }

        if (slot == null) {
            throw new IllegalArgumentException("The frame has no variable '%s'.".formatted(first));
        }

        String walked = first;
        for (Step step : steps.subList(1, steps.size())) {
            slot = child(slot, step, walked);
            walked = walked + switch (step) {
                case Step.Indexed(int index) -> "[" + index + "]";
                case Step.Named(String name) -> "." + name;
            };
        }

        return slot;
    }

    private static Slot child(Slot parent, //
                              Step step,
                              String walked) throws DebugException {
        Value value = parent.value();
        return switch (step) {
            case Step.Indexed(int index) -> {
                if (value.kind() != Kind.ARRAY && value.kind() != Kind.COLLECTION) {
                    throw new IllegalArgumentException("%s is no array or collection.".formatted(walked));
                }

                if (index >= value.size()) {
                    throw new IllegalArgumentException("%s has %d elements.".formatted(walked, value.size()));
                }

                yield value.children(index, 1).getFirst();
            }

            case Step.Named(String name) -> {
                for (Slot child : value.children(0, value.size())) {
                    if (child.name().equals(name)) {
                        yield child;
                    }
                }

                throw new IllegalArgumentException("%s has no field '%s'.".formatted(walked, name));
            }
        };
    }

    /// The children of a value from `offset` on, rendered one level deep.
    public static List<Node> page(Value value, //
                                  int offset,
                                  int length,
                                  int depth,
                                  Describer describer) throws DebugException {
        return render(value.children(offset, length), depth, describer);
    }

    private static Node node(Slot slot, //
                             int levelsBelow,
                             int[] budget,
                             Describer describer) throws DebugException {
        budget[0]--;
        Value value = slot.value();

        String text = value.text();
        Integer truncated = null;
        if (value.kind() == Kind.STRING && text.length() > STRING_LIMIT) {
            truncated = text.length();
            text = text.substring(0, STRING_LIMIT);
        }

        Integer size = null;
        List<Node> children = new ArrayList<>();
        int more = 0;
        if (hasChildren(value.kind())) {
            size = value.size();
            if (levelsBelow > 0 && budget[0] > 0) {
                int listed = Math.min(size, Math.min(LISTED_CHILDREN, budget[0]));
                for (Slot child : value.children(0, listed)) {
                    children.add(node(child, levelsBelow - 1, budget, describer));
                }

                more = size - children.size();
            }
        }

        Description description = null;
        if (value.kind() == Kind.OBJECT || value.kind() == Kind.COLLECTION) {
            description = cut(describer.describe(value));
        }

        return new Node(slot.name(),
                        slot.declaredType(),
                        value.type(),
                        text,
                        size,
                        truncated,
                        children,
                        more,
                        false,
                        description);
    }

    private static @Nullable Description cut(@Nullable Description description) {
        if (description instanceof Description.Text(String text, _) && text.length() > STRING_LIMIT) {
            return new Description.Text(text.substring(0, STRING_LIMIT), text.length());
        }

        return description;
    }

    private static boolean hasChildren(Kind kind) {
        return kind == Kind.ARRAY || kind == Kind.COLLECTION || kind == Kind.OBJECT;
    }
}
