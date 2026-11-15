package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;

/// An Eclipse progress monitor that also reports to the MCP client and counts a client cancellation
/// as cancel.
///
/// Everything goes to the job's own monitor too, so the Progress view shows the same. Reports to the
/// client at most every 250 ms, the first one at once. A change in between is not sent on its own;
/// the next report carries the latest task, subtask and work. The message is the current task
/// and subtask.
@NullMarked
final class ProgressBridge implements IProgressMonitor {

    private static final long MIN_INTERVAL_NANOS = 250_000_000L;

    private final IProgressMonitor delegate;
    private final CallContext      context;
    private final BooleanSupplier  expired;

    private double             total   = UNKNOWN;
    private double             done;
    private String             task    = "";
    private String             subTask = "";
    private final LongSupplier clock;
    private boolean            reported;
    private long               lastReportNanos;

    /// @param expired whether the call's time ran out; counts as cancellation
    ProgressBridge(IProgressMonitor delegate, //
                   CallContext context,
                   BooleanSupplier expired) {
        this(delegate, context, expired, System::nanoTime);
    }

    /// @param clock the current time in nanoseconds
    ProgressBridge(IProgressMonitor delegate, //
                   CallContext context,
                   BooleanSupplier expired,
                   LongSupplier clock) {
        this.delegate = delegate;
        this.context = context;
        this.expired = expired;
        this.clock = clock;
    }

    @Override
    public void beginTask(@Nullable String name, //
                          int totalWork) {
        this.delegate.beginTask(name, totalWork);
        this.task = text(name);
        this.total = totalWork;

        report();
    }

    @Override
    public void done() {
        this.delegate.done();
    }

    @Override
    public void internalWorked(double work) {
        this.delegate.internalWorked(work);
        this.done += work;

        report();
    }

    @Override
    public void worked(int work) {
        this.delegate.worked(work);
        this.done += work;

        report();
    }

    @Override
    public boolean isCanceled() {
        return this.delegate.isCanceled() || this.context.isCancelled() || this.expired.getAsBoolean();
    }

    @Override
    public void setCanceled(boolean value) {
        this.delegate.setCanceled(value);
    }

    @Override
    public void setTaskName(@Nullable String name) {
        this.delegate.setTaskName(name);
        this.task = text(name);

        report();
    }

    @Override
    public void subTask(@Nullable String name) {
        this.delegate.subTask(name);
        this.subTask = text(name);

        report();
    }

    private void report() {
        long now = this.clock.getAsLong();
        if (this.reported && now - this.lastReportNanos < MIN_INTERVAL_NANOS) {
            return;
        }

        this.reported = true;
        this.lastReportNanos = now;

        Double knownTotal = null;
        if (this.total > 0) {
            knownTotal = this.total;
        }

        String message = this.task;
        if (this.subTask.isEmpty() == false) {
            message = (message + ": " + this.subTask).replaceFirst("^: ", "");
        }

        // Progress must increase; a message change without new work adds a tiny step
        this.done += 1e-6;
        this.context.progress(this.done, knownTotal, message);
    }

    private static String text(@Nullable String value) {
        if (value == null) {
            return "";
        }

        return value;
    }
}
