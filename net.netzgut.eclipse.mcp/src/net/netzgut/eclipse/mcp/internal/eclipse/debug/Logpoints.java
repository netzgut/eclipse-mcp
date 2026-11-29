package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.dom.Message;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaBreakpointListener;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.eclipse.jdt.debug.core.IJavaType;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.eval.IAstEvaluationEngine;
import org.eclipse.jdt.debug.eval.IEvaluationResult;
import org.eclipse.jdt.debug.eval.EvaluationManager;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;

/// Logs at the agent's logpoints instead of stopping.
///
/// A logpoint is an agent breakpoint whose marker carries an expression in [AgentBreakpoints#ATTRIBUTE_LOG]. At each
/// hit, JDT asks the Java breakpoint listeners whether the thread suspends. The thread is suspended while they decide,
/// and they may evaluate in it. This listener evaluates the expression in the top frame, adds the value to the
/// [LogpointLog] and votes not to suspend. A breakpoint condition is evaluated before, so a logpoint logs only where it
/// holds.
///
/// One evaluation may run [#TIMEOUT]. After one ran longer, the thread may still run it, so the logpoint logs nothing
/// more in that launch.
@NullMarked
public final class Logpoints implements IJavaBreakpointListener {

    /// How long the expression may run at one hit.
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final LaunchRegistry                               launches;
    private final BiPredicate<IJavaDebugTarget, IJavaBreakpoint> allowed;
    private final LogpointLog                                  log     = new LogpointLog();

    /// The logpoints that stopped logging in a launch, as `B2@L4`.
    private final Set<String> blocked = ConcurrentHashMap.newKeySet();

    /// @param allowed whether a breakpoint may act in a target, as the [BreakpointGate] decides
    public Logpoints(LaunchRegistry launches, //
                     BiPredicate<IJavaDebugTarget, IJavaBreakpoint> allowed) {
        this.launches = launches;
        this.allowed = allowed;
    }

    public LogpointLog log() {
        return this.log;
    }

    @Override
    public int breakpointHit(@Nullable IJavaThread thread, //
                             @Nullable IJavaBreakpoint breakpoint) {
        if (thread == null || breakpoint == null) {
            return DONT_CARE;
        }

        String expression = AgentBreakpoints.logOf(breakpoint);
        String id = AgentBreakpoints.idOf(breakpoint);
        if (expression == null || id == null) {
            return DONT_CARE;
        }

        if (thread.getDebugTarget() instanceof IJavaDebugTarget == false) {
            return DONT_SUSPEND;
        }

        IJavaDebugTarget target = (IJavaDebugTarget) thread.getDebugTarget();
        if (this.allowed.test(target, breakpoint) == false) {
            return DONT_SUSPEND;
        }

        LaunchRegistry.Entry entry = this.launches.entry(target.getLaunch());
        if (entry == null) {
            return DONT_SUSPEND;
        }

        String key = id + "@" + entry.id();
        String threadName = threadName(thread);
        if (this.blocked.contains(key)) {
            return DONT_SUSPEND;
        }

        Result result = evaluate(thread, target, expression);
        if (result.blocks()) {
            this.blocked.add(key);
        }

        this.log.add(Instant.now(), entry.id(), id, threadName, result.text(), result.error());
        return DONT_SUSPEND;
    }

    /// The value of a logpoint's expression at one hit, or why there is none.
    private record Result(@Nullable String text, //
                          @Nullable String error,
                          boolean blocks) {

        static Result text(String text) {
            return new Result(text, null, false);
        }

        static Result error(String error) {
            return new Result(null, error, false);
        }
    }

    private static Result evaluate(IJavaThread thread, //
                                   IJavaDebugTarget target,
                                   String expression) {
        try {
            if (thread.getTopStackFrame() instanceof IJavaStackFrame == false) {
                return Result.error("the thread has no Java frame");
            }

            IJavaStackFrame frame = (IJavaStackFrame) thread.getTopStackFrame();

            IJavaProject project = Evaluations.project(frame, target.getLaunch());
            if (project == null) {
                return Result.error("no Java project provides the source of " + frame.getDeclaringTypeName());
            }

            IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(project, target);
            CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
            done.whenComplete((_, _) -> engine.dispose());

            // Concatenation renders every type as Java does, calling toString() on an object
            engine.evaluate("\"\" + (\n" + expression + "\n)", frame, done::complete, DebugEvent.EVALUATION_IMPLICIT, false);

            IEvaluationResult result = Evaluations.await(done, TIMEOUT, () -> false);
            if (result == null) {
                Evaluations.abandon(done, thread);
                return new Result(null,
                                  "ran longer than %d seconds; this logpoint logs nothing more in this launch"
                                      .formatted(TIMEOUT.toSeconds()),
                                  true);
            }

            return result(result);
        }
        catch (DebugException e) {
            return Result.error("could not evaluate: " + e.getStatus().getMessage());
        }
    }

    private static Result result(IEvaluationResult result) throws DebugException {
        if (result.hasErrors()) {
            DebugException exception = result.getException();
            if (exception == null) {
                return Result.error("does not compile: " + String.join(" ", result.getErrorMessages()));
            }

            Evaluations.Outcome.Threw threw = Evaluations.threw(exception);
            if (threw.exception() == null) {
                return Result.error("failed: " + threw.detail());
            }

            return Result.error("threw " + threw.exception() + (threw.message() == null ? "" : ": " + threw.message()));
        }

        IJavaValue value = result.getValue();
        if (value == null || value.isNull()) {
            return Result.text("null");
        }

        return Result.text(cut(value.getValueString()));
    }

    /// The text, cut at [Values#STRING_LIMIT] characters with the full length noted.
    static String cut(String text) {
        if (text.length() <= Values.STRING_LIMIT) {
            return text;
        }

        return text.substring(0, Values.STRING_LIMIT) + "... (%d characters)".formatted(text.length());
    }

    private static String threadName(IJavaThread thread) {
        try {
            return thread.getName();
        }
        catch (DebugException _) {
            return "?";
        }
    }

    @Override
    public void addingBreakpoint(@Nullable IJavaDebugTarget target, //
                                 @Nullable IJavaBreakpoint breakpoint) {
        // Only hits are handled here
    }

    @Override
    public int installingBreakpoint(@Nullable IJavaDebugTarget target,
                                    @Nullable IJavaBreakpoint breakpoint,
                                    @Nullable IJavaType type) {
        return DONT_CARE;
    }

    @Override
    public void breakpointInstalled(@Nullable IJavaDebugTarget target, //
                                    @Nullable IJavaBreakpoint breakpoint) {
        // Only hits are handled here
    }

    @Override
    public void breakpointRemoved(@Nullable IJavaDebugTarget target, //
                                  @Nullable IJavaBreakpoint breakpoint) {
        // Only hits are handled here
    }

    @Override
    public void breakpointHasRuntimeException(@Nullable IJavaLineBreakpoint breakpoint, //
                                              @Nullable DebugException exception) {
        // Only hits are handled here
    }

    @Override
    public void breakpointHasCompilationErrors(@Nullable IJavaLineBreakpoint breakpoint, //
                                               Message @Nullable [] errors) {
        // Only hits are handled here
    }
}
