package net.netzgut.eclipse.mcp.internal.eclipse;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.ILaunchesListener2;
import org.eclipse.debug.core.IStreamListener;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IStreamMonitor;
import org.eclipse.debug.core.model.IStreamsProxy;
import org.eclipse.debug.core.model.IThread;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.RunOptions;

/// Gives every launch a stable id such as `L3`, records whether the agent or the user started it, and keeps its console
/// output.
///
/// A launch the registry sees appear counts as the user's, unless the agent announced it with [#expectAgent] before
/// starting it. The announcement makes the launch the agent's before its debug target installs a breakpoint.
/// [#markAgent] marks a launch after it started, for one that arrived unannounced. Ids are not reused while Eclipse
/// runs.
///
/// Eclipse removes a terminated launch when the next one starts, by default. The registry keeps the last
/// [#KEPT_REMOVED] removed agent launches for [#KEEP_REMOVED_FOR], so the agent can still read why a launch ended after
/// it restarted it. Removed user launches are dropped.
///
/// The console output comes from a listener on each process's streams. Eclipse's own console turns off the buffering of
/// those streams, so reading them later finds nothing; the listener sees every chunk.
@NullMarked
public final class LaunchRegistry implements ILaunchesListener2, IDebugEventSetListener {

    /// Who started a launch.
    public enum Origin {
        AGENT,
        USER
    }

    /// A launch with its id and origin.
    ///
    /// @param options the breakpoints that apply, for an agent launch
    /// @param removed Eclipse no longer lists the launch; the registry keeps an agent launch for a while after that, so
    ///            its console output stays readable
    public record Entry(String id,
                        int number,
                        ILaunch launch,
                        Origin origin,
                        RunOptions options,
                        ConsoleBuffer console,
                        boolean removed) {

        /// The name of the launch configuration, absent for a launch without one.
        public @Nullable String configurationName() {
            ILaunchConfiguration configuration = this.launch.getLaunchConfiguration();
            if (configuration == null) {
                return null;
            }

            return configuration.getName();
        }

        /// The exit code of the first process, once every process ended. Absent before, or without a process.
        public @Nullable Integer exitCode() {
            List<ProcessState> processes = processes();
            if (processes.isEmpty() || this.launch.isTerminated() == false) {
                return null;
            }

            return processes.getFirst().exitCode();
        }

        /// Each process of the launch: its label, whether it ended, and its exit code once it has.
        public List<ProcessState> processes() {
            List<ProcessState> states = new ArrayList<>();
            for (IProcess process : this.launch.getProcesses()) {
                Integer exitCode = null;
                if (process.isTerminated()) {
                    try {
                        exitCode = process.getExitValue();
                    }
                    catch (DebugException e) {
                        // An ended process without an exit value has none to report
                    }
                }

                states.add(new ProcessState(String.valueOf(process.getLabel()), process.isTerminated(), exitCode));
            }

            return states;
        }

        /// The first suspended thread of the launch, such as one stopped at a breakpoint. Absent when none is.
        public @Nullable Suspension suspension() {
            for (IDebugTarget target : this.launch.getDebugTargets()) {
                try {
                    if (target.isTerminated()) {
                        continue;
                    }

                    for (IThread thread : target.getThreads()) {
                        if (thread.isSuspended()) {
                            IStackFrame frame = thread.getTopStackFrame();
                            String location = frame == null ? "unknown location" : frame.getName();
                            return new Suspension(thread.getName(), location);
                        }
                    }
                }
                catch (DebugException _) {
                    // A target that cannot be asked counts as not suspended
                }
            }
            return null;
        }
    }

    /// A process of a launch.
    ///
    /// @param exitCode absent while it runs, or when Eclipse knows none
    public record ProcessState(String label, //
                               boolean terminated,
                               @Nullable Integer exitCode) {
    }

    /// A suspended thread.
    ///
    /// @param location the top stack frame as the Debug view shows it, such as `App.run() line: 12`
    public record Suspension(String thread, //
                             String location) {
    }

    /// How long an announced launch is waited for.
    static final Duration EXPECT_FOR = Duration.ofSeconds(30);

    /// A launch the agent announced and Eclipse has not added yet.
    private record Expected(String configurationName, //
                            RunOptions options,
                            Instant at) {
    }

    /// How many removed agent launches are kept.
    static final int KEPT_REMOVED = 10;

    /// How long a removed agent launch is kept.
    static final Duration KEEP_REMOVED_FOR = Duration.ofMinutes(30);

    /// A removed agent launch and when it was removed.
    private record Removed(Entry entry, //
                           Instant at) {
    }

    private final ILaunchManager      manager;
    private final Clock               clock;
    private final Map<ILaunch, Entry> entries = new ConcurrentHashMap<>();
    private final Deque<Removed>      removed = new ArrayDeque<>();
    private final AtomicInteger       counter = new AtomicInteger();
    private final Set<IProcess>       hooked  = ConcurrentHashMap.newKeySet();

    /// Guarded by itself. It takes no other lock, so it is safe inside the map's compute.
    private final List<Expected> expected = new ArrayList<>();

