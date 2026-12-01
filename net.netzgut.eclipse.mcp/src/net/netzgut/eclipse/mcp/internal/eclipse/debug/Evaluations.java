package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.ISourceLocator;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.eval.EvaluationManager;
import org.eclipse.jdt.debug.eval.IAstEvaluationEngine;
import org.eclipse.jdt.debug.eval.IEvaluationResult;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Evaluates Java expressions in a frame of a stop, and keeps their results for [Values].
///
/// A result gets a name such as `$1`, which a path for `get_variables` may start with. It stays valid until its stop
/// ends: the JVM does not collect a result object before. Names are not reused while Eclipse runs.
///
/// An evaluation runs code in the debugged JVM, so side effects are real. Breakpoints do not stop it, and it prints
/// nothing to the console.
@NullMarked
public final class Evaluations {

    /// How long an evaluation may run when the caller names no limit.
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /// How long one `toString()` may run.
    public static final Duration TO_STRING_TIMEOUT = Duration.ofSeconds(5);

    /// How long every `toString()` of one describer may run together.
    public static final Duration TO_STRING_TOTAL = Duration.ofSeconds(60);

    /// Stops whose results are kept. Older ones are released.
    static final int KEPT_STOPS = 100;

    private static final long   POLL_MILLIS = 100;
    private static final String VOID        = "void";

    /// How an evaluation ended.
    public sealed interface Outcome {

        /// The expression has a value, kept under `name`.
        record Value(String name, //
                     Values.Slot slot)
            implements
                Outcome {
        }

        /// The expression has no value, such as a call of a `void` method.
        record NoValue() implements Outcome {
        }

        /// The expression did not compile.
        record Invalid(List<String> errors) implements Outcome {
        }

        /// The expression threw.
        ///
        /// @param exception the type of the exception, absent when JDT did not tell
        /// @param message its message, absent when it has none or JDT did not tell
        record Threw(@Nullable String exception, @Nullable String message, String detail) implements Outcome {
        }

        /// The time ran out or the caller gave up.
        ///
        /// @param ended whether the evaluation was ended in the JVM
        record TimedOut(boolean ended) implements Outcome {
        }
    }

    /// The value of an expression for an assignment, or why there is none.
    public sealed interface Assignable {

        /// The expression's value. The JVM does not collect it until [Evaluations#release(IJavaObject)] is called.
        record Ready(IJavaValue value) implements Assignable {
        }

        /// The expression has no value: it has none, does not compile, threw, or ran too long.
        record Failed(Outcome outcome) implements Assignable {
        }
    }

    private record Kept(String name, IJavaValue value) {
    }

    private final Stops                    stops;
    private final AtomicInteger            counter = new AtomicInteger();
    private final Map<String, Deque<Kept>> kept    = new LinkedHashMap<>();

    public Evaluations(Stops stops) {
        this.stops = stops;
    }

    /// Evaluates the expression in the frame of the stop and waits for the result.
    ///
    /// @param cancelled whether the caller gave up; checked while waiting
    /// @param elements reads the elements of a result that is a collection or map
    /// @throws DebugException when the evaluation cannot start, such as in a thread that is evaluating already
    public Outcome evaluate(Stops.Stop stop,
                            IJavaStackFrame frame,
                            String expression,
                            Duration timeout,
                            BooleanSupplier cancelled,
                            JdiValues.Elements elements) throws DebugException {
        releaseEnded();

        IJavaProject project = requireProject(frame, stop.launch());
        IJavaDebugTarget target = (IJavaDebugTarget) frame.getDebugTarget();
        IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(project, target);
        CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
        done.whenComplete((_, _) -> engine.dispose());

        engine.evaluate(expression,
                        frame,
                        done::complete,
                        DebugEvent.EVALUATION_IMPLICIT | IAstEvaluationEngine.DISABLE_GC_ON_RESULT,
                        false);

        IEvaluationResult result = await(done, timeout, cancelled);
        if (result == null) {
            return new Outcome.TimedOut(abandon(done, stop.thread()));
        }

        return outcome(stop, result, elements);
    }

    /// Evaluates the expression in the frame of the stop for an assignment and waits for the value. Unlike
    /// [#evaluate], the value is not kept as a result.
    ///
    /// @throws DebugException when the evaluation cannot start, such as in a thread that is evaluating already
    public Assignable assignable(Stops.Stop stop,
                                 IJavaStackFrame frame,
                                 String expression,
                                 Duration timeout,
                                 BooleanSupplier cancelled) throws DebugException {
        IJavaProject project = requireProject(frame, stop.launch());
        IJavaDebugTarget target = (IJavaDebugTarget) frame.getDebugTarget();
        IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(project, target);
        CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
        done.whenComplete((_, _) -> engine.dispose());

        engine.evaluate(expression,
                        frame,
                        done::complete,
                        DebugEvent.EVALUATION_IMPLICIT | IAstEvaluationEngine.DISABLE_GC_ON_RESULT,
                        false);

        IEvaluationResult result = await(done, timeout, cancelled);
        if (result == null) {
            return new Assignable.Failed(new Outcome.TimedOut(abandon(done, stop.thread())));
        }

        if (result.hasErrors()) {
            DebugException exception = result.getException();
            return new Assignable.Failed(exception != null ? threw(exception)
                                                           : new Outcome.Invalid(List.of(result.getErrorMessages())));
        }

        IJavaValue value = result.getValue();
        if (value == null || VOID.equals(value.getReferenceTypeName())) {
            return new Assignable.Failed(new Outcome.NoValue());
        }

        return new Assignable.Ready(value);
    }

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

