package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.regex.Pattern;

import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.internal.debug.core.model.JDIThread;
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
        STEP_RETURN,

        /// Pops the frames down to and including one frame, and steps into its method again.
        DROP_TO_FRAME;

        public boolean isStep() {
            return this != RESUME;
        }

        /// Whether the step skips what the step filters name. Dropping to a frame does not: it steps into the frame's
        /// method again, which must stop at its start even in a filtered class.
        public boolean usesStepFilters() {
            return isStep() && this != DROP_TO_FRAME;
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
            case DROP_TO_FRAME -> stop.thread().isSuspended();
        };
    }

    /// Starts the action. It returns before the thread stops again.
    ///
    /// @param frame the frame to drop to, for [Action#DROP_TO_FRAME] only
    public static void start(Stops.Stop stop, //
                             Action action,
                             int frame) throws DebugException {
        switch (action) {
            case RESUME -> stop.thread().resume();
            case STEP_OVER -> stop.thread().stepOver();
            case STEP_INTO -> stop.thread().stepInto();
            case STEP_RETURN -> stop.thread().stepReturn();
            case DROP_TO_FRAME -> {
                // JDT does nothing when the frame cannot drop, which may have changed since dropRefusal checked it
                String refusal = dropRefusal(stop, frame);
                if (refusal != null) {
                    throw new DebugException(Status.error(refusal));
                }

                ((IJavaStackFrame) stop.thread().getStackFrames()[frame]).dropToFrame();
            }
        }
    }

    /// Why the thread of a stop cannot drop to a frame; absent when it can.
    public static @Nullable String dropRefusal(Stops.Stop stop, //
                                               int index) throws DebugException {
        if (stop.thread().isPerformingEvaluation()
            || stop.thread() instanceof JDIThread thread && thread.isInvokingMethod()) {
            return ("The thread of %s runs an evaluation, such as evaluate, a condition or a toString, so it cannot drop "
                    + "to a frame. Try again once the evaluation ends.").formatted(stop.id());
        }

        IStackFrame[] frames = stop.thread().getStackFrames();
        if (index >= frames.length || frames[index] instanceof IJavaStackFrame == false) {
            return "%s has %d frames; frame %d does not exist.".formatted(stop.id(), frames.length, index);
        }

        IJavaStackFrame frame = (IJavaStackFrame) frames[index];
        if (frame.supportsDropToFrame()) {
            return null;
        }

        if (index == frames.length - 1) {
            return "Frame %d is the bottom frame of the thread, which the JVM cannot pop.".formatted(index);
        }

        for (int i = 0; i <= index + 1 && i < frames.length; i++) {
            if (frames[i] instanceof IJavaStackFrame java && java.isNative()) {
                return "Frame %d is native, and the JVM cannot pop a native frame or the frame above one.".formatted(i);
            }
        }

        return "The JVM cannot pop frames, so it cannot drop to frame %d.".formatted(index);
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
