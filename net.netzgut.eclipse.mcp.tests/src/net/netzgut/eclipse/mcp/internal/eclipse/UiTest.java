package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// [Ui#call] against a single thread that stands for the UI thread.
@NullMarked
class UiTest {

    private static final Duration WAIT = Duration.ofMillis(100);

    private final ExecutorService uiThread = Executors.newSingleThreadExecutor();

    @AfterEach
    void stop() {
        this.uiThread.shutdownNow();
    }

    @Test
    void shouldReturnTheValue() throws ToolFailure {
        // ACT & ASSERT
        assertEquals("done", Ui.call(this.uiThread, () -> "done", WAIT));
    }

    @Test
    void shouldNeverRunAnActionAfterItsWaitRanOut() throws InterruptedException {
        // ARRANGE
        CountDownLatch busy = new CountDownLatch(1);
        this.uiThread.execute(() -> await(busy));
        AtomicBoolean ran = new AtomicBoolean();

        // ACT
        ToolFailure failure =
            assertThrows(ToolFailure.class, () -> Ui.call(this.uiThread, () -> ran.getAndSet(true), WAIT));
        busy.countDown();
        this.uiThread.shutdown();
        this.uiThread.awaitTermination(5, TimeUnit.SECONDS);

        // ASSERT
        assertTrue(failure.getMessage().contains("nothing was done"), failure.getMessage());
        assertFalse(ran.get());
    }

    @Test
    void shouldSayTheOutcomeIsUnknownForAnActionThatStartedButDidNotEnd() {
        // ARRANGE
        CountDownLatch release = new CountDownLatch(1);

        // ACT
        ToolFailure failure = assertThrows(ToolFailure.class, () -> Ui.call(this.uiThread, () -> {
            await(release);
            return "late";
        }, WAIT));
        release.countDown();

        // ASSERT
        assertTrue(failure.getMessage().contains("unknown"), failure.getMessage());
    }

    @Test
    void shouldPassOnAnError() {
        // ACT & ASSERT
        assertThrows(NoClassDefFoundError.class, () -> Ui.call(this.uiThread, () -> {
            throw new NoClassDefFoundError("org/example/Missing");
        }, WAIT));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
