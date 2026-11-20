package net.netzgut.eclipse.mcp.internal.eclipse;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Runs a tool's work as an Eclipse job and waits for it on the calling thread.
///
/// The job holds the given scheduling rule, so Eclipse orders it against builds and other calls that touch the same
/// resources. It shows in the Progress view, and its progress reaches the client. It stops cooperatively when the client
/// disconnects or the time runs out: its monitor then reports cancelled.
@NullMarked
public final class Jobs {

    /// The timeout of a call that sets none.
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(300L);

    /// The time a read tool has when it takes no `timeoutSeconds`.
    public static final Duration READ_TIMEOUT = Duration.ofSeconds(120L);

    /// The longest timeout a call may set.
    public static final Duration MAX_TIMEOUT = Duration.ofSeconds(1800L);

    private static final long     POLL_MILLIS = 100L;
    private static final Duration STOP_GRACE  = Duration.ofSeconds(5L);
    private static final String   PLUGIN_ID   = "net.netzgut.eclipse.mcp";

    /// The work of a job. It should check `monitor.isCanceled()` between steps.
    @FunctionalInterface
    public interface Body<T> {

        T run(IProgressMonitor monitor) throws CoreException, ToolFailure;
    }

    /// How a job ended.
    ///
    /// A value the job returned always counts: [Completed] when it finished its work, the others when it stopped early.
    /// Work a job finished is in effect whatever the outcome.
    public sealed interface Outcome<T> {

        /// The job finished its work before anyone asked it to stop.
        record Completed<T>(T value) implements Outcome<T> {
        }

        /// The time ran out. The job was asked to stop.
        ///
        /// @param partial what the job returned when it stopped, absent when it returned nothing
        record TimedOut<T>(@Nullable T partial) implements Outcome<T> {
        }

        /// The client went away, or the user cancelled the job in Eclipse. The job was asked to stop.
        ///
        /// @param partial what the job returned when it stopped, absent when it returned nothing
        record Cancelled<T>(@Nullable T partial) implements Outcome<T> {
        }

        /// The job was asked to stop and did not end within the grace period. It may still finish its work.
        record StillRunning<T>() implements Outcome<T> {
        }
    }

    /// The end of a call's time, fixed when the call starts. Freshness waits and the job share it.
    ///
    /// @param endNanos the [System#nanoTime] value at which the time runs out
    public record Deadline(long endNanos) {

        /// A deadline `duration` from now.
        public static Deadline after(Duration duration) {
            return new Deadline(System.nanoTime() + duration.toNanos());
        }

        /// Whether the time ran out.
        public boolean passed() {
            return System.nanoTime() - this.endNanos > 0L;
        }
    }

    /// The timeout for a call's `timeoutSeconds` argument: the default when absent, at most [#MAX_TIMEOUT].
    public static Duration timeout(@Nullable Integer seconds) {
        if (seconds == null || seconds <= 0) {
            return DEFAULT_TIMEOUT;
        }

        Duration requested = Duration.ofSeconds(seconds);
        if (requested.compareTo(MAX_TIMEOUT) > 0) {
            return MAX_TIMEOUT;
        }

        return requested;
    }

    /// The deadline of a call with a `timeoutSeconds` argument, starting now.
    public static Deadline deadline(@Nullable Integer seconds) {
        return Deadline.after(timeout(seconds));
    }

    /// The deadline of a call with a `timeoutSeconds` argument and its own default, starting now.
    public static Deadline deadline(@Nullable Integer seconds, //
                                    Duration defaultTimeout) {
        if (seconds == null || seconds <= 0) {
            return Deadline.after(defaultTimeout);
        }

        return deadline(seconds);
    }

    /// Work that collects results as it goes, such as a search, and may be stopped part way.
    @FunctionalInterface
    public interface Collecting {

        void run() throws CoreException;
    }

    /// Runs `work` and tells whether the deadline cut it short. What it collected until then stays valid. A
    /// cancellation for any other reason, such as the client going away, is passed on.
    public static boolean runUntil(Deadline deadline, Collecting work) throws CoreException {
        try {
            work.run();
            return false;
        }
        catch (OperationCanceledException e) {
            if (deadline.passed()) {
                return true;
            }
            throw e;
        }
    }

    /// What the job returned, whatever the outcome. Absent when it returned nothing or is still running.
    public static <T> @Nullable T value(Outcome<T> outcome) {
        return switch (outcome) {
            case Outcome.Completed<T>(T completed) -> completed;
            case Outcome.TimedOut<T>(@Nullable T partial) -> partial;
            case Outcome.Cancelled<T>(@Nullable T partial) -> partial;
            case Outcome.StillRunning<T> _ -> null;
        };
    }

