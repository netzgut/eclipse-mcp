package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.debug.core.sourcelookup.ISourceLookupDirector;
import org.eclipse.jdi.TimeoutException;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.jdt.internal.debug.core.model.JDIDebugTarget;
import org.eclipse.jdt.internal.debug.core.model.JDIThread;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectCollectedException;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.StackFrame;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;

/// The threads of a debug launch, read through JDI: their states, and in a dump their stacks and monitors.
///
/// A dump suspends the JVM through JDI and resumes it once it is read. JDI counts suspensions per thread, so a thread
/// that was stopped before stays stopped. A JDI suspend raises no debug event, so [Stops] gives the dumped threads no
/// stop.
///
/// Uses JDT's internal `JDIDebugTarget` and `JDIThread` to reach the JDI objects behind the model.
@NullMarked
public final class ThreadDump {

    private static final String NO_ANSWER = "The JVM did not answer within Eclipse's timeout.";

    /// A thread's state, as JDI reports it.
    public enum State {
        RUNNING,
        SLEEPING,
        WAITING,

        /// Blocked on entering a monitor.
        MONITOR,
        ZOMBIE,
        NOT_STARTED,
        UNKNOWN;

        /// The state as the agent reads it, such as `not started`.
        public String label() {
            return name().toLowerCase(Locale.ROOT).replace('_', ' ');
        }

        static State of(int status) {
            return switch (status) {
                case ThreadReference.THREAD_STATUS_RUNNING -> RUNNING;
                case ThreadReference.THREAD_STATUS_SLEEPING -> SLEEPING;
                case ThreadReference.THREAD_STATUS_WAIT -> WAITING;
                case ThreadReference.THREAD_STATUS_MONITOR -> MONITOR;
                case ThreadReference.THREAD_STATUS_ZOMBIE -> ZOMBIE;
                case ThreadReference.THREAD_STATUS_NOT_STARTED -> NOT_STARTED;
                default -> UNKNOWN;
            };
        }
    }

    /// A thread as listed.
    ///
    /// @param jvm the index of the thread's JVM among the launch's debug targets
    /// @param id JDI's unique id of the thread, unique within its JVM only
    /// @param stop the thread's open stop, absent unless it is stopped
    public record Listed(int jvm, //
                         long id,
                         String name,
                         State state,
                         boolean daemon,
                         Stops.@Nullable Stop stop) {
    }

    /// A monitor: the object a `synchronized` block or method locks.
    ///
    /// @param id JDI's unique id of the object, unique within its JVM only
    public record Monitor(long id, //
                          String type) {

        /// The monitor as the agent reads it, such as `java.lang.Object (id=42)`.
        public String text() {
            return "%s (id=%d)".formatted(this.type, this.id);
        }
    }

    /// A frame of a dumped thread.
    ///
    /// @param method the method as `com.x.Foo.bar(String, int)`, with a constructor named after its type
    /// @param line the line, or -1 when the class has no line numbers
    /// @param file the source file in the workspace, absent when the launch's source lookup finds none
    public record Frame(int index, //
                        String method,
                        int line,
                        @Nullable IFile file) {
    }

    /// A thread as dumped.
    ///
    /// @param moreFrames the frames below the listed ones
    /// @param holds the monitors the thread holds, empty without monitor information
    /// @param waitsFor the monitor the thread waits to enter, or waits on in `Object.wait()`
    /// @param owner the id of the thread that holds `waitsFor`, absent when none does
    public record Dumped(Listed thread, //
                        List<Frame> frames,
                        int moreFrames,
                        List<Monitor> holds,
                        @Nullable Monitor waitsFor,
                        @Nullable Long owner) {

        public Dumped {
            frames = List.copyOf(frames);
            holds = List.copyOf(holds);
        }
    }

    /// A deadlock among the threads of one JVM.
    ///
    /// @param jvm the index of the JVM among the launch's debug targets
    public record Deadlock(int jvm, //
                           Deadlocks.Cycle cycle) {
    }

