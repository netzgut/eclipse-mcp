package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

@NullMarked
class EventStreamTest {

    private static final ThreadFactory THREADS = runnable -> {
        Thread thread = new Thread(runnable, "event-stream-test");
        thread.setDaemon(true);
        return thread;
    };

    @Test
    void shouldWriteTheResultLast() throws InterruptedException {
        // ARRANGE
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        EventStream events = new EventStream(out, Duration.ofSeconds(10), THREADS);
        events.send(message("progress"));

        // ACT
        events.finish(message("result"));
        events.close();

        // ASSERT
        String written = out.toString(StandardCharsets.UTF_8);
        assertTrue(written.endsWith("data: {\"kind\":\"result\"}\n\n"), written);
    }

    @Test
    void shouldSendKeepAlivesWhileNothingElseIsSent() throws InterruptedException {
        // ARRANGE
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        EventStream events = new EventStream(out, Duration.ofMillis(20), THREADS);

        // ACT
        Thread.sleep(200);
        events.finish(message("result"));
        events.close();

        // ASSERT
        assertTrue(out.toString(StandardCharsets.UTF_8).startsWith(":\n\n"));
    }

    @Test
    void shouldNotBlockTheSenderWhileTheClientDoesNotRead() throws InterruptedException {
        // ARRANGE
        BlockingOutput out = new BlockingOutput();
        EventStream events = new EventStream(out, Duration.ofMillis(10), THREADS);
        assertTrue(out.blocked.await(5, TimeUnit.SECONDS));

        // ACT
        long start = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            events.send(message("progress"));
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // ASSERT
        assertTrue(millis < 1000, millis + " ms");
        events.checkStalled(Duration.ZERO);
        events.close();
    }

    @Test
    void shouldBreakTheStreamWhenAWriteStalls() throws InterruptedException {
        // ARRANGE
        BlockingOutput out = new BlockingOutput();
        EventStream events = new EventStream(out, Duration.ofMillis(10), THREADS);
        assertTrue(out.blocked.await(5, TimeUnit.SECONDS));
        Thread.sleep(50);

        // ACT
        events.checkStalled(Duration.ofMillis(20));

        // ASSERT
        events.finish(message("result"));
        assertTrue(events.isBroken());
        events.close();
    }

    @Test
    void shouldNotBreakAStreamWhoseWritesReturn() throws InterruptedException {
        // ARRANGE
        EventStream events = new EventStream(new ByteArrayOutputStream(), Duration.ofMillis(10), THREADS);

        // ACT
        events.checkStalled(Duration.ZERO);
        events.finish(message("result"));

        // ASSERT
        assertFalse(events.isBroken());
        events.close();
    }

    @Test
    void shouldCountAFailedWriteAsBroken() throws InterruptedException {
        // ARRANGE
        OutputStream failing = new OutputStream() {

            @Override
            public void write(int b) throws InterruptedIOException {
                throw new InterruptedIOException("gone");
            }
        };
        EventStream events = new EventStream(failing, Duration.ofSeconds(10), THREADS);

        // ACT
        events.finish(message("result"));

        // ASSERT
        assertTrue(events.isBroken());
        events.close();
    }

    private static JsonObject message(String kind) {
        JsonObject message = new JsonObject();
        message.addProperty("kind", kind);
        return message;
    }

    /// An output whose writes block until the writing thread is interrupted, like a socket nobody reads.
    private static final class BlockingOutput extends OutputStream {

        private final CountDownLatch blocked = new CountDownLatch(1);

        @Override
        public void write(int b) throws InterruptedIOException {
            this.blocked.countDown();
            try {
                new CountDownLatch(1).await();
            }
            catch (InterruptedException e) {
                throw new InterruptedIOException("interrupted");
            }
        }
    }
}
