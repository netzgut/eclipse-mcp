package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

@NullMarked
class JobsTest {

    private final List<JsonObject> progress   = new ArrayList<>();
    private final AtomicBoolean    clientGone = new AtomicBoolean();
    private final CallContext      context    = CallContext.of(new RequestMeta("2026-07-28",           //
                                                                               new JsonObject(),
                                                                               null,
                                                                               new JsonPrimitive("p")),
                                                               this.progress::add,
                                                               this.clientGone::get);

    @Nested
    class Outcomes {

        @Test
        void shouldReturnTheValue() throws ToolFailure {
            // ACT
            Jobs.Outcome<String> outcome =
                Jobs.run("value", null, JobsTest.this.context, Jobs.Deadline.after(Duration.ofSeconds(5)), _ -> "done");

            // ASSERT
            assertEquals(new Jobs.Outcome.Completed<>("done"), outcome);
        }

        @Test
        void shouldPassOnAToolFailure() {
            // ACT & ASSERT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> Jobs.run("fails",
                                                              null,
                                                              JobsTest.this.context,
                                                              Jobs.Deadline.after(Duration.ofSeconds(5)),
                                                              _ -> {
                                                                  throw new ToolFailure("No such project");
                                                              }));
            assertEquals("No such project", failure.getMessage());
        }

        @Test
        void shouldTimeOutAndAskTheJobToStop() throws ToolFailure {
            // ARRANGE
            AtomicBoolean stopped = new AtomicBoolean();

            // ACT
            Jobs.Outcome<String> outcome = Jobs.run("slow",
                                                    null,
                                                    JobsTest.this.context,
                                                    Jobs.Deadline.after(Duration.ofMillis(300)),
                                                    monitor -> waitForCancel(monitor, stopped));

            // ASSERT
            assertEquals(new Jobs.Outcome.TimedOut<>("stopped"), outcome);
            assertTrue(stopped.get());
        }

        @Test
        void shouldPassOnAnError() {
            // ACT & ASSERT
            assertThrows(NoClassDefFoundError.class,
                         () -> Jobs.run("errs",
                                        null,
                                        JobsTest.this.context,
                                        Jobs.Deadline.after(Duration.ofSeconds(5)),
                                        _ -> {
                                            throw new NoClassDefFoundError("org/example/Missing");
                                        }));
        }

        @Test
        void shouldReportAJobThatDoesNotStopAsStillRunning() throws ToolFailure, InterruptedException {
            // ARRANGE
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<@Nullable String> late = new AtomicReference<>();

            // ACT
            Jobs.Outcome<String> outcome =
                Jobs.run("stubborn", null, JobsTest.this.context, Jobs.Deadline.after(Duration.ofMillis(100)), _ -> {
                    await(release);
                    return "applied";
                }, late::set, Duration.ofMillis(100));
            release.countDown();

            // ASSERT
            assertInstanceOf(Jobs.Outcome.StillRunning.class, outcome);
            long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (late.get() == null && System.nanoTime() < until) {
                Thread.sleep(10);
            }
            assertEquals("applied", late.get());
        }

        @Test
        void shouldKeepAValueReturnedAfterTheDeadline() throws ToolFailure {
            // ACT
            Jobs.Outcome<String> outcome = Jobs.run("late", //
                                                    null,
                                                    JobsTest.this.context,
                                                    Jobs.Deadline.after(Duration.ofMillis(100)),
                                                    _ -> {
                                                        sleep(300);
                                                        return "applied";
                                                    });

            // ASSERT
            assertEquals(new Jobs.Outcome.TimedOut<>("applied"), outcome);
        }

        @Test
        void shouldStopWhenTheClientGoesAway() throws ToolFailure {
            // ARRANGE
            AtomicBoolean stopped = new AtomicBoolean();
            JobsTest.this.clientGone.set(true);

            // ACT
            Jobs.Outcome<String> outcome = Jobs.run("abandoned",
                                                    null,
                                                    JobsTest.this.context,
                                                    Jobs.Deadline.after(Duration.ofSeconds(5)),
                                                    monitor -> waitForCancel(monitor, stopped));

            // ASSERT
            assertInstanceOf(Jobs.Outcome.Cancelled.class, outcome);
            assertTrue(stopped.get());
        }

        @Test
        void shouldForwardProgress() throws ToolFailure {
            // ACT
            Jobs.run("progress", null, JobsTest.this.context, Jobs.Deadline.after(Duration.ofSeconds(5)), monitor -> {
                monitor.beginTask("Building", 10);
                monitor.subTask("project a");
                monitor.worked(10);
                return "ok";
            });

            // ASSERT
            List<String> messages = JobsTest.this.progress.stream() //
                                                          .map(n -> n.getAsJsonObject("params") //
                                                                     .get("message") //
                                                                     .getAsString()) //
                                                          .toList();
            assertTrue(messages.contains("Building"), messages.toString());
        }
    }

    @Nested
    class Rules {

        @Test
        void shouldWaitForAConflictingJob() throws ToolFailure, InterruptedException {
            // ARRANGE
            ISchedulingRule rule = new SameRule();
            AtomicBoolean firstRunning = new AtomicBoolean();
            AtomicBoolean firstDone = new AtomicBoolean();
            Thread first = Thread.ofVirtual().start(() -> {
                try {
                    Jobs.run("first", rule, JobsTest.this.context, Jobs.Deadline.after(Duration.ofSeconds(5)), _ -> {
                        firstRunning.set(true);
                        sleep(300);
                        firstDone.set(true);
                        return "first";
                    });
                }
                catch (ToolFailure e) {
                    throw new IllegalStateException(e);
                }
            });
            while (firstRunning.get() == false) {
                Thread.sleep(10);
            }

            // ACT
            Jobs.Outcome<Boolean> second = Jobs.run("second",
                                                    rule,
                                                    JobsTest.this.context,
                                                    Jobs.Deadline.after(Duration.ofSeconds(5)),
                                                    _ -> firstDone.get());
            first.join();

            // ASSERT
            assertEquals(new Jobs.Outcome.Completed<>(true), second);
        }

        @Test
        void shouldReportAJobCancelledBeforeItStartedAsCancelled() throws ToolFailure, InterruptedException {
            // ARRANGE
            ISchedulingRule rule = new SameRule();
            AtomicBoolean firstRunning = new AtomicBoolean();
            Thread first = Thread.ofVirtual().start(() -> {
                try {
                    Jobs.run("first", rule, JobsTest.this.context, Jobs.Deadline.after(Duration.ofSeconds(5)), _ -> {
                        firstRunning.set(true);
                        sleep(1000);
                        return "first";
                    });
                }
                catch (ToolFailure e) {
                    throw new IllegalStateException(e);
                }
            });
            while (firstRunning.get() == false) {
                Thread.sleep(10);
            }
            AtomicBoolean secondRan = new AtomicBoolean();
            CallContext gone = CallContext.of(new RequestMeta("2026-07-28", new JsonObject(), null, null), _ -> {
            }, () -> true);

            // ACT
            Jobs.Outcome<String> second = Jobs.run("second", rule, gone, Jobs.Deadline.after(Duration.ofSeconds(5)), _ -> {
                secondRan.set(true);
                return "second";
            });
            first.join();

            // ASSERT
            assertEquals(new Jobs.Outcome.Cancelled<String>(null), second);
            assertFalse(secondRan.get(), "The cancelled job ran");
        }
    }

    @Nested
    class Collecting {

        @Test
        void shouldKeepWhatWasCollectedWhenTheDeadlinePassed() throws CoreException {
            // ARRANGE
            List<String> found = new ArrayList<>();
            Jobs.Deadline passed = Jobs.Deadline.after(Duration.ZERO.minusSeconds(1));

            // ACT
            boolean cut = Jobs.runUntil(passed, () -> {
                found.add("first");
                throw new OperationCanceledException();
            });

            // ASSERT
            assertTrue(cut);
            assertEquals(List.of("first"), found);
        }

        @Test
        void shouldPassOnACancellationBeforeTheDeadline() {
            // ARRANGE
            Jobs.Deadline later = Jobs.Deadline.after(Duration.ofMinutes(1));

            // ACT & ASSERT
            assertThrows(OperationCanceledException.class, () -> Jobs.runUntil(later, () -> {
                throw new OperationCanceledException();
            }));
        }
    }

    @Nested
    class Timeouts {

        @ParameterizedTest
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # requested | effective
            NONE        | 300
            0           | 300
            60          | 60
            9999        | 1800
            """)
        void shouldUseTheDefaultAndCap(@Nullable Integer requested, long effective) {
            // ACT
            Duration timeout = Jobs.timeout(requested);

            // ASSERT
            assertEquals(effective, timeout.toSeconds());
        }
    }

    private static String waitForCancel(IProgressMonitor monitor, AtomicBoolean stopped) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (monitor.isCanceled()) {
                stopped.set(true);
                return "stopped";
            }
            try {
                Thread.sleep(10);
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
        }
        assertFalse(true, "The job was never cancelled");
        return "never";
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    /// A rule that conflicts with itself only.
    private static final class SameRule implements ISchedulingRule {

        @Override
        public boolean contains(@Nullable ISchedulingRule rule) {
            return rule == this;
        }

        @Override
        public boolean isConflicting(@Nullable ISchedulingRule rule) {
            return rule == this;
        }
    }
}
