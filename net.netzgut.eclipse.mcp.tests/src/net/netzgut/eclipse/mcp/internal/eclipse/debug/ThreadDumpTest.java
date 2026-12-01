package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.debug.core.DebugException;
import org.eclipse.jdi.TimeoutException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import com.sun.jdi.ThreadReference;
import com.sun.jdi.VirtualMachine;

@NullMarked
class ThreadDumpTest {

    private final AtomicInteger resumes = new AtomicInteger();

    @Test
    void shouldNotFindADeadlockAcrossTwoJvmsThatShareIds() {
        // ARRANGE: thread 1 waits for monitor 20, which thread 2 holds, but in another JVM
        List<ThreadDump.RawThread> first = List.of(blocked(0, 1, 10, 20));
        List<ThreadDump.RawThread> second = List.of(blocked(1, 2, 20, 10));

        // ACT
        List<ThreadDump.Deadlock> deadlocks = ThreadDump.deadlocks(List.of(first, second));

        // ASSERT
        assertEquals(List.of(), deadlocks);
    }

    @Test
    void shouldTagADeadlockWithItsJvm() {
        // ARRANGE
        List<ThreadDump.RawThread> first = List.of(blocked(0, 1, 10, 20));
        List<ThreadDump.RawThread> second = List.of(blocked(1, 1, 10, 20), blocked(1, 2, 20, 10));

        // ACT
        List<ThreadDump.Deadlock> deadlocks = ThreadDump.deadlocks(List.of(first, second));

        // ASSERT
        assertEquals(List.of(new ThreadDump.Deadlock(1, new Deadlocks.Cycle(List.of(1L, 2L), List.of(20L, 10L)))),
                     deadlocks);
    }

    @Test
    void shouldResumeAfterReading() throws DebugException {
        // ARRANGE
        VirtualMachine vm = vm(false);

        // ACT
        String read = ThreadDump.suspended(vm, List.of(thread(0)), () -> "read");

        // ASSERT
        assertEquals("read", read);
        assertEquals(1, this.resumes.get());
    }

    @Test
    void shouldResumeWhenTheReadFails() {
        // ARRANGE
        VirtualMachine vm = vm(false);

        // ACT
        assertThrows(IllegalStateException.class, () -> ThreadDump.suspended(vm, List.of(thread(0)), () -> {
            throw new IllegalStateException("read failed");
        }));

        // ASSERT
        assertEquals(1, this.resumes.get());
    }

    @Test
    void shouldResumeASuspendThatTimedOutButTookEffect() {
        // ARRANGE: the count rises from 0 to 1, so the late suspend took effect
        VirtualMachine vm = vm(true);

        // ACT
        DebugException failure = assertThrows(DebugException.class,
                                              () -> ThreadDump.suspended(vm, List.of(thread(0, 1)), () -> "read"));

        // ASSERT
        assertEquals(1, this.resumes.get());
        assertTrue(failure.getMessage().contains("answered the suspend late"), failure.getMessage());
    }

    @Test
    void shouldNotResumeASuspendThatTimedOutWithoutEffect() {
        // ARRANGE: the count stays 0
        VirtualMachine vm = vm(true);

        // ACT
        DebugException failure = assertThrows(DebugException.class,
                                              () -> ThreadDump.suspended(vm, List.of(thread(0, 0)), () -> "read"));

        // ASSERT
        assertEquals(0, this.resumes.get());
        assertTrue(failure.getMessage().contains("Nothing was suspended"), failure.getMessage());
    }

    @Test
    void shouldSayWhenItCannotTellWhetherTheSuspendTookEffect() {
        // ARRANGE: the probe answers before the suspend, and times out after it
        VirtualMachine vm = vm(true);

        // ACT
        DebugException failure = assertThrows(DebugException.class,
                                              () -> ThreadDump.suspended(vm, List.of(thread(0, null)), () -> "read"));

        // ASSERT
        assertEquals(0, this.resumes.get());
        assertTrue(failure.getMessage().contains("may be left suspended"), failure.getMessage());
    }

    /// A JVM whose suspend times out when `timesOut` is set, and which counts its resumes.
    /// A thread of a JVM that holds one monitor and is blocked on entering another.
    private static ThreadDump.RawThread blocked(int jvm, long id, long holds, long waitsFor) {
        ThreadDump.Listed thread =
            new ThreadDump.Listed(jvm, id, "thread-" + id, ThreadDump.State.MONITOR, false, null);
        return new ThreadDump.RawThread(thread,
                                        List.of(),
                                        0,
                                        List.of(new ThreadDump.Monitor(holds, "java.lang.Object")),
                                        new ThreadDump.Monitor(waitsFor, "java.lang.Object"),
                                        null);
    }

    private VirtualMachine vm(boolean timesOut) {
        return proxy(VirtualMachine.class, (method, _) -> switch (method) {
            case "suspend" -> {
                if (timesOut) {
                    throw new TimeoutException();
                }
                yield null;
            }
            case "resume" -> {
                this.resumes.incrementAndGet();
                yield null;
            }
            default -> throw new UnsupportedOperationException(method);
        });
    }

    /// A thread whose suspend count answers the given counts in turn; a null count times out.
    private static ThreadReference thread(@Nullable Integer... counts) {
        Deque<@Nullable Integer> answers = new ArrayDeque<>();
        for (Integer count : counts) {
            answers.add(count == null ? -1 : count);
        }

        return proxy(ThreadReference.class, (method, _) -> switch (method) {
            case "suspendCount" -> {
                Integer count = answers.size() > 1 ? answers.poll() : answers.peek();
                if (count == null || count < 0) {
                    throw new TimeoutException();
                }
                yield count;
            }
            default -> throw new UnsupportedOperationException(method);
        });
    }

    @FunctionalInterface
    private interface Handler {

        @Nullable
        Object answer(String method, @Nullable Object @Nullable [] arguments);
    }

    private static <T> T proxy(Class<T> type, //
                               Handler handler) {
        Object proxy = Proxy.newProxyInstance(ThreadDumpTest.class.getClassLoader(),
                                              new Class<?>[] { type },
                                              (self, method, arguments) -> switch (method.getName()) {
                                                  case "hashCode" -> System.identityHashCode(self);
                                                  case "equals" -> self == arguments[0];
                                                  case "toString" -> type.getSimpleName();
                                                  default -> handler.answer(method.getName(), arguments);
                                              });
        return type.cast(proxy);
    }
}
