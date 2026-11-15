package net.netzgut.eclipse.mcp.internal.eclipse;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Runs code on Eclipse's UI thread with a time limit.
///
/// A busy UI thread, for example one stuck in a long operation, must not hold an MCP call forever. A
/// modal dialog does not block: the UI thread keeps processing queued work while it is open.
@NullMarked
public final class Ui {

    private static final int    QUEUED      = 0;
    private static final int    STARTED     = 1;
    private static final int    ABANDONED   = 2;
    private static final String NOT_RUNNING = "The Eclipse workbench is not running.";

    /// How long a call waits for the UI thread by default.
    public static final Duration DEFAULT_WAIT = Duration.ofSeconds(5);

    /// The value `action` computes on the UI thread.
    ///
    /// An action that has not started when the wait runs out never runs: the caller can say nothing
    /// was done. An action that has started cannot be stopped; the caller then waits as long again,
    /// and after that the outcome is unknown.
    ///
    /// @throws ToolFailure when the workbench is not running or shutting down, or the UI thread does
    ///             not answer
    public static <T> T call(Supplier<T> action, //
                             Duration wait) throws ToolFailure {
        if (PlatformUI.isWorkbenchRunning() == false) {
            throw new ToolFailure(NOT_RUNNING);
        }

        Display display = PlatformUI.getWorkbench().getDisplay();
        if (Display.getCurrent() == display) {
            return action.get();
        }

        try {
            return call(display::asyncExec, action, wait);
        }
        catch (SWTException e) {
            throw new ToolFailure("Eclipse is shutting down.");
        }
    }

    /// The same on any executor that stands for the UI thread.
    static <T> T call(Executor uiThread, //
                      Supplier<T> action,
                      Duration wait) throws ToolFailure {
        AtomicInteger state = new AtomicInteger(QUEUED);
        CompletableFuture<T> result = new CompletableFuture<>();
        uiThread.execute(() -> {
            if (state.compareAndSet(QUEUED, STARTED) == false) {
                return;
            }

            try {
                result.complete(action.get());
            }
            catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });

        try {
            try {
                return result.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException _) {
                if (state.compareAndSet(QUEUED, ABANDONED)) {
                    throw new ToolFailure("Eclipse's UI is busy and did not answer within "
                                          + wait.toSeconds()
                                          + " seconds, so nothing was done. Try again when it is free.");
                }
            }
            try {
                return result.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException _) {
                throw new ToolFailure("The action is still running in Eclipse's UI, so its outcome is unknown. "
                                      + "Check the result in Eclipse before trying again.");
            }
        }
        catch (InterruptedException _) {
            state.compareAndSet(QUEUED, ABANDONED);
            Thread.currentThread().interrupt();
            throw new ToolFailure("Interrupted while waiting for Eclipse's UI.");
        }
        catch (ExecutionException e) {
            switch (e.getCause()) {
                case RuntimeException runtime -> throw runtime;
                case Error error -> throw error;
                case null, default -> throw new IllegalStateException(e.getCause());
            }
        }
    }

    private Ui() {
        // Static functions only
    }
}