    /// The test runs of `run_tests`, by launch, while their launch is known.
    private final Map<ILaunch, JUnitRuns.Live> testRuns = new ConcurrentHashMap<>();

    private LaunchRegistry(ILaunchManager manager, //
                           Clock clock) {
        this.manager = manager;
        this.clock = clock;
    }

    /// Starts listening and registers the launches that already exist as the user's.
    public static LaunchRegistry start(ILaunchManager manager) {
        return start(manager, Clock.systemUTC());
    }

    /// Starts listening with a clock for the age of removed launches.
    static LaunchRegistry start(ILaunchManager manager, //
                                Clock clock) {
        LaunchRegistry registry = new LaunchRegistry(manager, clock);
        manager.addLaunchListener(registry);
        DebugPlugin.getDefault().addDebugEventListener(registry);

        for (ILaunch launch : manager.getLaunches()) {
            registry.register(launch);
        }

        return registry;
    }

    /// Stops listening.
    public void stop() {
        this.manager.removeLaunchListener(this);
        DebugPlugin.getDefault().removeDebugEventListener(this);
    }

    /// Announces that the agent is about to start a configuration. The first launch of it that Eclipse adds within
    /// [#EXPECT_FOR] is the agent's from the start, with these options.
    ///
    /// Eclipse adds a launch before it creates the launch's debug target, so the origin is known when the first
    /// breakpoint is installed. An announcement nothing consumes expires.
    ///
    /// @return withdraws this announcement while no launch has consumed it, for a start that failed or was cancelled;
    ///         afterwards it does nothing
    public Runnable expectAgent(String configurationName, //
                                RunOptions options) {
        Expected announcement = new Expected(configurationName, options, this.clock.instant());
        synchronized (this.expected) {
            this.expected.add(announcement);
        }

        return () -> {
            synchronized (this.expected) {
                this.expected.removeIf(announced -> announced == announcement);
            }
        };
    }

    /// Consumes the oldest live announcement of a configuration. Drops expired ones first.
    private @Nullable Expected claim(@Nullable String configurationName) {
        if (configurationName == null) {
            return null;
        }

        synchronized (this.expected) {
            Instant oldest = this.clock.instant().minus(EXPECT_FOR);
            this.expected.removeIf(announced -> announced.at().isBefore(oldest));

            for (Expected announced : this.expected) {
                if (announced.configurationName().equals(configurationName)) {
                    this.expected.remove(announced);
                    return announced;
                }
            }
        }

        return null;
    }

    /// Marks a launch as started by the agent, and registers it if it is new.
    ///
    /// A launch Eclipse already removed is never registered again: a kept removed entry is marked instead, and an
    /// unknown removed launch is kept as a removed agent launch.
    public synchronized Entry markAgent(ILaunch launch) {
        Entry existing = this.entries.get(launch);
        if (existing == null) {
            Removed kept = keptRemoved(launch);
            if (kept != null) {
                Entry agent = withOrigin(kept.entry(), Origin.AGENT, true);
                this.removed.remove(kept);
                this.removed.addLast(new Removed(agent, kept.at()));
                return agent;
            }

            if (Arrays.asList(this.manager.getLaunches()).contains(launch) == false) {
                Entry agent = withOrigin(newEntry(launch), Origin.AGENT, true);
                hookAll(launch, agent.console());
                keepRemoved(agent);
                return agent;
            }

            existing = register(launch);
        }

        Entry agent = withOrigin(existing, Origin.AGENT, false);
        this.entries.put(launch, agent);
        return agent;
    }

    private @Nullable Removed keptRemoved(ILaunch launch) {
        for (Removed kept : this.removed) {
            if (kept.entry().launch() == launch) {
                return kept;
            }
        }

        return null;
    }

    private static Entry withOrigin(Entry entry, //
                                    Origin origin,
                                    boolean removed) {
        return new Entry(entry.id(), //
                         entry.number(),
                         entry.launch(),
                         origin,
                         entry.options(),
                         entry.console(),
                         removed);
    }

    private Entry newEntry(ILaunch launch) {
        int number = this.counter.incrementAndGet();
        return new Entry("L" + number, //
                         number,
                         launch,
                         Origin.USER,
                         RunOptions.DEFAULT,
                         new ConsoleBuffer(),
                         false);
    }

    /// A new entry for a launch Eclipse just added: the agent's when it was announced.
    private Entry arrived(ILaunch launch) {
        Entry entry = newEntry(launch);
        Expected announced = claim(entry.configurationName());
        if (announced == null) {
            return entry;
        }

        return new Entry(entry.id(), //
                         entry.number(),
                         launch,
                         Origin.AGENT,
                         announced.options(),
                         entry.console(),
                         false);
    }

    /// Every known launch, the kept removed agent launches included, oldest first.
    public List<Entry> entries() {
        List<Entry> list = new ArrayList<>(this.entries.values());
        list.addAll(removedEntries());
        list.sort(Comparator.comparingInt(Entry::number));
        return list;
    }

    /// The entry of a launch Eclipse lists. Absent when the registry does not know it.
    public @Nullable Entry entry(ILaunch launch) {
        return this.entries.get(launch);
    }