    /// A monitor for work on the calling thread, outside a job: it reports progress to the client and counts a client
    /// that went away, or a deadline that passed, as cancelled.
    public static IProgressMonitor monitor(CallContext context, //
                                           Deadline deadline) {
        return new ProgressBridge(new NullProgressMonitor(), context, deadline::passed);
    }

    /// Runs `body` as a job named `MCP: name` and waits until it ends, the client disconnects or the time runs out.
    ///
    /// @param rule the scheduling rule, absent for work that touches no resources
    /// @throws ToolFailure from the body, or for a [CoreException], whose status message the model can act on
    public static <T> Outcome<T> run(String name,
                                     @Nullable ISchedulingRule rule,
                                     CallContext context,
                                     Deadline deadline,
                                     Body<T> body) throws ToolFailure {
        return run(name, rule, context, deadline, body, _ -> {
        });
    }

    /// Like [#run(String, ISchedulingRule, CallContext, Deadline, Body)], and hands a value to `lateValue` when the job
    /// returns it after this method answered [Outcome.StillRunning].
    public static <T> Outcome<T> run(String name,
                                     @Nullable ISchedulingRule rule,
                                     CallContext context,
                                     Deadline deadline,
                                     Body<T> body,
                                     Consumer<T> lateValue) throws ToolFailure {
        return run(name, rule, context, deadline, body, lateValue, STOP_GRACE);
    }

    /// The same with a grace period of the caller's choice, for tests.
    static <T> Outcome<T> run(String name,
                              @Nullable ISchedulingRule rule,
                              CallContext context,
                              Deadline deadline,
                              Body<T> body,
                              Consumer<T> lateValue,
                              Duration grace) throws ToolFailure {
        Object lock = new Object();
        AtomicReference<@Nullable T> value = new AtomicReference<>();
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        AtomicBoolean stoppedEarly = new AtomicBoolean();
        AtomicBoolean ended = new AtomicBoolean();
        AtomicBoolean callerGaveUp = new AtomicBoolean();

        Job job = Job.create("MCP: " + name, monitor -> {
            ProgressBridge bridge = new ProgressBridge(monitor, context, deadline::passed);
            try {
                T returned = body.run(bridge);
                boolean late;

                synchronized (lock) {
                    value.set(returned);
                    stoppedEarly.set(bridge.isCanceled());
                    ended.set(true);
                    late = callerGaveUp.get();
                }

                if (late && returned != null) {
                    lateValue.accept(returned);
                }

                return Status.OK_STATUS;
            }
            catch (OperationCanceledException e) {
                return Status.CANCEL_STATUS;
            }
            catch (Throwable e) {
                failure.set(e);
                return new Status(IStatus.WARNING, PLUGIN_ID, "Reported to the MCP client", e);
            }
            finally {
                synchronized (lock) {
                    ended.set(true);
                }
            }
        });
        job.setRule(rule);
        job.setPriority(Job.LONG);
        job.schedule();

        boolean cancelledByClient = false;
        boolean timedOut = false;
        try {
            while (job.join(POLL_MILLIS, null) == false) {
                if (context.isCancelled()) {
                    cancelledByClient = true;
                    break;
                }

                if (deadline.passed()) {
                    timedOut = true;
                    break;
                }
            }

            if (cancelledByClient || timedOut) {
                if (job.cancel()) {
                    // The job had not started, so it never runs
                    synchronized (lock) {
                        ended.set(true);
                    }
                }

                job.join(grace.toMillis(), null);
            }
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            job.cancel();
            cancelledByClient = true;
        }

        synchronized (lock) {
            if (ended.get() == false) {
                callerGaveUp.set(true);
                return new Outcome.StillRunning<>();
            }
        }

        Throwable thrown = failure.get();
        switch (thrown) {
            case null -> {
                // The body returned or was cancelled
            }
            case ToolFailure toolFailure -> throw toolFailure;
            case CoreException coreException -> throw new ToolFailure(coreException.getStatus().getMessage());
            case RuntimeException runtimeException -> throw runtimeException;
            case Error error -> throw error;
            default -> throw new IllegalStateException(thrown);
        }

        T result = value.get();
        if (result != null && stoppedEarly.get() == false) {
            return new Outcome.Completed<>(result);
        }

        if (cancelledByClient || context.isCancelled()) {
            return new Outcome.Cancelled<>(result);
        }

        if (timedOut || deadline.passed()) {
            return new Outcome.TimedOut<>(result);
        }

        // Cancelled in Eclipse, for example from the Progress view
        return new Outcome.Cancelled<>(result);
    }

    private Jobs() {
        // Static functions only
    }
}