    /// The dump of a launch.
    ///
    /// @param monitors whether the JVM gave monitor information; without it, `holds`, `waitsFor` and `deadlocks` are
    ///            empty
    public record Dump(List<Dumped> threads, //
                       boolean monitors,
                       List<Deadlock> deadlocks) {

        public Dump {
            threads = List.copyOf(threads);
            deadlocks = List.copyOf(deadlocks);
        }
    }

    /// A frame as read while the JVM is suspended. Its file is looked up after the JVM runs again.
    record RawFrame(String method, //
                            int line,
                            String sourcePath) {
    }

    record RawThread(Listed thread, //
                             List<RawFrame> frames,
                             int moreFrames,
                             List<Monitor> holds,
                             @Nullable Monitor waitsFor,
                             @Nullable Long owner) {
    }

    /// A thread of the model with the JDI thread behind it.
    private record Pair(JDIThread model, //
                        ThreadReference jdi) {
    }

    private ThreadDump() {
        // Static functions only
    }

    /// The threads of a launch without JVM system threads, read without suspending anything.
    public static List<Listed> list(ILaunch launch, //
                                    Stops stops) throws DebugException {
        List<Listed> listed = new ArrayList<>();
        try {
            IDebugTarget[] targets = launch.getDebugTargets();
            for (int jvm = 0; jvm < targets.length; jvm++) {
                for (Pair pair : threads(targets[jvm], stops)) {
                    listed.add(listed(jvm, pair, stops));
                }
            }
        }
        catch (VMDisconnectedException _) {
            throw disconnected();
        }
        catch (TimeoutException _) {
            throw failure(NO_ANSWER);
        }

        return listed;
    }

    /// Suspends the JVM of a launch, reads each thread's top `listedFrames` frames and its monitors, and resumes it.
    public static Dump dump(ILaunch launch, //
                            Stops stops,
                            int listedFrames) throws DebugException {
        List<List<RawThread>> raw = new ArrayList<>();
        boolean monitors = true;
        try {
            IDebugTarget[] targets = launch.getDebugTargets();
            for (int index = 0; index < targets.length; index++) {
                int jvm = index;
                if (targets[jvm] instanceof JDIDebugTarget target && target.getVM() instanceof VirtualMachine vm) {
                    boolean supported = target.supportsMonitorInformation();
                    monitors &= supported;
                    List<Pair> threads = threads(target, stops);
                    raw.add(suspended(vm, threads.stream().map(Pair::jdi).toList(), () -> {
                        List<RawThread> read = new ArrayList<>();
                        for (Pair pair : threads) {
                            RawThread thread = read(jvm, pair, stops, listedFrames, supported);
                            if (thread != null) {
                                read.add(thread);
                            }
                        }
                        return read;
                    }));
                }
            }
        }
        catch (VMDisconnectedException _) {
            throw disconnected();
        }
        catch (TimeoutException _) {
            throw failure(NO_ANSWER);
        }

        return new Dump(resolve(raw.stream().flatMap(List::stream).toList(), launch), monitors, deadlocks(raw));
    }

    /// Reads while the JVM is suspended, and resumes it afterwards.
    ///
    /// Eclipse's JDI gives up on a request after its timeout, but the JVM may still carry out a suspend it answers late.
    /// The suspend counts of `probes`, read before and after, tell whether it did; then the JVM is resumed before the
    /// refusal.
    static <T> T suspended(VirtualMachine vm, //
                           List<ThreadReference> probes,
                           Read<T> read) throws DebugException {
        List<Probe> before = new ArrayList<>();
        for (ThreadReference probe : probes) {
            try {
                before.add(new Probe(probe, probe.suspendCount()));
            }
            catch (ObjectCollectedException _) {
                // An ended thread tells nothing
            }
        }

        try {
            vm.suspend();
        }
        catch (TimeoutException _) {
            Boolean applied = applied(before);
            if (applied == null) {
                throw failure(("The JVM did not answer the suspend in time, nor whether it took effect. Its threads may "
                               + "be left suspended; get_threads without dump shows their states."));
            }
            if (applied) {
                vm.resume();
                throw failure("The JVM answered the suspend late. It was resumed, and nothing was read; try again.");
            }

            throw failure("The JVM did not answer the suspend in time. Nothing was suspended or read.");
        }

        try {
            return read.read();
        }
        finally {
            vm.resume();
        }
    }

