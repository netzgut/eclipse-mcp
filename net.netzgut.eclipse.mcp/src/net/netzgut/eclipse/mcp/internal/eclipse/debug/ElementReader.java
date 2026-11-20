package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.debug.core.IJavaArray;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.eclipse.jdt.debug.eval.EvaluationManager;
import org.eclipse.jdt.debug.eval.IAstEvaluationEngine;
import org.eclipse.jdt.debug.eval.IEvaluationResult;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Reads the elements of collections and maps for one tool call, in the thread of one stop.
///
/// It calls `toArray()` on a collection and `entrySet().toArray()` on a map. Each call may run [#TIMEOUT], and all calls
/// together [#TOTAL]. After a call that ran too long, the thread may still run it, so the reader calls nothing more and
/// the collections show their fields.
///
/// The arrays it reads stay in the JVM until [#close], so their elements can be read during the call. A stop from a
/// suspend cannot call methods, so a reader for it reads nothing.
@NullMarked
public final class ElementReader implements JdiValues.Elements, AutoCloseable {

    /// How long one call may run.
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /// How long all calls of one reader may run together.
    public static final Duration TOTAL = Duration.ofSeconds(30);

    private static final String COLLECTION_SNIPPET = "toArray()";
    private static final String MAP_SNIPPET        = "entrySet().toArray()";

    private final @Nullable IJavaProject     project;
    private final @Nullable IJavaDebugTarget target;
    private final IJavaThread                thread;
    private final long                       deadline;
    private final BooleanSupplier            cancelled;
    private final List<IJavaObject>          pinned = new ArrayList<>();
    private boolean                          blocked;

    /// @param project compiles the calls; absent when no project provides the source, and then nothing is read
    /// @param mayCall whether the thread may call methods; false for a stop from a suspend
    ElementReader(@Nullable IJavaProject project, IJavaThread thread, boolean mayCall, BooleanSupplier cancelled) {
        this.project = project;
        this.target = thread.getDebugTarget() instanceof IJavaDebugTarget java ? java //
                                                                               : null;
        this.thread = thread;
        this.deadline = System.nanoTime() + TOTAL.toNanos();
        this.cancelled = cancelled;
        this.blocked = mayCall == false;
    }

    @Override
    public synchronized @Nullable IJavaArray read(IJavaObject container, //
                                                  JdiValues.Shape shape) {
        IJavaProject compiling = this.project;
        IJavaDebugTarget debugTarget = this.target;
        if (compiling == null || debugTarget == null || mayCall() == false) {
            return null;
        }

        String snippet = shape == JdiValues.Shape.MAP ? MAP_SNIPPET : COLLECTION_SNIPPET;
        IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(compiling, debugTarget);
        CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
        done.whenComplete((_, _) -> engine.dispose());

        IEvaluationResult result;
        try {
            engine.evaluate(snippet,
                            container,
                            this.thread,
                            done::complete,
                            DebugEvent.EVALUATION_IMPLICIT | IAstEvaluationEngine.DISABLE_GC_ON_RESULT,
                            false);
            result = Evaluations.await(done, TIMEOUT, this.cancelled);
        }
        catch (DebugException _) {
            return null;
        }

        if (result == null) {
            Evaluations.abandon(done, this.thread);
            this.blocked = true;
            return null;
        }

        if (result.hasErrors() || result.getValue() instanceof IJavaArray _ == false) {
            Evaluations.release(result);
            return null;
        }

        IJavaArray array = (IJavaArray) result.getValue();
        this.pinned.add(array);
        return array;
    }

    /// Lets the JVM collect the arrays read.
    @Override
    public synchronized void close() {
        for (IJavaObject array : this.pinned) {
            Evaluations.release(array);
        }

        this.pinned.clear();
    }

    private boolean mayCall() {
        if (this.blocked) {
            return false;
        }

        if (this.cancelled.getAsBoolean() || System.nanoTime() > this.deadline) {
            this.blocked = true;
            return false;
        }

        return true;
    }
}
