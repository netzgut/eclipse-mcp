package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.regex.Pattern;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Resumes or steps the thread of a stop.
///
/// Every step runs with JDT's step filters on, whatever the user's _Use Step Filters_ toggle says. Eclipse writes that
/// toggle back onto a launch whenever the launch changes, so a step can still end in a filtered class;
/// [#isFiltered] tells the caller to step out of it.
@NullMarked
public final class Stepping {

    /// What to do with a stopped thread.
    public enum Action {

        RESUME,
        STEP_OVER,
        STEP_INTO,
        STEP_RETURN;

        public boolean isStep() {
            return this != RESUME;
        }
    }

    private Stepping() {
        // Static functions only
    }

    /// Whether the thread can do the action now.
    public static boolean can(Stops.Stop stop, //
                              Action action) {
        return switch (action) {
            case RESUME -> stop.thread().canResume();
            case STEP_OVER -> stop.thread().canStepOver();
            case STEP_INTO -> stop.thread().canStepInto();
            case STEP_RETURN -> stop.thread().canStepReturn();
        };
    }

    /// Starts the action. It returns before the thread stops again.
    public static void start(Stops.Stop stop, //
                             Action action) throws DebugException {
        switch (action) {
            case RESUME -> stop.thread().resume();
            case STEP_OVER -> stop.thread().stepOver();
            case STEP_INTO -> stop.thread().stepInto();
            case STEP_RETURN -> stop.thread().stepReturn();
        }
    }

    /// Whether the top frame of a stop lies in a class the step filters name.
    ///
    /// @param filters the target's step filters, absent when it has none
    public static boolean isFiltered(Stops.Stop stop, //
                                     String @Nullable [] filters) throws DebugException {
        if (filters == null) {
            return false;
        }

        IStackFrame top = stop.thread().getTopStackFrame();
        if (top instanceof IJavaStackFrame frame) {
            return matches(frame.getDeclaringTypeName(), filters);
        }

        return false;
    }

    /// Whether a type name matches a step filter. A filter is a type name in which `*` stands for any run of
    /// characters, such as `java.lang.ClassLoader` or `sun.*`.
    static boolean matches(String typeName, //
                           String[] filters) {
        for (String filter : filters) {
            String regex = Pattern.quote(filter).replace("*", "\\E.*\\Q");
            if (Pattern.matches(regex, typeName)) {
                return true;
            }
        }

        return false;
    }
}
