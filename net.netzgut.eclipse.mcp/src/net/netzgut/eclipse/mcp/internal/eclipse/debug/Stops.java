package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.IDebugElement;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.jdt.debug.core.IJavaExceptionBreakpoint;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Gives every suspension of a Java thread an id such as `S7`, a stop. A stop ends when its thread runs again or ends.
/// Ids are not reused while Eclipse runs.
///
/// A thread counts as stopped only after a debug event announced its suspension: a suspend of the thread, or of its
/// whole target. A new JVM starts with every thread suspended and Eclipse resumes them at once without such an event, so
/// those threads never get a stop. After each debug event, the threads of the launch it concerns are compared with the
/// open stops: a stopped thread without a stop gets one, and a stop whose thread runs again ends. Events of an
/// evaluation are ignored, so a thread that only runs to evaluate an expression keeps its stop.
@NullMarked
public final class Stops implements IDebugEventSetListener {

    /// How many ended stops are remembered, to explain a call that names one.
    static final int KEPT_ENDED = 500;

    /// Why a thread stopped.
    public enum Kind {
        /// At a line or method-entry breakpoint.
        BREAKPOINT,

        /// At an exception breakpoint.
        EXCEPTION,

        /// At the end of a step.
        STEP,

        /// Suspended by a request, such as the `suspend` tool or the Debug view.
        SUSPEND
    }

    /// Why a thread stopped.
    ///
    /// @param breakpoint the id of the agent breakpoint, absent for any other breakpoint and for a stop without a
    ///            breakpoint
    /// @param eclipse whether Eclipse's own breakpoint stopped the thread: the suspend on uncaught exceptions or on
    ///            compilation errors, which no breakpoint list shows
    /// @param exception the type of the exception that was thrown, at an exception breakpoint
    public record Reason(Kind kind, //
                         @Nullable String breakpoint,
                         boolean eclipse,
                         @Nullable String exception) {
    }

    /// One suspension of a thread.
    public record Stop(String id, //
                       int number,
                       ILaunch launch,
                       IJavaThread thread,
                       Reason reason) {
    }

    private final AtomicInteger     counter = new AtomicInteger();
    private final Map<String, Stop> open    = new LinkedHashMap<>();
    private final Map<String, Stop> ended   = new LinkedHashMap<>();

    /// The threads whose last announced change was a suspension. Guarded by this.
    private final Set<IThread> announced = Collections.newSetFromMap(new WeakHashMap<>());

    public void start() {
        DebugPlugin.getDefault().addDebugEventListener(this);
    }

    public void stop() {
        DebugPlugin.getDefault().removeDebugEventListener(this);
    }

    /// The open stops of a launch, oldest first.
    public synchronized List<Stop> of(ILaunch launch) {
        return this.open.values() //
                        .stream() //
                        .filter(stop -> stop.launch() == launch) //
                        .toList();
    }

    /// The open stop of a thread, absent when it runs.
    public synchronized @Nullable Stop ofThread(IThread thread) {
        for (Stop stop : this.open.values()) {
            if (stop.thread() == thread) {
                return stop;
            }
        }

        return null;
    }

    /// The open stop with that id.
    public synchronized @Nullable Stop find(String id) {
        return this.open.get(id);
    }

    /// Whether the stop with that id existed and has ended.
    public synchronized boolean hasEnded(String id) {
        return this.ended.containsKey(id);
    }

    /// The open stops of a launch. Waits up to `wait` for one when there is none, and returns early when the launch
    /// ends or `cancelled` says so.
    public List<Stop> await(ILaunch launch, //
                            Duration wait,
                            BooleanSupplier cancelled) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        synchronized (this) {
            List<Stop> stops = of(launch);
            while (stops.isEmpty() && launch.isTerminated() == false && cancelled.getAsBoolean() == false) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    break;
                }

