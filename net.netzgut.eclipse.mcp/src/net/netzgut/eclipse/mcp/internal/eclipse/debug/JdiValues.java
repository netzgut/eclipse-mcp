package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IValue;
import org.eclipse.debug.core.model.IVariable;
import org.eclipse.jdt.debug.core.IJavaArray;
import org.eclipse.jdt.debug.core.IJavaClassType;
import org.eclipse.jdt.debug.core.IJavaFieldVariable;
import org.eclipse.jdt.debug.core.IJavaInterfaceType;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaPrimitiveValue;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaType;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.core.IJavaVariable;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Adapts JDT's variables and values to [Values].
///
/// Primitives, strings, boxed primitives and enum constants are read from the JVM without calling a method in it. A
/// collection or map is shown by its elements, which an [Elements] reads by calling a method such as `toArray()`. When
/// it cannot, such as in a thread that was suspended rather than stopped at a breakpoint, its fields are shown instead.
@NullMarked
public final class JdiValues {

    private static final Set<String> BOXED = Set.of("java.lang.Integer",
                                                    "java.lang.Long",
                                                    "java.lang.Short",
                                                    "java.lang.Byte",
                                                    "java.lang.Character",
                                                    "java.lang.Boolean",
                                                    "java.lang.Float",
                                                    "java.lang.Double");

    private static final String ENUM       = "java.lang.Enum";
    private static final String COLLECTION = "java.util.Collection";
    private static final String MAP        = "java.util.Map";

    /// What kind of container an object is, which decides how its elements are read.
    public enum Shape {
        /// A `java.util.Collection`: its elements.
        COLLECTION,

        /// A `java.util.Map`: its entries.
        MAP
    }

    /// Reads the elements of a collection or the entries of a map.
    @FunctionalInterface
    public interface Elements {

        /// The elements as an array in the JVM, absent when they cannot be read.
        @Nullable
        IJavaArray read(IJavaObject container, //
                        Shape shape) throws DebugException;
    }

    /// Reads no elements, so a collection shows its fields. Calls no method.
    public static final Elements FIELDS_ONLY = (_, _) -> null;

    /// The local variables of a frame, in declaration order.
    public static List<Values.Slot> locals(IJavaStackFrame frame, //
                                           Elements elements) throws DebugException {
        List<Values.Slot> slots = new ArrayList<>();
        for (IJavaVariable local : frame.getLocalVariables()) {
            slots.add(slot(local, elements));
        }

        return slots;
    }

    /// `this` of a frame, absent in a static method.
    public static Values.@Nullable Slot self(IJavaStackFrame frame, //
                                             Elements elements) throws DebugException {
        IJavaObject self = frame.getThis();
        if (self == null) {
            return null;
        }

        return new Values.Slot("this", frame.getDeclaringTypeName(), value(self, elements));
    }

    /// `this` and the local variables of a frame, `this` first.
    public static List<Values.Slot> roots(IJavaStackFrame frame, //
                                          Elements elements) throws DebugException {
        List<Values.Slot> slots = new ArrayList<>();
        Values.Slot self = self(frame, elements);
        if (self != null) {
            slots.add(self);
        }

        slots.addAll(locals(frame, elements));

        return slots;
    }

    static Values.Slot slot(IVariable variable, //
                            Elements elements) throws DebugException {
        return new Values.Slot(variable.getName(),
                               variable.getReferenceTypeName(),
                               value(variable.getValue(), elements));
    }

    /// The value in the form [Values] renders. `elements` reads the elements of a collection or map, here and in the
    /// values below it.
    public static Values.Value value(@Nullable IValue value, //
                                     Elements elements) throws DebugException {
        if (value == null || value instanceof IJavaValue java && java.isNull()) {
            return new Adapted(Values.Kind.NULL, //
                               "null",
                               "null",
                               null,
                               null,
                               elements);
        }

        if (value instanceof IJavaPrimitiveValue primitive) {
            return new Adapted(Values.Kind.PRIMITIVE,
                               primitive.getReferenceTypeName(),
                               primitive.getValueString(),
                               null,
                               null,
                               elements);
        }

        if (value instanceof IJavaArray array) {
            String type = array.getReferenceTypeName();
            String summary = type.substring(0, type.length() - 2) + "[" + array.getLength() + "]";
            return new Adapted(Values.Kind.ARRAY, //
                               type,
                               summary,
                               array,
                               null,
                               elements);
        }

        if (value instanceof IJavaObject object) {
            return object(object, elements);
        }

        return new Adapted(Values.Kind.OBJECT,
                           value.getReferenceTypeName(),
                           value.getValueString(),
                           value,
                           null,
                           elements);
    }