    /// A describer that calls `toString()` on each object in the thread of the stop.
    ///
    /// Each call may run [#TO_STRING_TIMEOUT], and all of them together [#TO_STRING_TOTAL]. A call that throws or runs
    /// too long is described as failed. After a call that ran too long, the thread may still run it, so the describer
    /// calls nothing more.
    ///
    /// @param frame a frame of the stop, whose project compiles the calls
    /// @param cancelled whether the caller gave up; checked before each call and while waiting
    /// @throws DebugException when no Java project provides the frame's source
    public Values.Describer describer(Stops.Stop stop, //
                                      IJavaStackFrame frame,
                                      BooleanSupplier cancelled) throws DebugException {
        IJavaProject project = requireProject(frame, stop.launch());
        IJavaDebugTarget target = (IJavaDebugTarget) frame.getDebugTarget();

        return new ToStringDescriber(project,
                                     target,
                                     stop.thread(),
                                     System.nanoTime() + TO_STRING_TOTAL.toNanos(),
                                     cancelled);
    }

    /// Calls `toString()` in a thread, one object after the other.
    private static final class ToStringDescriber implements Values.Describer {

        private static final String SNIPPET = "toString()";

        private final IJavaProject     project;
        private final IJavaDebugTarget target;
        private final IJavaThread      thread;
        private final long             deadline;
        private final BooleanSupplier  cancelled;
        private @Nullable String       blocked;

        ToStringDescriber(IJavaProject project,
                          IJavaDebugTarget target,
                          IJavaThread thread,
                          long deadline,
                          BooleanSupplier cancelled) {
            this.project = project;
            this.target = target;
            this.thread = thread;
            this.deadline = deadline;
            this.cancelled = cancelled;
        }

        @Override
        public Values.@Nullable Description describe(Values.Value value) {
            IJavaObject object = JdiValues.objectOf(value);
            if (object == null) {
                return null;
            }

            String refusal = refusal();
            if (refusal != null) {
                return new Values.Description.Failed(refusal);
            }

            IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(this.project, this.target);
            CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
            done.whenComplete((_, _) -> engine.dispose());

            IEvaluationResult result;
            try {
                engine.evaluate(SNIPPET, object, this.thread, done::complete, DebugEvent.EVALUATION_IMPLICIT, false);
                result = await(done, TO_STRING_TIMEOUT, this.cancelled);
            }
            catch (DebugException e) {
                return new Values.Description.Failed("toString() could not run: " + e.getStatus().getMessage());
            }

            if (result == null) {
                end(this.thread);
                this.blocked = "not called: an earlier toString() did not finish";
                return new Values.Description.Failed("toString() ran longer than %d seconds".formatted(TO_STRING_TIMEOUT.toSeconds()));
            }

            return description(result);
        }

        /// Why no more calls are made, absent while they may.
        private @Nullable String refusal() {
            if (this.blocked == null && this.cancelled.getAsBoolean()) {
                this.blocked = "not called: the call was cancelled";
            }

            if (this.blocked == null && System.nanoTime() > this.deadline) {
                this.blocked =
                    "not called: toString() ran %d seconds in this call already".formatted(TO_STRING_TOTAL.toSeconds());
            }

            return this.blocked;
        }

        private static Values.Description description(IEvaluationResult result) {
            if (result.hasErrors()) {
                DebugException exception = result.getException();
                if (exception == null) {
                    return new Values.Description.Failed("toString() does not compile: "
                                                         + String.join(" ", result.getErrorMessages()));
                }

                Outcome.Threw threw = threw(exception);
                String type = threw.exception();
                if (type == null) {
                    return new Values.Description.Failed("toString() failed: " + threw.detail());
                }

                String message = threw.message();
                return new Values.Description.Failed("toString() threw "
                                                     + type
                                                     + (message == null ? "" : ": " + message));
            }

            IJavaValue value = result.getValue();
            try {
                if (value == null || value.isNull()) {
                    return new Values.Description.Text("null", null);
                }

                return new Values.Description.Text(value.getValueString(), null);
            }
            catch (DebugException e) {
                return new Values.Description.Failed("toString() returned a value that cannot be read: "
                                                     + e.getStatus().getMessage());
            }
        }
    }

    /// The kept results of a stop, oldest first. Empty once the stop ended.
    ///
    /// @param elements reads the elements of a result that is a collection or map
    public synchronized List<Values.Slot> results(String stopId, //
                                                  JdiValues.Elements elements) throws DebugException {
        releaseEnded();

        Deque<Kept> results = this.kept.get(stopId);
        if (results == null) {
            return List.of();
        }

        List<Values.Slot> slots = new ArrayList<>();
        for (Kept result : results) {
            slots.add(new Values.Slot(result.name(), null, JdiValues.value(result.value(), elements)));
        }

        return slots;
    }