                waitSlice(left);
                stops = of(launch);
            }

            return stops;
        }
    }

    /// The open stops of a launch once every application thread has one. Waits up to `wait` for the threads to report
    /// their suspension, and returns early when the launch ends or `cancelled` says so. JVM system threads are not
    /// waited for.
    public List<Stop> awaitAll(ILaunch launch, //
                               Duration wait,
                               BooleanSupplier cancelled) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        synchronized (this) {
            while (launch.isTerminated() == false
                   && cancelled.getAsBoolean() == false
                   && everyThreadStopped(launch) == false) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    break;
                }

                waitSlice(left);
            }

            return of(launch);
        }
    }

    /// Whether every live application thread of the launch has an open stop.
    private boolean everyThreadStopped(ILaunch launch) {
        for (IDebugTarget target : launch.getDebugTargets()) {
            if (target.isTerminated()) {
                continue;
            }

            try {
                for (IThread thread : target.getThreads()) {
                    if (thread instanceof IJavaThread java
                        && java.isTerminated() == false
                        && java.isSystemThread() == false
                        && ofThread(java) == null) {
                        return false;
                    }
                }
            }
            catch (DebugException _) {
                // A target that cannot list its threads has none to wait for
            }
        }

        return true;
    }

    /// Waits for a stop that is not among `known`: of one thread when `thread` is given, else of any thread of the
    /// launch. Returns early when the thread or the launch ends, or `cancelled` says so.
    ///
    /// @return the new stop, absent when none came
    public @Nullable Stop awaitNew(ILaunch launch,
                                   Set<String> known,
                                   @Nullable IThread thread,
                                   Duration wait,
                                   BooleanSupplier cancelled) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        synchronized (this) {
            while (true) {
                for (Stop stop : of(launch)) {
                    if (known.contains(stop.id()) == false && (thread == null || stop.thread() == thread)) {
                        return stop;
                    }
                }

                boolean ended = launch.isTerminated() || thread != null && thread.isTerminated();
                long left = deadline - System.nanoTime();
                if (ended || left <= 0 || cancelled.getAsBoolean()) {
                    return null;
                }

                waitSlice(left);
            }
        }
    }

    /// Waits until notified, at most `left` nanoseconds and at least 1 millisecond. A stop or the end of a launch
    /// notifies; a slice of at most 200 milliseconds catches a cancellation.
    private void waitSlice(long left) throws InterruptedException {
        wait(Math.clamp(Duration.ofNanos(left).toMillis(), 1, 200));
    }

    /// Brings the stops of a launch in line with its threads now, without waiting for the next event.
    public void refresh(ILaunch launch) {
        reconcile(launch, null);
    }

    @Override
    public void handleDebugEvents(DebugEvent @Nullable [] events) {
        if (events == null) {
            return;
        }

        synchronized (this) {
            for (DebugEvent event : events) {
                if (event == null || event.isEvaluation()) {
                    continue;
                }

                record(event);
            }
        }

        Set<ILaunch> launches = new HashSet<>();
        for (DebugEvent event : events) {
            if (event != null && event.getSource() instanceof IDebugElement element && element.getLaunch() != null) {
                launches.add(element.getLaunch());
            }
        }

        for (ILaunch launch : launches) {
            DebugEvent cause = null;
            for (DebugEvent event : events) {
                if (event == null || event.getKind() != DebugEvent.SUSPEND) {
                    continue;
                }

                cause = event;
            }

            reconcile(launch, cause);
        }
    }

    /// Notes which threads a suspend, resume or end announced.
    private void record(DebugEvent event) {
        boolean suspended = event.getKind() == DebugEvent.SUSPEND;
        if (suspended == false && event.getKind() != DebugEvent.RESUME && event.getKind() != DebugEvent.TERMINATE) {
            return;
        }

        List<IThread> threads = new ArrayList<>();
        if (event.getSource() instanceof IThread thread) {
            threads.add(thread);
        }
        else if (event.getSource() instanceof IDebugTarget target) {
            try {
                threads.addAll(List.of(target.getThreads()));
            }
            catch (DebugException _) {
                // A target that cannot list its threads announces nothing about them
            }
        }

        for (IThread thread : threads) {
            if (suspended) {
                this.announced.add(thread);
            }
            else {
                this.announced.remove(thread);
            }
        }
    }

    private synchronized void reconcile(ILaunch launch, //
                                        @Nullable DebugEvent cause) {
        Set<IThread> suspended = new HashSet<>();
        for (IDebugTarget target : launch.getDebugTargets()) {
            if (target.isTerminated()) {
                continue;
            }

            try {
                for (IThread thread : target.getThreads()) {
                    if (thread instanceof IJavaThread java && this.announced.contains(java) && counts(java)) {
                        suspended.add(java);
                    }
                }
            }
            catch (DebugException _) {
                // A target that cannot list its threads has none to stop at
            }
        }

        List<String> gone = new ArrayList<>();
        for (Stop stop : this.open.values()) {
            if (stop.launch() != launch || suspended.contains(stop.thread())) {
                continue;
            }
            gone.add(stop.id());
        }

        for (String id : gone) {
            end(id);
        }

        for (IThread thread : suspended) {
            if (ofThread(thread) == null) {
                IJavaThread java = (IJavaThread) thread;
                boolean isCause = cause != null && cause.getSource() == thread;
                int number = this.counter.incrementAndGet();
                Stop stop = new Stop("S" + number, number, launch, java, reason(java, isCause ? cause : null));
                this.open.put(stop.id(), stop);
            }
        }

        notifyAll();
    }

    /// Whether an announced thread is stopped for the agent to look at: suspended or running an evaluation, and not a
    /// system thread unless a breakpoint stopped it.
    ///
    /// A thread runs while it evaluates, such as for an expression or a collection's elements, and while it runs a
    /// method call from the Variables view. It keeps its stop, and returns to the same place afterwards.
    private static boolean counts(IJavaThread thread) {
        try {
            if (thread.isTerminated()) {
                return false;
            }

            if (thread.isSuspended() == false
                && thread.isPerformingEvaluation() == false
                && isInvokingMethod(thread) == false) {
                return false;
            }

            return thread.isSystemThread() == false || thread.getBreakpoints().length > 0;
        }
        catch (DebugException _) {
            return false;
        }
    }

    private static Reason reason(IJavaThread thread, //
                                 @Nullable DebugEvent cause) {
        for (IBreakpoint breakpoint : thread.getBreakpoints()) {
            String id = AgentBreakpoints.idOf(breakpoint);
            boolean eclipse = id == null && isRegistered(breakpoint) == false;
            if (breakpoint instanceof IJavaExceptionBreakpoint exception) {
                return new Reason(Kind.EXCEPTION, id, eclipse, thrownType(exception));
            }

            return new Reason(Kind.BREAKPOINT, id, eclipse, null);
        }

        if (cause != null && cause.getDetail() == DebugEvent.STEP_END) {
            return new Reason(Kind.STEP, null, false, null);
        }

        return new Reason(Kind.SUSPEND, null, false, null);
    }

    /// Whether the breakpoint manager knows the breakpoint. Eclipse's own breakpoints are not registered. A breakpoint
    /// that cannot tell counts as registered.
    private static boolean isRegistered(IBreakpoint breakpoint) {
        try {
            return breakpoint.isRegistered();
        }
        catch (CoreException _) {
            return true;
        }
    }

    /// The type of the exception that was thrown. A breakpoint that suspends on subclasses, such as Eclipse's on
    /// `Throwable`, stops at other types than its own. JDT keeps the exception on its breakpoint class, which is
    /// not API.
    private static String thrownType(IJavaExceptionBreakpoint breakpoint) {
        if (internal(breakpoint, "getLastException") instanceof IJavaObject thrown) {
            try {
                return thrown.getJavaType().getName();
            }
            catch (DebugException _) {
                // The breakpoint's type below
            }
        }

        return Objects.requireNonNullElse(breakpoint.getExceptionTypeName(), "an exception");
    }

    /// Whether the thread runs a method call outside an evaluation, such as one from the Variables view. JDT tells only
    /// on its thread class, which is not API.
    private static boolean isInvokingMethod(IJavaThread thread) {
        return internal(thread, "isInvokingMethod") instanceof Boolean invoking && invoking;
    }

    /// Calls a public method without parameters that JDT's classes have beyond the API. Absent when there is none or
    /// it fails.
    private static @Nullable Object internal(Object target, //
                                             String method) {
        try {
            return target.getClass().getMethod(method).invoke(target);
        }
        catch (ReflectiveOperationException | RuntimeException _) {
            return null;
        }
    }

    private void end(String id) {
        Stop stop = this.open.remove(id);
        if (stop == null) {
            return;
        }

        this.ended.put(id, stop);
        if (this.ended.size() > KEPT_ENDED) {
            String oldest = this.ended.keySet().iterator().next();
            this.ended.remove(oldest);
        }
    }

    /// The open stop of the thread an ended stop belonged to, absent when it runs.
    public synchronized @Nullable Stop successor(String endedId) {
        Stop stop = this.ended.get(endedId);
        if (stop == null) {
            return null;
        }

        return ofThread(stop.thread());
    }
}