    /// What is read while the JVM is suspended.
    @FunctionalInterface
    interface Read<T> {

        T read() throws DebugException;
    }

    /// A thread and its suspend count before the suspend.
    private record Probe(ThreadReference thread, //
                         int count) {
    }

    /// Whether a suspend took effect after all: a probe's suspend count rose. Absent when no probe answers.
    private static @Nullable Boolean applied(List<Probe> before) {
        for (Probe probe : before) {
            try {
                return probe.thread().suspendCount() > probe.count();
            }
            catch (ObjectCollectedException _) {
                // Ask the next probe
            }
            catch (TimeoutException _) {
                return null;
            }
        }

        return null;
    }

    private static List<Pair> threads(IDebugTarget target, //
                                      Stops stops) throws DebugException {
        List<Pair> pairs = new ArrayList<>();
        for (IThread thread : target.getThreads()) {
            if (thread instanceof JDIThread model
                && model.isTerminated() == false
                && (model.isSystemThread() == false || stops.ofThread(model) != null)
                && model.getUnderlyingThread() instanceof ThreadReference jdi) {
                pairs.add(new Pair(model, jdi));
            }
        }

        return pairs;
    }

    private static Listed listed(int jvm, //
                                 Pair pair,
                                 Stops stops) throws DebugException {
        int status;
        try {
            status = pair.jdi().status();
        }
        catch (ObjectCollectedException _) {
            status = ThreadReference.THREAD_STATUS_ZOMBIE;
        }

        return new Listed(jvm,
                          pair.jdi().uniqueID(),
                          pair.model().getName(),
                          State.of(status),
                          daemon(pair),
                          stops.ofThread(pair.model()));
    }

    /// Whether the thread is a daemon. Since Java 19 the flag is in the thread's `holder`, where JDT does not look.
    private static boolean daemon(Pair pair) throws DebugException {
        try {
            ThreadReference thread = pair.jdi();
            if (thread.referenceType().fieldByName("holder") instanceof Field holder
                && thread.getValue(holder) instanceof ObjectReference fields
                && fields.referenceType().fieldByName("daemon") instanceof Field daemon
                && fields.getValue(daemon) instanceof BooleanValue value) {
                return value.value();
            }
        }
        catch (ObjectCollectedException _) {
            return false;
        }

        return pair.model().isDaemon();
    }

    /// Reads a thread while the JVM is suspended; absent when it ended meanwhile.
    private static @Nullable RawThread read(int jvm, //
                                            Pair pair,
                                            Stops stops,
                                            int listedFrames,
                                            boolean monitors) throws DebugException {
        try {
            ThreadReference jdi = pair.jdi();
            Listed thread = listed(jvm, pair, stops);

            List<StackFrame> all = jdi.frames();
            int listed = Math.min(all.size(), listedFrames);
            List<RawFrame> frames = new ArrayList<>();
            for (StackFrame frame : all.subList(0, listed)) {
                frames.add(frame(frame.location()));
            }

            List<Monitor> holds = new ArrayList<>();
            Monitor waitsFor = null;
            Long owner = null;
            if (monitors) {
                for (ObjectReference held : jdi.ownedMonitors()) {
                    holds.add(monitor(held));
                }

                ObjectReference contended = jdi.currentContendedMonitor();
                if (contended != null) {
                    waitsFor = monitor(contended);
                    ThreadReference holder = contended.owningThread();
                    owner = holder == null ? null : holder.uniqueID();
                }
            }

            return new RawThread(thread, frames, all.size() - listed, holds, waitsFor, owner);
        }
        catch (IncompatibleThreadStateException | ObjectCollectedException _) {
            // The thread ended or was not suspended after all; it has nothing to dump
            return null;
        }
    }