    /// Forgets every kept result at once. The returned task lets the JVMs collect them; it calls them, so it may
    /// run later.
    public synchronized Runnable takeAll() {
        List<Deque<Kept>> taken = List.copyOf(this.kept.values());
        this.kept.clear();
        return () -> taken.forEach(Evaluations::release);
    }

    private Outcome outcome(Stops.Stop stop, //
                            IEvaluationResult result,
                            JdiValues.Elements elements) throws DebugException {
        if (result.hasErrors()) {
            DebugException exception = result.getException();
            if (exception != null) {
                return threw(exception);
            }

            return new Outcome.Invalid(List.of(result.getErrorMessages()));
        }

        IJavaValue value = result.getValue();
        if (value == null || VOID.equals(value.getReferenceTypeName())) {
            return new Outcome.NoValue();
        }

        String name = "$" + this.counter.incrementAndGet();
        Values.Slot slot = new Values.Slot(name, null, JdiValues.value(value, elements));
        keep(stop.id(), new Kept(name, value));

        return new Outcome.Value(name, slot);
    }

    private synchronized void keep(String stopId, //
                                   Kept result) {
        this.kept.computeIfAbsent(stopId, _ -> new ArrayDeque<>()).add(result);

        Iterator<Map.Entry<String, Deque<Kept>>> oldest = this.kept.entrySet().iterator();
        while (this.kept.size() > KEPT_STOPS && oldest.hasNext()) {
            release(oldest.next().getValue());
            oldest.remove();
        }
    }

    /// Releases the results of stops that ended.
    private synchronized void releaseEnded() {
        Iterator<Map.Entry<String, Deque<Kept>>> entries = this.kept.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, Deque<Kept>> entry = entries.next();
            if (this.stops.find(entry.getKey()) == null) {
                release(entry.getValue());
                entries.remove();
            }
        }
    }

    private static void release(Deque<Kept> results) {
        for (Kept result : results) {
            if (result.value() instanceof IJavaObject object) {
                release(object);
            }
        }
    }

    /// Lets the JVM collect an object that an evaluation kept from it.
    public static void release(IJavaObject object) {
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

    private static IJavaProject requireProject(IJavaStackFrame frame, //
                                               ILaunch launch) throws DebugException {
        IJavaProject project = project(frame, launch);
        if (project == null) {
            throw new DebugException(Status.error("No Java project provides the source of "
                                                  + frame.getDeclaringTypeName()));
        }

        return project;
    }

    /// The Java project whose classpath compiles the expression: the project of the frame's source, or of the
    /// launch configuration.
    static @Nullable IJavaProject project(IJavaStackFrame frame, //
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

    /// What an exception thrown by the expression says.
    ///
    /// JDT reports it as a JDI `InvocationException`, which this bundle cannot import, so its type and message are read
    /// through the public JDI interfaces by reflection. Without them, JDT's message stands alone.
    static Outcome.Threw threw(DebugException exception) {
        String detail = exception.getStatus().getMessage();
        Throwable cause = exception.getStatus().getException();
        if (cause == null || cause.getClass().getName().equals("com.sun.jdi.InvocationException") == false) {
            return new Outcome.Threw(null, null, detail);
        }

        Object thrown = call(cause, "exception");
        Object type = thrown == null ? null : call(thrown, "referenceType");
        Object typeName = type == null ? null : call(type, "name");
        Object field = type == null ? null : call(type, "fieldByName", "detailMessage");
        Object message = field == null || thrown == null ? null : call(thrown, "getValue", field);
        Object text = message == null ? null : call(message, "value");

        return new Outcome.Threw(typeName instanceof String name ? name : null,
                                 text instanceof String string ? string : null,
                                 detail);
    }

    /// Calls a public interface method by name, absent when there is none or it fails.
    private static @Nullable Object call(Object target, //
                                         String name,
                                         Object... arguments) {
        for (Method method : publicInterfaceMethods(target.getClass())) {
            if (method.getName().equals(name) && method.getParameterCount() == arguments.length) {
                try {
                    return method.invoke(target, arguments);
                }
                catch (ReflectiveOperationException | IllegalArgumentException _) {
                    // Try an overload, or give up below
                }
            }
        }

        return null;
    }

    private static List<Method> publicInterfaceMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        Deque<Class<?>> open = new ArrayDeque<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (Modifier.isPublic(current.getModifiers())) {
                methods.addAll(List.of(current.getMethods()));
            }
            open.addAll(List.of(current.getInterfaces()));
        }

        while (open.isEmpty() == false) {
            Class<?> next = open.pop();
            if (Modifier.isPublic(next.getModifiers())) {
                methods.addAll(List.of(next.getMethods()));
            }
            open.addAll(List.of(next.getInterfaces()));
        }

        return methods;
    }
}
