package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.ISourceLocator;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.eclipse.jdt.debug.eval.IEvaluationResult;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Runs code in the thread of a stop, such as `toArray()` to read the elements of a collection.
///
/// The code runs in the debugged JVM, so side effects are real. Breakpoints do not stop it, and it prints nothing to
/// the console.
@NullMarked
public final class Evaluations {

    private static final long POLL_MILLIS = 100;

    /// A reader for the elements of collections in the thread of the stop, for one tool call. It reads nothing for a
    /// stop from a suspend, or when no project provides the frame's source.
    public ElementReader elements(Stops.Stop stop, //
                                  IJavaStackFrame frame,
                                  BooleanSupplier cancelled) {
        return new ElementReader(project(frame, stop.launch()),
                                 stop.thread(),
                                 stop.reason().kind() != Stops.Kind.SUSPEND,
                                 cancelled);
    }

    /// Lets the JVM collect an object that an evaluation kept from it.
    static void release(IJavaObject object) {
        try {
            object.enableCollection();
        }
        catch (DebugException _) {
            // The JVM ended or collected it already
        }
    }

    /// Lets the JVM collect the value of a result, when it is an object.
    static void release(IEvaluationResult result) {
        if (result.getValue() instanceof IJavaObject object) {
            release(object);
        }
    }

    /// Gives up on an evaluation that ran too long: ends it in the thread, and releases its value once it arrives, as
    /// nobody reads it any more.
    ///
    /// @return whether the evaluation was asked to end
    static boolean abandon(CompletableFuture<IEvaluationResult> done, //
                           IJavaThread thread) {
        done.thenAccept(Evaluations::release);
        return end(thread);
    }

    /// Waits for the result. Absent when the time ran out or the caller gave up.
    static @Nullable IEvaluationResult await(CompletableFuture<IEvaluationResult> done, //
                                             Duration timeout,
                                             BooleanSupplier cancelled) throws DebugException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline && cancelled.getAsBoolean() == false) {
            try {
                return done.get(POLL_MILLIS, TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException _) {
                // Check the deadline and the caller again
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return null;
            }
            catch (ExecutionException e) {
                throw new DebugException(Status.error("The evaluation failed", e.getCause()));
            }
        }

        return null;
    }

    /// Ends a running evaluation in the thread.
    ///
    /// @return whether it was ended
    private static boolean end(IJavaThread thread) {
        if (thread.canTerminateEvaluation() == false) {
            return false;
        }

        try {
            thread.terminateEvaluation();
            return true;
        }
        catch (DebugException _) {
            return false;
        }
    }

    /// The Java project whose classpath compiles the expression: the project of the frame's source, or of the
    /// launch configuration.
    private static @Nullable IJavaProject project(IJavaStackFrame frame, //
                                                  ILaunch launch) {
        ISourceLocator locator = launch.getSourceLocator();
        Object source = locator == null ? null : locator.getSourceElement(frame);
        IJavaElement element = Adapters.adapt(source, IJavaElement.class);
        if (element != null && element.getJavaProject() != null && element.getJavaProject().exists()) {
            return element.getJavaProject();
        }

        IResource resource = Adapters.adapt(source, IResource.class);
        if (resource != null) {
            IJavaProject project = JavaCore.create(resource.getProject());
            if (project.exists()) {
                return project;
            }
        }

        ILaunchConfiguration configuration = launch.getLaunchConfiguration();
        if (configuration == null) {
            return null;
        }

        try {
            return JavaRuntime.getJavaProject(configuration);
        }
        catch (CoreException _) {
            return null;
        }
    }
}