    private static RawFrame frame(Location location) {
        Method method = location.method();
        String type = method.declaringType().name();
        String name = method.isConstructor() ? type.substring(type.lastIndexOf('.') + 1) : method.name();
        List<String> parameters = new ArrayList<>();
        for (String parameter : method.argumentTypeNames()) {
            parameters.add(parameter.substring(parameter.lastIndexOf('.') + 1));
        }

        String sourcePath;
        try {
            sourcePath = location.sourcePath();
        }
        catch (AbsentInformationException _) {
            int nested = type.indexOf('$');
            sourcePath = (nested < 0 ? type : type.substring(0, nested)).replace('.', '/') + ".java";
        }

        return new RawFrame("%s.%s(%s)".formatted(type, name, String.join(", ", parameters)),
                            location.lineNumber(),
                            sourcePath);
    }

    private static Monitor monitor(ObjectReference object) {
        return new Monitor(object.uniqueID(), object.referenceType().name());
    }

    /// The threads with each frame's file looked up through the launch's source lookup.
    private static List<Dumped> resolve(List<RawThread> raw, //
                                        ILaunch launch) {
        Map<String, @Nullable IFile> files = new HashMap<>();
        List<Dumped> dumped = new ArrayList<>();
        for (RawThread thread : raw) {
            List<Frame> frames = new ArrayList<>();
            for (RawFrame frame : thread.frames()) {
                IFile file = files.computeIfAbsent(frame.sourcePath(), path -> file(launch, path));
                frames.add(new Frame(frames.size(), frame.method(), frame.line(), file));
            }

            dumped.add(new Dumped(thread.thread(),
                                  frames,
                                  thread.moreFrames(),
                                  thread.holds(),
                                  thread.waitsFor(),
                                  thread.owner()));
        }

        return dumped;
    }

    private static @Nullable IFile file(ILaunch launch, //
                                        String sourcePath) {
        if (launch.getSourceLocator() instanceof ISourceLookupDirector director) {
            try {
                for (Object element : director.findSourceElements(sourcePath)) {
                    if (element instanceof IFile file) {
                        return file;
                    }
                }
            }
            catch (CoreException _) {
                // A frame without a file is still worth listing
            }
        }

        return null;
    }

    /// The cycles among the threads blocked on entering a monitor, per JVM, as ids are unique within a JVM only.
    ///
    /// @param jvms the threads read from each JVM of the launch, in the order of its debug targets
    static List<Deadlock> deadlocks(List<List<RawThread>> jvms) {
        List<Deadlock> deadlocks = new ArrayList<>();
        for (List<RawThread> threads : jvms) {
            for (Deadlocks.Cycle cycle : cycles(threads)) {
                deadlocks.add(new Deadlock(threads.getFirst().thread().jvm(), cycle));
            }
        }

        return deadlocks;
    }

    private static List<Deadlocks.Cycle> cycles(List<RawThread> raw) {
        Map<Long, Long> waitsFor = new HashMap<>();
        Map<Long, Long> owners = new HashMap<>();
        for (RawThread thread : raw) {
            for (Monitor held : thread.holds()) {
                owners.put(held.id(), thread.thread().id());
            }

            Monitor monitor = thread.waitsFor();
            Long owner = thread.owner();
            if (thread.thread().state() == State.MONITOR && monitor != null) {
                waitsFor.put(thread.thread().id(), monitor.id());
                if (owner != null) {
                    owners.put(monitor.id(), owner);
                }
            }
        }

        return Deadlocks.find(waitsFor, owners);
    }

    private static DebugException failure(String message) {
        return new DebugException(new Status(IStatus.ERROR, JDIDebugModel.getPluginIdentifier(), message));
    }

    private static DebugException disconnected() {
        return new DebugException(new Status(IStatus.ERROR,
                                             JDIDebugModel.getPluginIdentifier(),
                                             "The JVM disconnected while its threads were read."));
    }
}
