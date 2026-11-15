package net.netzgut.eclipse.mcp.internal.http;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// A Server-Sent Events response body that carries progress, keep-alive comments and the result.
///
/// One writer thread owns the socket. The caller never writes, so a client that stops reading cannot
/// block the Eclipse job that reports progress. Progress waits in a slot where the latest message
/// wins. The writer sends a keep-alive comment when nothing else was sent for one interval.
///
/// A write that blocks longer than the stall limit is cut off by [#checkStalled]: it interrupts the
/// writer, which closes the socket channel. A failed write marks the stream broken; the client is
/// gone, and the request counts as cancelled.
@NullMarked
final class EventStream implements AutoCloseable {

    private static final byte[] KEEP_ALIVE = ":\n\n".getBytes(StandardCharsets.UTF_8);

    private final OutputStream out;
    private final long         keepAliveNanos;
    private final Object       lock = new Object();
    private final Thread       writer;

    private @Nullable JsonObject progress;
    private @Nullable JsonObject result;
    private boolean              closing;
    private volatile boolean     broken;
    private volatile long        writeStartedNanos;

    EventStream(OutputStream out, //
                Duration keepAliveInterval,
                ThreadFactory threads) {
        this.out = out;
        this.keepAliveNanos = keepAliveInterval.toNanos();
        this.writer = threads.newThread(this::writeLoop);
        this.writer.start();
    }

    /// Hands a progress notification to the writer. Replaces one that was not written yet.
    /// Never blocks.
    void send(JsonObject notification) {
        synchronized (this.lock) {
            this.progress = notification;
            this.lock.notifyAll();
        }
    }

    /// Writes the result after any pending progress and waits until it is written or the
    /// stream broke.
    void finish(JsonObject message) throws InterruptedException {
        synchronized (this.lock) {
            this.result = message;
            this.lock.notifyAll();
        }

        this.writer.join();
    }

    /// Whether a write failed, which means the client is gone.
    boolean isBroken() {
        return this.broken;
    }

    /// Cuts off a write that has been blocked longer than `limit`. Called periodically by
    /// a watchdog.
    void checkStalled(Duration limit) {
        long started = this.writeStartedNanos;
        if (started != 0 && System.nanoTime() - started > limit.toNanos()) {
            this.broken = true;
            this.writer.interrupt();
        }
    }

    /// Stops the writer, then closes the body. A result handed to [#finish] is written first.
    @Override
    public void close() {
        synchronized (this.lock) {
            this.closing = true;
            this.lock.notifyAll();
        }

        try {
            this.writer.join();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        try {
            this.out.close();
        }
        catch (IOException e) {
            this.broken = true;
        }
    }

    private void writeLoop() {
        while (true) {
            byte[] bytes;
            boolean last = false;

            synchronized (this.lock) {
                long deadline = System.nanoTime() + this.keepAliveNanos;
                while (this.progress == null && this.result == null && this.closing == false && this.broken == false) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        break;
                    }

                    try {
                        this.lock.wait(TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
                    }
                    catch (InterruptedException _) {
                        this.broken = true;
                        return;
                    }
                }

                JsonObject pendingProgress = this.progress;
                JsonObject pendingResult = this.result;
                if (this.broken) {
                    return;
                }

                if (pendingProgress != null) {
                    bytes = event(pendingProgress);
                    this.progress = null;
                }
                else if (pendingResult != null) {
                    bytes = event(pendingResult);
                    last = true;
                }
                else if (this.closing) {
                    return;
                }
                else {
                    bytes = KEEP_ALIVE;
                }
            }

            if (write(bytes) == false || last) {
                return;
            }
        }
    }

    /// One message as a `data:` event. Compact JSON has no line breaks, so one line suffices.
    private static byte[] event(JsonObject message) {
        return ("data: " + message + "\n\n").getBytes(StandardCharsets.UTF_8);
    }

    private boolean write(byte[] bytes) {
        this.writeStartedNanos = System.nanoTime();
        try {
            this.out.write(bytes);
            this.out.flush();
            return true;
        }
        catch (IOException _) {
            this.broken = true;
            return false;
        }
        finally {
            this.writeStartedNanos = 0;
        }
    }
}