    /// Keeps a test run under its launch, so its results stay readable after the call that started it.
    public void attachTestRun(JUnitRuns.Live run) {
        ILaunch launch = run.launch();
        if (launch != null) {
            this.testRuns.put(launch, run);
        }

        pruneTestRuns();
    }

    /// The test run of a launch, absent for a launch `run_tests` did not start. A run that is over stops listening
    /// to JUnit.
    public JUnitRuns.@Nullable Live testRun(ILaunch launch) {
        pruneTestRuns();
        JUnitRuns.Live run = this.testRuns.get(launch);
        if (run != null && run.isOver()) {
            run.close();
        }

        return run;
    }

    /// Drops the test runs whose launch the registry no longer knows. A run that is over stops listening to JUnit, and
    /// its results stay.
    private void pruneTestRuns() {
        List<ILaunch> known = entries().stream() //
                                       .map(Entry::launch) //
                                       .toList();
        this.testRuns.entrySet() //
                     .removeIf(run -> {
                         if (known.contains(run.getKey())) {
                             if (run.getValue().isOver()) {
                                 run.getValue().close();
                             }
                             return false;
                         }

                         run.getValue().close();
                         return true;
                     });
    }

    /// The launch with an id such as `L3`. Absent when unknown, or removed and no longer kept.
    public @Nullable Entry find(String id) {
        for (Entry entry : entries()) {
            if (entry.id().equals(id)) {
                return entry;
            }
        }

        return null;
    }

    /// The kept removed agent launches. Drops those older than [#KEEP_REMOVED_FOR] first.
    private synchronized List<Entry> removedEntries() {
        Instant oldest = this.clock.instant().minus(KEEP_REMOVED_FOR);
        this.removed.removeIf(kept -> kept.at().isBefore(oldest));
        return this.removed.stream() //
                           .map(Removed::entry) //
                           .toList();
    }

    private synchronized void keepRemoved(Entry entry) {
        this.removed.addLast(new Removed(withOrigin(entry, //
                                                    entry.origin(),
                                                    true),
                                         this.clock.instant()));

        while (this.removed.size() > KEPT_REMOVED) {
            this.removed.removeFirst();
        }
    }

    @Override
    public void launchesAdded(ILaunch @Nullable [] launches) {
        for (ILaunch launch : nonNull(launches)) {
            register(launch);
        }
    }

    @Override
    public synchronized void launchesRemoved(ILaunch @Nullable [] launches) {
        for (ILaunch launch : nonNull(launches)) {
            Entry entry = this.entries.remove(launch);
            if (entry != null && entry.origin() == Origin.AGENT) {
                keepRemoved(entry);
            }

            for (IProcess process : launch.getProcesses()) {
                this.hooked.remove(process);
            }
        }
    }

    @Override
    public void launchesChanged(ILaunch @Nullable [] launches) {
        // A process is added to its launch after the launch itself
        for (ILaunch launch : nonNull(launches)) {
            register(launch);
        }
    }

    @Override
    public void launchesTerminated(ILaunch @Nullable [] launches) {
        // A terminated launch keeps its id until it is removed
    }

    @Override
    public void handleDebugEvents(DebugEvent @Nullable [] events) {
        // A process gets its streams after it was added to its launch; hooking is retried on its next event
        if (events == null) {
            return;
        }

        for (DebugEvent event : events) {
            if (event != null
                && event.getSource() instanceof IProcess process
                && this.hooked.contains(process) == false) {

                ILaunch launch = process.getLaunch();
                if (launch != null) {
                    Entry entry = this.entries.get(launch);
                    if (entry != null) {
                        hookAll(launch, entry.console());
                    }
                }
            }
        }
    }

    private Entry register(ILaunch launch) {
        Entry entry = this.entries.computeIfAbsent(launch, this::arrived);
        hookAll(launch, entry.console());
        return entry;
    }

    /// Hooks every process of the launch not hooked yet. One without streams yet is tried again later.
    private void hookAll(ILaunch launch, //
                         ConsoleBuffer console) {
        for (IProcess process : launch.getProcesses()) {
            if (this.hooked.add(process) && hook(process, console) == false) {
                this.hooked.remove(process);
            }
        }
    }

    /// Copies what the streams hold so far and listens for more, under each stream monitor's lock. The monitor appends
    /// and notifies under the same lock, so no output falls between the copy and the listener.
    ///
    /// @return false when the process has no streams yet
    private static boolean hook(IProcess process, ConsoleBuffer console) {
        IStreamsProxy streams = process.getStreamsProxy();
        if (streams == null) {
            return false;
        }

        IStreamListener listener = (text, _) -> console.append(text);
        IStreamMonitor[] monitors = { streams.getOutputStreamMonitor(), streams.getErrorStreamMonitor() };
        for (IStreamMonitor monitor : monitors) {
            if (monitor != null) {
                synchronized (monitor) {
                    console.append(monitor.getContents());
                    monitor.addListener(listener);
                }
            }
        }

        return true;
    }

    private static ILaunch[] nonNull(ILaunch @Nullable [] launches) {
        if (launches == null) {
            return new ILaunch[0];
        }
        return launches;
    }
}