    private static Values.Value object(IJavaObject object, //
                                       Elements elements) throws DebugException {
        String type = object.getReferenceTypeName();
        if (type.equals("java.lang.String")) {
            return new Adapted(Values.Kind.STRING, //
                               type,
                               object.getValueString(),
                               null,
                               null,
                               elements);
        }

        if (BOXED.contains(type)) {
            IJavaFieldVariable field = object.getField("value", false);
            String text = field == null ? object.getValueString() //
                                        : field.getValue().getValueString();
            return new Adapted(Values.Kind.SIMPLE, //
                               type,
                               text,
                               null,
                               null,
                               elements);
        }

        if (isEnum(object.getJavaType())) {
            IJavaFieldVariable name = object.getField("name", true);
            String text = name == null ? object.getValueString() //
                                       : name.getValue().getValueString();
            return new Adapted(Values.Kind.SIMPLE, type, text, null, null, elements);
        }

        Shape shape = shape(object.getJavaType());
        IJavaArray read = shape == null ? null //
                                        : elements.read(object, shape);
        if (read != null) {
            return new Adapted(Values.Kind.COLLECTION,
                               type,
                               "%s size=%d".formatted(type, read.getLength()),
                               read,
                               object,
                               elements);
        }

        String summary = "%s (id=%d)".formatted(type, object.getUniqueId());
        return new Adapted(Values.Kind.OBJECT, type, summary, object, object, elements);
    }

    /// Whether a type is a map or a collection, read from its interfaces without a call. A map comes first, for a type
    /// that is both.
    private static @Nullable Shape shape(@Nullable IJavaType type) throws DebugException {
        if (type instanceof IJavaClassType _ == false) {
            return null;
        }

        Shape shape = null;
        for (IJavaInterfaceType implemented : ((IJavaClassType) type).getAllInterfaces()) {
            String name = implemented.getName();
            if (MAP.equals(name)) {
                return Shape.MAP;
            }

            if (COLLECTION.equals(name)) {
                shape = Shape.COLLECTION;
            }
        }

        return shape;
    }

    private static boolean isEnum(@Nullable IJavaType type) throws DebugException {
        IJavaClassType current = type instanceof IJavaClassType classType ? classType.getSuperclass() //
                                                                          : null;
        while (current != null) {
            if (current.getName().equals(ENUM)) {
                return true;
            }

            current = current.getSuperclass();
        }

        return false;
    }

    /// The object behind a value from [#value], absent for a primitive, string, array or null.
    public static @Nullable IJavaObject objectOf(Values.Value value) {
        return value instanceof Adapted adapted ? adapted.object() //
                                                : null;
    }

    /// A JDT value with what [Values] needs, read once.
    ///
    /// @param source where the children come from: an array, the elements of a collection, or the object
    /// @param object the object itself, for an object or a collection
    /// @param elements reads the elements of the collections among the children
    private record Adapted(Values.Kind kind, //
                           String type,
                           String text,
                           @Nullable IValue source,
                           @Nullable IJavaObject object,
                           Elements elements)
        implements
            Values.Value {

        @Override
        public int size() throws DebugException {
            if (this.source instanceof IJavaArray array) {
                return array.getLength();
            }

            return this.source == null ? 0 //
                                       : this.source.getVariables().length;
        }

        @Override
        public List<Values.Slot> children(int offset, int length) throws DebugException {
            IVariable[] variables;
            if (this.source instanceof IJavaArray array) {
                int available = Math.clamp(array.getLength() - offset, 0, length);
                variables = available == 0 ? new IVariable[0] : array.getVariables(offset, available);
            }
            else if (this.source != null) {
                IVariable[] all = this.source.getVariables();
                int from = Math.min(offset, all.length);
                int to = Math.min(all.length, from + length);
                variables = Arrays.copyOfRange(all, from, to);
            }
            else {
                variables = new IVariable[0];
            }

            List<Values.Slot> slots = new ArrayList<>();
            for (IVariable variable : variables) {
                slots.add(slot(variable, this.elements));
            }

            return slots;
        }
    }

    private JdiValues() {
        // Static functions only
    }
}
