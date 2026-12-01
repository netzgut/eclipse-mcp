package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IVariable;
import org.eclipse.jdt.debug.core.IJavaArray;
import org.eclipse.jdt.debug.core.IJavaFieldVariable;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.core.IJavaVariable;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Sets a variable of a frame: a local, a field or an array element, named by a path such as `this.items[2]`.
///
/// The path has the syntax of [Values#resolve], but is walked over JDT's variables, which can be set. Its first step is
/// `this`, a local, or a field the frame sees, such as a static field of its class.
@NullMarked
public final class Assignments {

    private Assignments() {
        // Static functions only
    }

    /// The variable a path names in a frame.
    ///
    /// @throws IllegalArgumentException with a message for the agent when the path is malformed, names nothing, or
    ///             names something that cannot be set, such as a final field
    public static IJavaVariable variable(IJavaStackFrame frame, //
                                         String path) throws DebugException {
        List<Values.Step> steps = Values.parse(path);
        if (steps == null) {
            throw new IllegalArgumentException("'%s' is not a path such as this.items[3].name.".formatted(path));
        }

        String first = ((Values.Step.Named) steps.getFirst()).name();
        if (first.startsWith("$")) {
            throw new IllegalArgumentException(("%s is a result of evaluate, not a variable of the program. Set the "
                                                + "variable it came from.").formatted(first));
        }

        IJavaVariable variable = null;
        IJavaValue value = null;
        if (first.equals("this")) {
            value = frame.getThis();
            if (value == null) {
                throw new IllegalArgumentException("The frame runs a static method, so it has no 'this'.");
            }
        }
        else {
            variable = root(frame, first);
        }

        String walked = first;
        for (Values.Step step : steps.subList(1, steps.size())) {
            IJavaValue current = variable != null ? (IJavaValue) variable.getValue() : value;
            variable = child(current, step, walked);
            value = null;
            walked = walked + switch (step) {
                case Values.Step.Indexed(int index) -> "[" + index + "]";
                case Values.Step.Named(String name) -> "." + name;
            };
        }

        if (variable == null) {
            throw new IllegalArgumentException("'this' itself cannot be set. Name one of its fields, such as this.count.");
        }

        if (variable instanceof IJavaFieldVariable field && field.isFinal()) {
            throw new IllegalArgumentException(("%s is final, so it is not set. The compiler copies a static final "
                                                + "constant into the code that reads it, and the JVM may keep the old "
                                                + "value of any other final field.").formatted(path));
        }

        return variable;
    }

    /// Sets the variable to the value, and lets the JVM collect the value when nothing else holds it.
    public static void set(IJavaVariable variable, //
                           IJavaValue value) throws DebugException {
        try {
            variable.setValue(value);
        }
        finally {
            if (value instanceof IJavaObject object && value.isNull() == false) {
                Evaluations.release(object);
            }
        }
    }

    /// A local of the frame, or a field it sees, such as a field of `this` or a static field of its class.
    private static IJavaVariable root(IJavaStackFrame frame, //
                                      String name) throws DebugException {
        for (IJavaVariable local : frame.getLocalVariables()) {
            if (local.getName().equals(name)) {
                return local;
            }
        }

        IJavaVariable field = frame.findVariable(name);
        if (field != null) {
            return field;
        }

        throw new IllegalArgumentException("The frame has no variable '%s'.".formatted(name));
    }

    private static IJavaVariable child(@Nullable IJavaValue value, //
                                       Values.Step step,
                                       String walked) throws DebugException {
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException("%s is null.".formatted(walked));
        }

        return switch (step) {
            case Values.Step.Indexed(int index) -> {
                if (value instanceof IJavaArray array) {
                    if (index >= array.getLength()) {
                        throw new IllegalArgumentException("%s has %d elements.".formatted(walked, array.getLength()));
                    }

                    yield (IJavaVariable) array.getVariable(index);
                }

                if (value instanceof IJavaObject && JdiValues.shape(value.getJavaType()) != null) {
                    throw new IllegalArgumentException(("%s is a collection. get_variables shows a copy of its "
                                                        + "elements, so one cannot be set here. Call a method such as "
                                                        + "%s.set(%d, value) with evaluate.").formatted(walked,
                                                                                                         walked,
                                                                                                         index));
                }

                throw new IllegalArgumentException("%s is no array.".formatted(walked));
            }

            case Values.Step.Named(String name) -> {
                if (value instanceof IJavaObject == false || value instanceof IJavaArray) {
                    throw new IllegalArgumentException("%s has no fields.".formatted(walked));
                }

                for (IVariable field : value.getVariables()) {
                    if (field.getName().equals(name) && field instanceof IJavaVariable java) {
                        yield java;
                    }
                }

                throw new IllegalArgumentException("%s has no field '%s'.".formatted(walked, name));
            }
        };
    }
}
