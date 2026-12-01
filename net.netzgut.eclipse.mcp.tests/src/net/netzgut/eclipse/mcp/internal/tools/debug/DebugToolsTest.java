package net.netzgut.eclipse.mcp.internal.tools.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaExceptionBreakpoint;
import org.eclipse.jdt.debug.core.IJavaHotCodeReplaceListener;
import org.eclipse.jdt.debug.core.IJavaObject;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaVariable;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.JUnitRuns;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.LogpointLog;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.OutputSchemas;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;
import net.netzgut.eclipse.mcp.internal.tools.TierTool;
import net.netzgut.eclipse.mcp.internal.tools.ToolRegistry;
import net.netzgut.eclipse.mcp.internal.tools.execute.GetTestResultsTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.LaunchTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.RunTestsTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.TerminateTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.ListLaunchesTool;

/// Runs real debug launches of two sample programs. Every wait is bounded, so a missed stop fails
/// the test instead of hanging the build.
@NullMarked
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DebugToolsTest {

    private static final String COUNTER_PATH = "/debug-app/src/app/Counter.java";
    private static final String LOOPER_PATH  = "/debug-app/src/app/Looper.java";
    private static final String TWINS_PATH   = "/debug-app/src/app/Twins.java";
    private static final String SHAPES_PATH  = "/debug-app/src/app/Shapes.java";
    private static final String DESCRIBED_PATH = "/debug-app/src/app/Described.java";
    private static final String SWAPPER_PATH = "/debug-app/src/app/Swapper.java";
    private static final String LISTS_PATH = "/debug-app/src/app/Lists.java";
    private static final String BUSY_PATH = "/debug-app/src/app/Busy.java";
    private static final String SLOW_LISTS_PATH = "/debug-app/src/app/SlowLists.java";
    private static final String THROWER_PATH = "/debug-app/src/app/Thrower.java";
    private static final String DEADLOCK_PATH = "/debug-app/src/app/Deadlock.java";
    private static final String FIELDS_PATH = "/debug-app/src/app/Fields.java";
    private static final String EACH_PATH = "/debug-app/src/app/Each.java";

    private static final String COUNTER = """
        package app;

        public class Counter {

            public static void main(String[] args) {
                int total = 0;
                for (int i = 0; i < 3; i++) {
                    total += i;
                }
                System.out.println("total " + total);
            }
        }
        """;

    /// Line of `total += i;` in [#COUNTER].
    private static final int COUNTER_LOOP_LINE = 8;

    private static final String LOOPER = """
        package app;

        public class Looper {

            static int ticks;

            public static void main(String[] args) throws InterruptedException {
                System.out.println("looping");
                while (true) {
                    tick();
                    Thread.sleep(20);
                }
            }

            static void tick() {
                ticks++;
            }
        }
        """;

    /// Line of `ticks++;` in [#LOOPER].
    private static final int LOOPER_TICK_LINE = 16;

    /// Line of the call `tick();` in [#LOOPER].
    private static final int LOOPER_CALL_LINE = 10;

    private static final String TWINS = """
        package app;

        public class Twins {

            public static void main(String[] args) throws InterruptedException {
                Thread first = new Thread(Twins::work, "first");
                Thread second = new Thread(Twins::work, "second");
                first.start();
                second.start();
                first.join();
                second.join();
            }

            static void work() {
                System.out.println(Thread.currentThread().getName());
            }
        }
        """;

    /// Line of the `println` both threads of [#TWINS] reach.
    private static final int TWINS_WORK_LINE = 15;

    private static final String SHAPES = """
        package app;

        import java.util.List;
        import java.util.Map;

        public class Shapes {

            enum Color { RED, GREEN }

            private final List<String> names = List.of("circle", "square");
            private final Map<String, Integer> sides = Map.of("square", 4);
            private final Color color = Color.GREEN;

            public static void main(String[] args) {
                new Shapes().draw(3);
            }

            void draw(int count) {
                Integer boxed = count;
                String label = "x".repeat(1500);
                int[] numbers = { 1, 2, 3 };
                System.out.println(label.length() + boxed + numbers.length);
            }
        }
        """;

    private static final String DESCRIBED = """
        package app;

        public class Described {

            record Named(String name) {
                @Override public String toString() { return "Named " + name; }
            }

            static class Broken {
                @Override public String toString() { throw new IllegalStateException("broken"); }
            }

            static class Slow {
                @Override public String toString() {
                    try { Thread.sleep(8000); } catch (InterruptedException e) { }
                    return "slow";
                }
            }

            public static void main(String[] args) {
                Named named = new Named("box");
                Broken broken = new Broken();
                Slow slow = new Slow();
                System.out.println(named.name() + broken.hashCode() + slow.hashCode());
            }
        }
        """;

    private static final String SWAPPER = """
        package app;

        public class Swapper {

            public static void main(String[] args) throws InterruptedException {
                while (true) {
                    work();
                    Thread.sleep(20);
                }
            }

            static int work() {
                int value = 1;
                return value;
            }
        }
        """;

    private static final String LISTS = """
        package app;

        import java.util.AbstractList;

        public class Lists {

            static class Here extends AbstractList<String> {
                @Override public String get(int index) { return Thread.currentThread().getName(); }
                @Override public int size() { return 1; }
            }

            public static void main(String[] args) throws InterruptedException {
                Thread worker = new Thread(Lists::work, "worker");
                worker.start();
                int waiting = 1;
                worker.join();
                System.out.println(waiting);
            }

            static void work() {
                try { Thread.sleep(500); } catch (InterruptedException e) { }
                Here here = new Here();
                System.out.println(here.size());
            }
        }
        """;

    /// Line of `int waiting = 1;` in `main` of [#LISTS], reached before the worker's line.
    private static final int LISTS_MAIN_LINE = 15;

    /// Line of the `println` in `work` of [#LISTS], with `here` set.
    private static final int LISTS_WORK_LINE = 23;

    private static final String SLOW_LISTS = """
        package app;

        import java.util.AbstractList;

        public class SlowLists {

            static class Slow extends AbstractList<String> {
                @Override public String get(int index) { return "slow"; }
                @Override public int size() {
                    try { Thread.sleep(60000); } catch (InterruptedException e) { }
                    return 1;
                }
            }

            public static void main(String[] args) {
                Slow slow = new Slow();
                System.out.println(slow.get(0));
            }
        }
        """;

    /// Line of the `println` in `main` of [#SLOW_LISTS], with `slow` set.
    private static final int SLOW_LISTS_LINE = 17;

    private static final String BUSY = """
        package app;

        public class Busy {

            static volatile long spins;

            public static void main(String[] args) throws InterruptedException {
                Thread spinner = new Thread(Busy::spin, "spinner");
                spinner.setDaemon(true);
                spinner.start();
                Thread.sleep(200);
                System.out.println("waiting");
                spinner.join();
            }

            static void spin() {
                while (true) {
                    spins++;
                }
            }
        }
        """;

    private static final String THROWER = """
        package app;

        public class Thrower {

            public static void main(String[] args) {
                System.out.println("throwing");
                throw new IllegalStateException("boom");
            }
        }
        """;

    /// Line of the `println` in `main` of [#THROWER], before the exception nobody catches.
    private static final int THROWER_PRINT_LINE = 6;

    /// Line of the `println` in `main` of [#BUSY], while the spinner thread runs.
    private static final int BUSY_MAIN_LINE = 12;

    /// Line of `return value;` in `work` of [#SWAPPER].
    private static final int SWAPPER_RETURN_LINE = 14;

    /// Line of the `println` in `main` of [#DESCRIBED], after every local is set.
    private static final int DESCRIBED_PRINT_LINE = 24;

    /// Line of the `println` in `draw` of [#SHAPES], after every local is set.
    private static final int SHAPES_DRAW_LINE = 22;

    /// The first line of `draw` in [#SHAPES].
    private static final int SHAPES_DRAW_START_LINE = 19;

    private static final String ADDER_TEST = """
        package tests;

        import static org.junit.jupiter.api.Assertions.assertEquals;

        import org.junit.jupiter.api.Test;

        class AdderTest {

            @Test
            void adds() {
                int sum = 2 + 2;
                assertEquals(5, sum);
            }
        }
        """;

    /// Line of the failing `assertEquals` in [#ADDER_TEST].
    private static final int ADDER_ASSERT_LINE = 12;

    private static final String SLOW_TEST = """
        package tests;

        import org.junit.jupiter.api.Test;

        class SlowTest {

            @Test
            void waits() throws InterruptedException {
                Thread.sleep(4000);
            }
        }
        """;

    private static final String ADDER_TEST_PATH = "/debug-tests/src/tests/AdderTest.java";

    /// Two threads that deadlock on two monitors, a daemon thread that reaches [#DEADLOCK_PAUSE_LINE] once, and a
    /// main thread that ticks on.
    private static final String DEADLOCK = """
        package app;

        import java.util.concurrent.CountDownLatch;

        public class Deadlock {

            static final Object LEFT = new Object();
            static final Object RIGHT = new Object();
            static final CountDownLatch BOTH = new CountDownLatch(2);

            public static void main(String[] args) throws InterruptedException {
                new Thread(() -> lock(LEFT, RIGHT), "left").start();
                new Thread(() -> lock(RIGHT, LEFT), "right").start();
                BOTH.await();
                Thread pauser = new Thread(Deadlock::pause, "pauser");
                pauser.setDaemon(true);
                pauser.start();
                for (int i = 0; ; i++) {
                    System.out.println("tick " + i);
                    Thread.sleep(50);
                }
            }

            static void pause() {
                System.out.println("pausing");
            }

            static void lock(Object first, Object second) {
                synchronized (first) {
                    BOTH.countDown();
                    try {
                        BOTH.await();
                    }
                    catch (InterruptedException e) {
                        return;
                    }
                    synchronized (second) {
                        System.out.println("unreachable");
                    }
                }
            }
        }
        """;

    /// Line of the `println` in `pause` of [#DEADLOCK].
    private static final int DEADLOCK_PAUSE_LINE = 25;

    /// Writes a static field, reads it, and then loads a nested class.
    private static final String FIELDS = """
        package app;

        public class Fields {

            static int count;

            static class Late {
                static int value = 7;
            }

            public static void main(String[] args) {
                count = 1;
                int seen = count;
                System.out.println(seen + Late.value);
            }

            static byte small;
            static long total;
            static final int LIMIT = 10;

            interface Limits {
                java.util.List<String> NAMES = java.util.List.of("a");
            }

            static class Sized implements Limits {
            }
        }
        """;

    /// Line of `count = 1;` in [#FIELDS].
    private static final int FIELDS_WRITE_LINE = 12;

    /// Line of `int seen = count;` in [#FIELDS].
    private static final int FIELDS_READ_LINE = 13;

    /// A lambda that `forEach` of the JDK calls, so a frame of a library class lies between it and `main`.
    private static final String EACH = """
        package app;

        import java.util.List;

        public class Each {

            public static void main(String[] args) {
                List.of("a", "b").forEach(item -> {
                    System.out.println(item);
                });
            }
        }
        """;

    /// Line of the `println` in the lambda of [#EACH].
    private static final int EACH_LAMBDA_LINE = 9;

    private static final String JAVA_APPLICATION = "org.eclipse.jdt.launching.localJavaApplication";

    private final ILaunchManager                manager        = DebugPlugin.getDefault().getLaunchManager();
    private final AtomicReference<Settings>     settings       = new AtomicReference<>(settings(false, true));
    private final List<ILaunchConfiguration>    configurations = new ArrayList<>();
    private final List<IBreakpoint>             userBreakpoints = new ArrayList<>();
    private @Nullable TestJavaProject           project;
    private @Nullable TestJavaProject           testProject;
    private @Nullable LaunchRegistry            launches;
    private @Nullable Debugger                  debugger;
    private @Nullable Environment               environment;
    private @Nullable IProcess                  jdwpLooper;

    @BeforeAll
    void createProject() throws CoreException {
        TestJavaProject app = new TestJavaProject("debug-app");
        app.write("app/Counter.java", COUNTER);
        app.write("app/Looper.java", LOOPER);
        app.write("app/Twins.java", TWINS);
        app.write("app/Shapes.java", SHAPES);
        app.write("app/Described.java", DESCRIBED);
        app.write("app/Swapper.java", SWAPPER);
        app.write("app/Lists.java", LISTS);
        app.write("app/SlowLists.java", SLOW_LISTS);
        app.write("app/Busy.java", BUSY);
        app.write("app/Thrower.java", THROWER);
        app.write("app/Deadlock.java", DEADLOCK);
        app.write("app/Fields.java", FIELDS);
        app.write("app/Each.java", EACH);
        app.project().build(IncrementalProjectBuilder.FULL_BUILD, new NullProgressMonitor());
        this.project = app;

        TestJavaProject tests = new TestJavaProject("debug-tests", true);
        tests.write("tests/AdderTest.java", ADDER_TEST);
        tests.write("tests/SlowTest.java", SLOW_TEST);
        tests.project().build(IncrementalProjectBuilder.FULL_BUILD, new NullProgressMonitor());
        this.testProject = tests;

        this.configurations.add(configuration("Debug Counter", "app.Counter"));
        this.configurations.add(configuration("Debug Looper", "app.Looper"));
        this.configurations.add(configuration("Debug Twins", "app.Twins"));
        this.configurations.add(configuration("Debug Shapes", "app.Shapes"));
        this.configurations.add(configuration("Debug Described", "app.Described"));
        this.configurations.add(configuration("Debug Swapper", "app.Swapper"));
        this.configurations.add(configuration("Debug Lists", "app.Lists"));
        this.configurations.add(configuration("Debug SlowLists", "app.SlowLists"));
        this.configurations.add(configuration("Debug Busy", "app.Busy"));
        this.configurations.add(configuration("Debug Thrower", "app.Thrower"));
        this.configurations.add(configuration("Debug Deadlock", "app.Deadlock"));
        this.configurations.add(configuration("Debug Fields", "app.Fields"));
        this.configurations.add(configuration("Debug Each", "app.Each"));

        LaunchRegistry registry = LaunchRegistry.start(this.manager);
        Debugger created = new Debugger(registry,
                                        AgentBreakpoints.forWorkspace(),
                                        () -> this.settings.get().agentMayDebugUserLaunches());
        created.start();
        this.launches = registry;
        this.debugger = created;
        this.environment = new Environment(this.settings::get, registry, created, "9.9.9");
    }

    /// Ends the newest launch first, so an attach launch ends before the JVM it is attached to. Otherwise its target
    /// may still be ending when the JVM is gone, and its terminate fails although the launch ends.
    @AfterEach
    void cleanUp() throws CoreException, InterruptedException {
        List<ILaunch> launches = new ArrayList<>(List.of(this.manager.getLaunches()));
        for (ILaunch launch : launches.reversed()) {
            if (launch.isTerminated() == false) {
                try {
                    launch.terminate();
                }
                catch (DebugException e) {
                    if (waitFor(launch::isTerminated) == false) {
                        throw e;
                    }
                }
            }
            this.manager.removeLaunch(launch);
        }

        for (String id : debugger().breakpoints().all().keySet()) {
            debugger().breakpoints().remove(id);
        }

        for (IBreakpoint breakpoint : this.userBreakpoints) {
            breakpoint.delete();
        }
        this.userBreakpoints.clear();
        this.jdwpLooper = null;

        this.settings.set(settings(false, true));
    }

    @AfterAll
    void deleteProject() throws CoreException {
        debugger().stop();
        registry().stop();
        for (ILaunchConfiguration configuration : this.configurations) {
            configuration.delete();
        }

        TestJavaProject app = this.project;
        if (app != null) {
            app.close();
        }

        TestJavaProject tests = this.testProject;
        if (tests != null) {
            tests.close();
        }
    }

    @Nested
    class Breakpoints {

        @Test
        void shouldMoveALineWithoutCodeToTheNextOne() throws ToolFailure {
            // ACT
            JsonObject result = structured(new SetBreakpointTool(environment()),
                                           "{\"path\":\"%s\",\"line\":9}".formatted(COUNTER_PATH));

            // ASSERT
            assertEquals(10, result.get("line").getAsInt());
            assertEquals(9, result.get("requestedLine").getAsInt());
            assertEquals("app.Counter", result.get("type").getAsString());
        }

        @Test
        void shouldSetOneAtAMethodsEntry() throws ToolFailure {
            // ACT
            JsonObject result = structured(new SetBreakpointTool(environment()),
                                           "{\"symbol\":\"app.Looper#tick()\"}");

            // ASSERT
            assertEquals("method", result.get("kind").getAsString());
            assertEquals(LOOPER_TICK_LINE, result.get("line").getAsInt());
        }

        @Test
        void shouldRefuseALineOutsideAnyCode() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"path\":\"%s\",\"line\":3}".formatted(COUNTER_PATH)));

            // ASSERT
            assertTrue(failure.getMessage().contains("has no code"), failure.getMessage());
        }

        @Test
        void shouldSetOneOnAnException() throws ToolFailure {
            // ACT
            JsonObject result = structured(new SetBreakpointTool(environment()),
                                           "{\"exception\":\"java.lang.IllegalStateException\"}");

            // ASSERT
            assertEquals("exception", result.get("kind").getAsString());
        }

        @Test
        void shouldRefuseAnUnknownExceptionType() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"exception\":\"no.such.Problem\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("no.such.Problem"), failure.getMessage());
        }

        @Test
        void shouldListTheAgentsBreakpointWithItsId() throws ToolFailure {
            // ARRANGE
            String id = setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            JsonObject result = structured(new ListBreakpointsTool(environment()), "{}");

            // ASSERT
            JsonObject listed = null;
            for (JsonElement element : result.getAsJsonArray("breakpoints")) {
                JsonObject breakpoint = element.getAsJsonObject();
                if (breakpoint.has("id") && breakpoint.get("id").getAsString().equals(id)) {
                    listed = breakpoint;
                }
            }
            assertNotNull(listed, result.toString());
            assertEquals("agent", listed.get("owner").getAsString());
            assertEquals(COUNTER_LOOP_LINE, listed.get("line").getAsInt());
        }

        @Test
        void shouldRemoveIt() throws ToolFailure {
            // ARRANGE
            String id = setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            structured(new RemoveBreakpointTool(environment()), "{\"id\":\"%s\"}".formatted(id));

            // ASSERT
            assertEquals(Set.of(), debugger().breakpoints().all().keySet());
        }

        @Test
        void shouldStopAWatchpointWhereTheFieldIsWrittenOnly() throws ToolFailure {
            // ARRANGE
            String id = setField("app.Fields#count", "");
            LaunchRegistry.Entry entry = launch("Debug Fields", "");

            // ACT
            JsonObject stop = firstStop(entry);
            JsonObject after = structured(new ResumeTool(environment()),
                                          "{\"stop\":\"%s\",\"action\":\"resume\"}".formatted(stop.get("id").getAsString()));

            // ASSERT
            assertEquals(id, stop.get("breakpoint").getAsString());
            assertEquals(FIELDS_WRITE_LINE, stop.getAsJsonArray("frames").get(0).getAsJsonObject().get("line").getAsInt());
            assertEquals("ended", after.get("state").getAsString(), after.toString());
        }

        @Test
        void shouldStopAnAccessWatchpointWhereTheFieldIsRead() throws ToolFailure {
            // ARRANGE
            setField("app.Fields#count", ",\"access\":true,\"modification\":false");
            LaunchRegistry.Entry entry = launch("Debug Fields", "");

            // ACT
            JsonObject stop = firstStop(entry);

            // ASSERT
            assertEquals(FIELDS_READ_LINE, stop.getAsJsonArray("frames").get(0).getAsJsonObject().get("line").getAsInt());
        }

        @Test
        void shouldLogAtAWatchpointWithoutStopping() throws ToolFailure, InterruptedException {
            // ARRANGE
            setField("app.Fields#count", ",\"log\":\"\\\"count=\\\" + count\"");

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Fields", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The launch stopped at the watchpoint");
            JsonObject result = structured(new ReadLogpointsTool(environment()),
                                           "{\"launch\":\"%s\",\"offset\":0}".formatted(entry.id()));
            JsonObject hit = result.getAsJsonArray("entries").get(0).getAsJsonObject();
            assertEquals("count=0", hit.get("text").getAsString(), result.toString());
        }

        @Test
        void shouldStopWhenAClassLoads() throws ToolFailure {
            // ARRANGE
            JsonObject set = structured(new SetBreakpointTool(environment()), "{\"classLoad\":\"app.Fields.Late\"}");
            LaunchRegistry.Entry entry = launch("Debug Fields", "");

            // ACT
            JsonObject stop = firstStop(entry);

            // ASSERT
            assertEquals("app.Fields$Late", set.get("type").getAsString());
            assertEquals("breakpoint", stop.get("reason").getAsString());
            assertEquals(set.get("id").getAsString(), stop.get("breakpoint").getAsString());
        }

        @Test
        void shouldRefuseAConditionOnAClassLoadBreakpoint() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"classLoad\":\"app.Fields.Late\",\"condition\":\"true\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("takes no condition"), failure.getMessage());
        }

        @Test
        void shouldRefuseAnUnknownFieldNamingTheTypesFields() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"field\":\"app.Fields#counter\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("no field counter"), failure.getMessage());
            assertTrue(failure.getMessage().contains("count"), failure.getMessage());
        }

        @Test
        void shouldStopAWatchpointAtTheNthWriteOnly() throws ToolFailure {
            // ARRANGE
            setField("app.Looper#ticks", ",\"hitCount\":3");
            LaunchRegistry.Entry entry = launch("Debug Looper", "");

            // ACT
            JsonObject stop = firstStop(entry);

            // ASSERT: the watchpoint stops before the write, after two earlier writes
            JsonObject ticks = structured(new EvaluateTool(environment()),
                                          "{\"stop\":\"%s\",\"expression\":\"ticks\"}".formatted(stop.get("id").getAsString()));
            assertEquals("2", ticks.getAsJsonObject("value").get("value").getAsString(), ticks.toString());
        }

        @Test
        void shouldSetAWatchpointThatSuspendsTheWholeJvm() throws ToolFailure, CoreException {
            // ACT
            String id = setField("app.Looper#ticks", ",\"suspendPolicy\":\"vm\"");

            // ASSERT
            IJavaBreakpoint breakpoint = debugger().breakpoints().all().get(id);
            assertNotNull(breakpoint);
            assertEquals(IJavaBreakpoint.SUSPEND_VM, breakpoint.getSuspendPolicy());
        }

        @Test
        void shouldKeepAWatchpointForANamedLaunchOutOfOtherRuns() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry named = launch("Debug Looper", ",\"breakpoints\":[]");
            LaunchRegistry.Entry other = launch("Debug Looper", "");
            assertTrue(waitFor(() -> other.console().read(null, 10).text().contains("looping")), "Looper did not run");

            // ACT
            setField("app.Looper#ticks", ",\"launches\":[\"%s\"]".formatted(named.id()));

            // ASSERT
            assertTrue(waitFor(() -> debugger().stops().of(named.launch()).isEmpty() == false), "The named launch did not stop");
            Thread.sleep(1000);
            assertEquals(List.of(), debugger().stops().of(other.launch()), "The other launch stopped");
        }

        @Test
        void shouldRefuseAWatchpointOnACompileTimeConstant() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"field\":\"app.Fields#LIMIT\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("compile-time constant"), failure.getMessage());
        }

        @Test
        void shouldFindAFieldInAnInterfaceOfTheType() throws ToolFailure {
            // ACT
            JsonObject set = structured(new SetBreakpointTool(environment()),
                                        "{\"field\":\"app.Fields.Sized#NAMES\",\"access\":true}");

            // ASSERT
            assertEquals("app.Fields$Limits", set.get("type").getAsString());
        }

        @Test
        void shouldNoteAClassLoadBreakpointOnAClassThatIsLoadedAlready() throws ToolFailure {
            // ARRANGE
            setLine(FIELDS_PATH, FIELDS_READ_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Fields", "");
            firstStop(entry);

            // ACT
            JsonObject set = structured(new SetBreakpointTool(environment()), "{\"classLoad\":\"app.Fields\"}");

            // ASSERT
            String note = set.getAsJsonArray("notes").get(0).getAsString();
            assertTrue(note.contains("loaded already in " + entry.id()), note);
        }

        @Test
        void shouldListAWatchpointAndAClassLoadBreakpoint() throws ToolFailure {
            // ARRANGE
            String watchpoint = setField("app.Fields#count", ",\"access\":true");
            String classLoad = structured(new SetBreakpointTool(environment()), "{\"classLoad\":\"app.Fields.Late\"}")
                .get("id").getAsString();

            // ACT
            JsonObject result = structured(new ListBreakpointsTool(environment()), "{}");

            // ASSERT
            Map<String, JsonObject> byId = new HashMap<>();
            for (JsonElement element : result.getAsJsonArray("breakpoints")) {
                JsonObject row = element.getAsJsonObject();
                if (row.has("id")) {
                    byId.put(row.get("id").getAsString(), row);
                }
            }
            JsonObject watched = byId.get(watchpoint);
            assertNotNull(watched, result.toString());
            assertEquals("watchpoint", watched.get("kind").getAsString());
            assertEquals("count", watched.get("field").getAsString());
            assertEquals(FIELDS_PATH, watched.get("path").getAsString());
            assertTrue(watched.get("modification").getAsBoolean());
            assertTrue(watched.get("access").getAsBoolean());
            JsonObject loaded = byId.get(classLoad);
            assertNotNull(loaded, result.toString());
            assertEquals("classLoad", loaded.get("kind").getAsString());
            assertEquals("app.Fields$Late", loaded.get("type").getAsString());
        }

        private String setField(String field, String more) throws ToolFailure {
            return structured(new SetBreakpointTool(environment()), "{\"field\":\"%s\"%s}".formatted(field, more))
                .get("id").getAsString();
        }

        private JsonObject firstStop(LaunchRegistry.Entry entry) throws ToolFailure {
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            assertEquals(1, result.getAsJsonArray("stops").size(), result.toString());
            return result.getAsJsonArray("stops").get(0).getAsJsonObject();
        }
    }

    @Nested
    class Launches {

        @Test
        void shouldStopAnAgentLaunchAtAnAgentBreakpoint() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.suspension() != null), "The agent launch did not stop");
        }

        @Test
        void shouldNotStopAUserLaunchAtAnAgentBreakpoint() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            ILaunch launch = userLaunch("Debug Counter");

            // ASSERT
            assertTrue(waitFor(launch::isTerminated), "The user launch stopped at the agent's breakpoint");
            assertEquals(0, exitCode(launch));
        }

        @Test
        void shouldNotStopAnAgentLaunchAtAUserBreakpoint() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            userBreakpoint(COUNTER_PATH, "app.Counter", COUNTER_LOOP_LINE);

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The agent launch stopped at a user breakpoint");
            assertEquals(0, exitCode(entry.launch()));
        }

        @Test
        void shouldStopAnAgentLaunchAtAUserBreakpointWhenAsked()
            throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            userBreakpoint(COUNTER_PATH, "app.Counter", COUNTER_LOOP_LINE);

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", ",\"userBreakpoints\":true");

            // ASSERT
            assertTrue(waitFor(() -> entry.suspension() != null), "The agent launch did not stop");
        }

        @Test
        void shouldSkipAnAgentBreakpointOffTheLaunchsList() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", ",\"breakpoints\":[]");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The launch stopped at an unlisted breakpoint");
            assertEquals(0, exitCode(entry.launch()));
        }

        @Test
        void shouldAddABreakpointToARunningLaunch() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", ",\"breakpoints\":[]");

            // ACT
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, ",\"launches\":[\"%s\"]".formatted(entry.id()));

            // ASSERT
            assertTrue(waitFor(() -> entry.suspension() != null), "The running launch did not get the breakpoint");
        }

        @Test
        void shouldStopAUserLaunchOnceTheSettingIsOn() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            ILaunch launch = userLaunch("Debug Looper");
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);
            Thread.sleep(500);
            assertNull(entry.suspension(), "The user launch stopped before the setting was on");

            // ACT
            DebugToolsTest.this.settings.set(settings(true, true));
            debugger().userLaunchesSettingChanged();

            // ASSERT
            assertTrue(waitFor(() -> entry.suspension() != null), "The user launch did not stop");
        }

        @Test
        void shouldRefuseDebugModeWithoutTheDebugTier() {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(false, false));

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new LaunchTool(environment()),
                                                          "{\"configuration\":\"Debug Counter\",\"mode\":\"debug\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("debug tier"), failure.getMessage());
        }

        @Test
        void shouldNotStopARunningUserLaunchAtAnAgentBreakpointSetLater() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            ILaunch launch = userLaunch("Debug Looper");
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");

            // ACT
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");

            // ASSERT
            Thread.sleep(1000);
            assertEquals(List.of(), debugger().stops().of(launch), "The user launch stopped at the agent's breakpoint");
        }

        @Test
        void shouldTakeAgentBreakpointsOutOfAUserLaunchWhenTheSettingTurnsOff()
            throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(true, true));
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");
            ILaunch launch = userLaunch("Debug Looper");
            assertTrue(waitFor(() -> debugger().stops().of(launch).isEmpty() == false), "The user launch did not stop");

            // ACT
            DebugToolsTest.this.settings.set(settings(false, true));
            debugger().userLaunchesSettingChanged();
            debugger().stops().of(launch).getFirst().thread().resume();

            // ASSERT
            assertTrue(waitFor(() -> debugger().stops().of(launch).isEmpty()), "The user launch did not resume");
            Thread.sleep(1000);
            assertEquals(List.of(), debugger().stops().of(launch), "The user launch stopped again");
        }

        @Test
        void shouldNotStopARunningAgentLaunchAtAUserBreakpointAddedLater()
            throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", "");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");

            // ACT
            userBreakpoint(LOOPER_PATH, "app.Looper", LOOPER_TICK_LINE);

            // ASSERT
            Thread.sleep(1000);
            assertEquals(List.of(), debugger().stops().of(entry.launch()), "The agent launch stopped at the user's breakpoint");
        }

        @Test
        void shouldKeepABreakpointForNamedLaunchesOutOfOtherRuns() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry named = launch("Debug Looper", ",\"breakpoints\":[]");
            LaunchRegistry.Entry other = launch("Debug Looper", "");
            assertTrue(waitFor(() -> other.console().read(null, 10).text().contains("looping")), "Looper did not run");

            // ACT
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, ",\"launches\":[\"%s\"]".formatted(named.id()));

            // ASSERT
            assertTrue(waitFor(() -> debugger().stops().of(named.launch()).isEmpty() == false), "The named launch did not stop");
            Thread.sleep(1000);
            assertEquals(List.of(), debugger().stops().of(other.launch()), "The other launch stopped");
        }

        @Test
        void shouldRefuseANamedLaunchInRunMode() throws ToolFailure {
            // ARRANGE
            JsonObject started = structured(new LaunchTool(environment()), "{\"configuration\":\"Debug Looper\"}");
            String id = started.get("launch").getAsString();

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> setLine(LOOPER_PATH, LOOPER_TICK_LINE, ",\"launches\":[\"%s\"]".formatted(id)));

            // ASSERT
            assertTrue(failure.getMessage().contains("not started in debug mode"), failure.getMessage());
        }

        @Test
        void shouldNotNameAStopInTheLaunchListWithoutTheDebugTier() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Counter", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "The launch did not stop");
            DebugToolsTest.this.settings.set(settings(false, false));

            // ACT
            ToolResult result = call(new ListLaunchesTool(environment()), "{}");

            // ASSERT
            assertFalse(result.text().contains("get_stack"), result.text());
            assertTrue(result.text().contains("the user resumes it in Eclipse"), result.text());
        }

        @Test
        void shouldRefuseBreakpointsInRunMode() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new LaunchTool(environment()),
                                                          "{\"configuration\":\"Debug Counter\",\"breakpoints\":[]}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("debug mode only"), failure.getMessage());
        }
    }

    @Nested
    class Logpoints {

        /// The log expression `"i=" + i` as a JSON argument.
        private static final String LOG_I = ",\"log\":\"\\\"i=\\\" + i\"";

        @Test
        void shouldLogEachHitWithoutStopping() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, LOG_I);

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The launch stopped at the logpoint");
            assertEquals(0, exitCode(entry.launch()));
            assertEquals(List.of("i=0", "i=1", "i=2"), logged(entry, "text"));
        }

        @Test
        void shouldLogOnlyWhereTheConditionHolds() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, ",\"condition\":\"i == 1\"" + LOG_I);

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The launch stopped at the logpoint");
            assertEquals(List.of("i=1"), logged(entry, "text"));
        }

        @Test
        void shouldLogWhyAnExpressionDoesNotCompile() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, ",\"log\":\"noSuchVariable\"");

            // ACT
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ASSERT
            assertTrue(waitFor(() -> entry.launch().isTerminated()), "The launch stopped at the logpoint");
            List<String> errors = logged(entry, "error");
            assertEquals(3, errors.size(), errors.toString());
            assertTrue(errors.getFirst().startsWith("does not compile"), errors.getFirst());
        }

        @Test
        void shouldNotLogInAUserLaunch() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, LOG_I);

            // ACT
            ILaunch launch = userLaunch("Debug Counter");

            // ASSERT
            assertTrue(waitFor(launch::isTerminated), "The user launch stopped at the agent's logpoint");
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);
            List<LogpointLog.Entry> hits = debugger().logpoints() //
                                                     .read(0L, LogpointLog.CAPACITY, hit -> hit.launch().equals(entry.id()))
                                                     .entries();
            assertEquals(List.of(), hits);
        }

        @Test
        void shouldListTheExpression() throws ToolFailure {
            // ARRANGE
            String id = setLine(COUNTER_PATH, COUNTER_LOOP_LINE, LOG_I);

            // ACT
            JsonObject result = structured(new ListBreakpointsTool(environment()), "{}");

            // ASSERT
            JsonObject listed = null;
            for (JsonElement element : result.getAsJsonArray("breakpoints")) {
                JsonObject breakpoint = element.getAsJsonObject();
                if (breakpoint.has("id") && breakpoint.get("id").getAsString().equals(id)) {
                    listed = breakpoint;
                }
            }
            assertNotNull(listed, result.toString());
            assertEquals("\"i=\" + i", listed.get("log").getAsString());
        }

        @Test
        void shouldRefuseALogOnAnException() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetBreakpointTool(environment()),
                                                          "{\"exception\":\"java.lang.IllegalStateException\"" + LOG_I + "}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("cannot log"), failure.getMessage());
        }

        @Test
        void shouldRefuseASuspendPolicy() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> setLine(COUNTER_PATH,
                                                             COUNTER_LOOP_LINE,
                                                             ",\"suspendPolicy\":\"vm\"" + LOG_I));

            // ASSERT
            assertTrue(failure.getMessage().contains("suspendPolicy"), failure.getMessage());
        }

        /// The given field of every hit the launch logged, oldest first.
        private List<String> logged(LaunchRegistry.Entry entry, String field) throws ToolFailure {
            JsonObject result = structured(new ReadLogpointsTool(environment()),
                                           "{\"launch\":\"%s\",\"offset\":0}".formatted(entry.id()));
            List<String> values = new ArrayList<>();
            for (JsonElement element : result.getAsJsonArray("entries")) {
                JsonObject hit = element.getAsJsonObject();
                if (hit.has(field)) {
                    values.add(hit.get(field).getAsString());
                }
            }

            return values;
        }
    }

    @Nested
    class Stack {

        @Test
        void shouldSuspendAThreadThatRunsBesideAnOpenStop() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(BUSY_PATH, BUSY_MAIN_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Busy", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "Busy did not stop");

            // ACT
            JsonObject result = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ASSERT
            assertTrue(result.getAsJsonArray("stops").toString().contains("\"thread\":\"spinner\""), result.toString());
        }

        @Test
        void shouldNameTheThreadOfTheStopInTheLaunchList() throws ToolFailure, InterruptedException, DebugException {
            // ARRANGE
            setLine(BUSY_PATH, BUSY_MAIN_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Busy", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "Busy did not stop");
            structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ACT
            JsonObject result = structured(new ListLaunchesTool(environment()), "{}");

            // ASSERT
            JsonObject listed = null;
            for (JsonElement element : result.getAsJsonArray("launches")) {
                if (element.getAsJsonObject().get("id").getAsString().equals(entry.id())) {
                    listed = element.getAsJsonObject();
                }
            }
            assertNotNull(listed, result.toString());
            Stops.Stop stop = debugger().stops().find(listed.get("stop").getAsString());
            assertNotNull(stop);
            assertEquals(stop.thread().getName(), listed.get("suspendedThread").getAsString());
        }

        @Test
        void shouldWaitForTheFirstStop() throws ToolFailure {
            // ARRANGE
            String breakpoint = setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ACT
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));

            // ASSERT
            JsonObject stop = result.getAsJsonArray("stops").get(0).getAsJsonObject();
            assertEquals("breakpoint", stop.get("reason").getAsString());
            assertEquals(breakpoint, stop.get("breakpoint").getAsString());
            JsonObject top = stop.getAsJsonArray("frames").get(0).getAsJsonObject();
            assertEquals("app.Counter.main(String[])", top.get("method").getAsString());
            assertEquals(COUNTER_LOOP_LINE, top.get("line").getAsInt());
            assertEquals(COUNTER_PATH, top.get("path").getAsString());
        }

        @Test
        void shouldNameTheStopInTheLaunchList() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Counter", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "The launch did not stop");
            String stop = debugger().stops().of(entry.launch()).getFirst().id();

            // ACT
            JsonObject result = structured(new ListLaunchesTool(environment()), "{}");

            // ASSERT
            JsonObject listed = null;
            for (JsonElement element : result.getAsJsonArray("launches")) {
                if (element.getAsJsonObject().get("id").getAsString().equals(entry.id())) {
                    listed = element.getAsJsonObject();
                }
            }
            assertNotNull(listed);
            assertEquals(stop, listed.get("stop").getAsString());
        }

        @Test
        void shouldReportAnEndedLaunch() throws ToolFailure {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ACT
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));

            // ASSERT
            assertTrue(result.get("ended").getAsBoolean(), result.toString());
            assertEquals(0, result.get("exitCode").getAsInt());
            assertEquals(0, result.getAsJsonArray("stops").size());
        }

        @Test
        void shouldGiveEachStoppedThreadItsOwnStop() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(TWINS_PATH, TWINS_WORK_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Twins", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).size() == 2), "Both threads did not stop");

            // ACT
            JsonObject result = structured(new GetStackTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ASSERT
            Set<String> threads = new HashSet<>();
            Set<String> ids = new HashSet<>();
            for (JsonElement element : result.getAsJsonArray("stops")) {
                threads.add(element.getAsJsonObject().get("thread").getAsString());
                ids.add(element.getAsJsonObject().get("id").getAsString());
            }
            assertEquals(Set.of("first", "second"), threads);
            assertEquals(2, ids.size());
        }

        @Test
        void shouldSuspendARunningLaunch() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", "");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");

            // ACT
            JsonObject result = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ASSERT
            JsonObject main = null;
            for (JsonElement element : result.getAsJsonArray("stops")) {
                if (element.getAsJsonObject().get("thread").getAsString().equals("main")) {
                    main = element.getAsJsonObject();
                }
            }
            assertNotNull(main, result.toString());
            assertEquals("suspend", main.get("reason").getAsString());
        }

        @Test
        void shouldRefuseAUserLaunch() throws CoreException {
            // ARRANGE
            ILaunch launch = userLaunch("Debug Looper");
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetStackTool(environment()),
                                                          "{\"launch\":\"%s\"}".formatted(entry.id())));

            // ASSERT
            assertTrue(failure.getMessage().contains("may debug launches I started"), failure.getMessage());
        }
    }

    @Nested
    class Threads {

        @Test
        void shouldListTheThreadsWithTheirStatesWithoutStoppingThem() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Deadlock", "");

            // ACT
            AtomicReference<JsonObject> result = new AtomicReference<>();
            boolean blocked = waitFor(() -> {
                result.set(threads(entry, false));
                return "monitor".equals(state(result.get(), "left")) && "monitor".equals(state(result.get(), "right"));
            });

            // ASSERT
            assertTrue(blocked, String.valueOf(result.get()));
            JsonObject left = thread(result.get(), "left");
            assertFalse(left.get("daemon").getAsBoolean());
            assertNull(left.get("frames"), left.toString());
            assertNotNull(thread(result.get(), "main"));
            assertEquals(List.of(), debugger().stops().of(entry.launch()));
        }

        @Test
        void shouldFindTheDeadlockInADump() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = deadlocked();

            // ACT
            JsonObject result = threads(entry, true);

            // ASSERT
            assertTrue(result.get("monitors").getAsBoolean(), result.toString());
            assertEquals(1, result.getAsJsonArray("deadlocks").size(), result.toString());
            JsonObject deadlock = result.getAsJsonArray("deadlocks").get(0).getAsJsonObject();
            Set<String> threads = new HashSet<>();
            deadlock.getAsJsonArray("threads").forEach(name -> threads.add(name.getAsString()));
            assertEquals(Set.of("left", "right"), threads);
            assertEquals(2, deadlock.getAsJsonArray("monitors").size());

            JsonObject left = thread(result, "left");
            assertEquals("right", left.get("owner").getAsString());
            assertTrue(left.get("waitsFor").getAsString().startsWith("java.lang.Object (id="), left.toString());
            assertEquals(1, left.getAsJsonArray("holds").size());
            JsonObject top = left.getAsJsonArray("frames").get(0).getAsJsonObject();
            assertEquals("app.Deadlock.lock(Object, Object)", top.get("method").getAsString());
            assertEquals(DEADLOCK_PATH, top.get("path").getAsString());
            assertTrue(result.toString().contains("java.util.concurrent"), result.toString());
            assertEquals(List.of(), debugger().stops().of(entry.launch()));
        }

        @Test
        void shouldKeepAStopAndLetTheOtherThreadsRunAfterADump() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(DEADLOCK_PATH, DEADLOCK_PAUSE_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Deadlock", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "pauser did not stop");
            String stop = debugger().stops().of(entry.launch()).getFirst().id();

            // ACT
            JsonObject result = threads(entry, true);

            // ASSERT
            JsonObject pauser = thread(result, "pauser");
            assertEquals(stop, pauser.get("stop").getAsString());
            assertTrue(pauser.get("daemon").getAsBoolean());
            assertNull(thread(result, "main").get("stop"));
            assertEquals(List.of(stop), debugger().stops().of(entry.launch()).stream().map(Stops.Stop::id).toList());
            long printed = entry.console().read(null, 1).nextOffset();
            assertTrue(waitFor(() -> entry.console().read(null, 1).nextOffset() > printed), "main does not tick again");
        }

        @Test
        void shouldDumpAThreadThatRunsAnEvaluation() throws ToolFailure, InterruptedException {
            // ARRANGE: the evaluation of size() sleeps for a minute and runs on after its timeout
            setLine(SLOW_LISTS_PATH, SLOW_LISTS_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug SlowLists", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "main did not stop");
            String stop = debugger().stops().of(entry.launch()).getFirst().id();
            ToolResult evaluated = call(new EvaluateTool(environment()),
                                        "{\"stop\":\"%s\",\"expression\":\"slow.size()\",\"timeoutSeconds\":1}"
                                            .formatted(stop));
            assertTrue(evaluated.isError(), evaluated.text());

            // ACT
            JsonObject result = threads(entry, true);

            // ASSERT
            JsonObject main = thread(result, "main");
            assertNotNull(main.get("frames"), main.toString());
        }

        @Test
        void shouldRefuseAUserLaunch() throws CoreException {
            // ARRANGE
            ILaunch launch = userLaunch("Debug Deadlock");
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetThreadsTool(environment()),
                                                          "{\"launch\":\"%s\",\"dump\":true}".formatted(entry.id())));

            // ASSERT
            assertTrue(failure.getMessage().contains("may debug launches I started"), failure.getMessage());
        }

        /// A launch of [#DEADLOCK] whose two threads are blocked on each other.
        private LaunchRegistry.Entry deadlocked() throws ToolFailure, InterruptedException {
            LaunchRegistry.Entry entry = launch("Debug Deadlock", "");
            AtomicReference<JsonObject> result = new AtomicReference<>();
            assertTrue(waitFor(() -> {
                result.set(threads(entry, false));
                return "monitor".equals(state(result.get(), "left")) && "monitor".equals(state(result.get(), "right"));
            }), String.valueOf(result.get()));
            return entry;
        }

        private JsonObject threads(LaunchRegistry.Entry entry, boolean dump) {
            try {
                return structured(new GetThreadsTool(environment()),
                                  "{\"launch\":\"%s\",\"dump\":%b}".formatted(entry.id(), dump));
            }
            catch (ToolFailure e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }

        private static @Nullable String state(JsonObject result, String name) {
            for (JsonElement element : result.getAsJsonArray("threads")) {
                if (element.getAsJsonObject().get("name").getAsString().equals(name)) {
                    return element.getAsJsonObject().get("state").getAsString();
                }
            }

            return null;
        }

        private static JsonObject thread(JsonObject result, String name) {
            for (JsonElement element : result.getAsJsonArray("threads")) {
                if (element.getAsJsonObject().get("name").getAsString().equals(name)) {
                    return element.getAsJsonObject();
                }
            }

            throw new AssertionError("No thread " + name + " in " + result);
        }
    }

    @Nested
    class Variables {

        @Test
        void shouldListTheTopFramesLocalsInTheStop() throws ToolFailure {
            // ARRANGE
            setLine(SHAPES_PATH, SHAPES_DRAW_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Shapes", "");

            // ACT
            JsonObject stop = firstStop(entry);

            // ASSERT
            JsonObject variables = byName(stop.getAsJsonArray("variables"));
            assertEquals("3", variables.getAsJsonObject("count").get("value").getAsString());
            assertEquals("3", variables.getAsJsonObject("boxed").get("value").getAsString());
            assertEquals(1500, variables.getAsJsonObject("label").get("truncated").getAsInt());
            assertEquals("int[3]", variables.getAsJsonObject("numbers").get("value").getAsString());
            assertEquals("app.Shapes", stop.getAsJsonObject("this").get("type").getAsString());
            assertEquals(3, stop.getAsJsonObject("this").get("fields").getAsInt());
        }

        @Test
        void shouldRefuseANegativeCursor() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetVariablesTool(environment()),
                                                          "{\"stop\":\"%s\",\"path\":\"this.names\",\"cursor\":\"-1\"}".formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("cursor"), failure.getMessage());
        }

        @Test
        void shouldShowTheElementsOfAList() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"this.names\"}".formatted(stop));

            // ASSERT
            assertEquals(2, result.get("total").getAsInt());
            JsonObject first = result.getAsJsonArray("variables").get(0).getAsJsonObject();
            assertEquals("circle", first.get("value").getAsString());
        }

        @Test
        void shouldKeepTheStopWhileAListsElementsAreRead() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);
            structured(new GetVariablesTool(environment()), "{\"stop\":\"%s\",\"path\":\"this.names\"}".formatted(stop));

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"this.names\"}".formatted(stop));

            // ASSERT
            assertEquals(stop, result.get("stop").getAsString());
        }

        @Test
        void shouldKeepTheStopDuringAMethodCallFromTheVariablesView() throws Exception {
            // ARRANGE
            setLine(SLOW_LISTS_PATH, SLOW_LISTS_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug SlowLists", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "SlowLists did not stop");
            Stops.Stop stop = debugger().stops().of(entry.launch()).get(0);
            IJavaStackFrame frame = (IJavaStackFrame) stop.thread().getTopStackFrame();
            assertNotNull(frame);
            IJavaVariable slow = frame.findVariable("slow");
            assertNotNull(slow);
            IJavaObject list = (IJavaObject) slow.getValue();
            Thread caller = new Thread(() -> {
                try {
                    list.sendMessage("size", "()I", null, stop.thread(), false);
                }
                catch (DebugException _) {
                    // Ends with the launch
                }
            });
            caller.setDaemon(true);
            caller.start();
            assertTrue(waitFor(() -> stop.thread().isSuspended() == false), "The method call did not start");

            // ACT
            debugger().stops().refresh(entry.launch());

            // ASSERT
            assertEquals(List.of(stop), debugger().stops().of(entry.launch()));
        }

        @Test
        void shouldReadAListInTheThreadOfTheStop() throws ToolFailure, InterruptedException, DebugException {
            // ARRANGE
            setLine(LISTS_PATH, LISTS_MAIN_LINE, "");
            setLine(LISTS_PATH, LISTS_WORK_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Lists", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).size() == 2), "Both threads did not stop");
            String worker = null;
            for (Stops.Stop stop : debugger().stops().of(entry.launch())) {
                if (stop.thread().getName().equals("worker")) {
                    worker = stop.id();
                }
            }
            assertNotNull(worker);

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"here\"}".formatted(worker));

            // ASSERT
            JsonObject first = result.getAsJsonArray("variables").get(0).getAsJsonObject();
            assertEquals("worker", first.get("value").getAsString());
        }

        @Test
        void shouldShowTheFieldsOfAListWhoseElementsTakeTooLong() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(SLOW_LISTS_PATH, SLOW_LISTS_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug SlowLists", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "SlowLists did not stop");

            // ACT
            JsonObject result = assertTimeoutPreemptively(Duration.ofSeconds(40),
                                                          () -> structured(new GetStackTool(environment()),
                                                                           "{\"launch\":\"%s\"}".formatted(entry.id())));

            // ASSERT
            JsonObject slow = byName(result.getAsJsonArray("stops").get(0).getAsJsonObject().getAsJsonArray("variables"))
                                  .getAsJsonObject("slow");
            assertFalse(slow.get("value").getAsString().contains("size="), slow.toString());
        }

        @Test
        void shouldShowAnEnumByName() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"this.color\"}".formatted(stop));

            // ASSERT
            assertEquals("GREEN", result.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldReadAnArrayElement() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"numbers[1]\"}".formatted(stop));

            // ASSERT
            assertEquals("2", result.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldExpandThisWithDepth() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"depth\":2}".formatted(stop));

            // ASSERT
            JsonObject self = byName(result.getAsJsonArray("variables")).getAsJsonObject("this");
            JsonObject fields = byName(self.getAsJsonArray("children"));
            assertEquals("GREEN", fields.getAsJsonObject("color").get("value").getAsString());
        }

        @Test
        void shouldRefuseAPathToNothing() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetVariablesTool(environment()),
                                                          "{\"stop\":\"%s\",\"path\":\"this.size\"}".formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("no field 'size'"), failure.getMessage());
        }

        @Test
        void shouldMarkWhatChangedAndRefuseTheEndedStop() throws ToolFailure, DebugException, InterruptedException {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Counter", "");
            JsonObject first = firstStop(entry);
            String firstId = first.get("id").getAsString();

            // ACT
            Stops.Stop open = debugger().stops().find(firstId);
            assertNotNull(open);
            open.thread().resume();
            assertTrue(waitFor(() -> {
                List<Stops.Stop> stops = debugger().stops().of(entry.launch());
                return stops.isEmpty() == false && stops.getFirst().id().equals(firstId) == false;
            }), "The loop did not stop again");
            JsonObject second = firstStop(entry);

            // ASSERT
            JsonObject variables = byName(second.getAsJsonArray("variables"));
            assertTrue(variables.getAsJsonObject("i").has("changed"), second.toString());
            assertFalse(variables.getAsJsonObject("total").has("changed"), second.toString());

            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetVariablesTool(environment()),
                                                          "{\"stop\":\"%s\"}".formatted(firstId)));
            assertTrue(failure.getMessage().contains(second.get("id").getAsString()), failure.getMessage());
        }

        /// Sets a breakpoint, starts the configuration and returns the id of its first stop.
        @Test
        void shouldAddAnObjectsToString() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Described", DESCRIBED_PATH, DESCRIBED_PRINT_LINE);

            // ACT
            JsonObject result = described(stop, "named");

            // ASSERT
            assertEquals("Named box", result.getAsJsonObject("value").get("toString").getAsString());
        }

        @Test
        void shouldReportAToStringThatThrows() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Described", DESCRIBED_PATH, DESCRIBED_PRINT_LINE);

            // ACT
            JsonObject result = described(stop, "broken");

            // ASSERT
            String failed = result.getAsJsonObject("value").get("toStringFailed").getAsString();
            assertTrue(failed.contains("java.lang.IllegalStateException: broken"), failed);
        }

        @Test
        void shouldReportAToStringThatRunsTooLong() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Described", DESCRIBED_PATH, DESCRIBED_PRINT_LINE);

            // ACT
            JsonObject result = described(stop, "slow");

            // ASSERT
            String failed = result.getAsJsonObject("value").get("toStringFailed").getAsString();
            assertTrue(failed.contains("ran longer than"), failed);
        }

        @Test
        void shouldRefuseToStringInAStopFromSuspend() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", ",\"breakpoints\":[]");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");
            JsonObject suspended = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));
            String stop = suspended.getAsJsonArray("stops").get(0).getAsJsonObject().get("id").getAsString();

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetVariablesTool(environment()),
                                                          "{\"stop\":\"%s\",\"toString\":true}".formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("comes from a suspend"), failure.getMessage());
        }

        @Test
        void shouldSetALocal() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = set(stop, "count", "42");

            // ASSERT
            assertEquals("3", result.getAsJsonObject("before").get("value").getAsString());
            assertEquals("42", result.getAsJsonObject("after").get("value").getAsString());
            assertEquals("42", read(stop, "count"));
        }

        @Test
        void shouldSetAStaticFieldToAMethodsResultThatTheProgramReads() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Fields", FIELDS_PATH, FIELDS_READ_LINE);

            // ACT
            set(stop, "count", "Integer.parseInt(\\\"41\\\") + 1");

            // ASSERT
            JsonObject stepped = structured(new ResumeTool(environment()),
                                            "{\"stop\":\"%s\",\"action\":\"step_over\"}".formatted(stop));
            String next = stepped.getAsJsonObject("stop").get("id").getAsString();
            assertEquals("42", read(next, "seen"));
        }

        @Test
        void shouldSetAnArrayElement() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            set(stop, "numbers[1]", "20");

            // ASSERT
            assertEquals("20", read(stop, "numbers[1]"));
        }

        @Test
        void shouldBoxAValueIntoAWrapper() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = set(stop, "boxed", "5");

            // ASSERT
            assertEquals("5", result.getAsJsonObject("after").get("value").getAsString());
        }

        @Test
        void shouldNarrowAConstantThatFits() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Fields", FIELDS_PATH, FIELDS_READ_LINE);

            // ACT
            JsonObject result = set(stop, "small", "5");

            // ASSERT
            assertEquals("5", result.getAsJsonObject("after").get("value").getAsString());
        }

        @Test
        void shouldRefuseAValueThatDoesNotFitWithTheCompilersReason() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Fields", FIELDS_PATH, FIELDS_READ_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> set(stop, "small", "300"));

            // ASSERT
            assertTrue(failure.getMessage().contains("does not fit small"), failure.getMessage());
            JsonObject small = structured(new EvaluateTool(environment()),
                                          "{\"stop\":\"%s\",\"expression\":\"small\"}".formatted(stop));
            assertEquals("0", small.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldWidenAnIntIntoALong() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Fields", FIELDS_PATH, FIELDS_READ_LINE);

            // ACT
            JsonObject result = set(stop, "total", "5");

            // ASSERT
            assertEquals("5", result.getAsJsonObject("after").get("value").getAsString());
        }

        @Test
        void shouldSetAVariableOfAFrameBelowTheTopToNull() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Swapper", SWAPPER_PATH, SWAPPER_RETURN_LINE);

            // ACT
            JsonObject result = structured(new SetVariableTool(environment()),
                                           "{\"stop\":\"%s\",\"frame\":1,\"variable\":\"args\",\"value\":\"null\"}"
                                               .formatted(stop));

            // ASSERT
            assertEquals(1, result.get("frame").getAsInt());
            assertEquals("null", result.getAsJsonObject("after").get("value").getAsString());
        }

        @Test
        void shouldReportACancelledCallAsCancelled() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> cancelledCall(new SetVariableTool(environment()),
                                                                   "{\"stop\":\"%s\",\"variable\":\"count\",\"value\":\"42\"}"
                                                                       .formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("cancelled"), failure.getMessage());
            assertEquals("3", read(stop, "count"));
        }

        @Test
        void shouldRefuseAFinalField() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> set(stop, "this.color", "Color.RED"));

            // ASSERT
            assertTrue(failure.getMessage().contains("is final"), failure.getMessage());
            assertEquals("GREEN", read(stop, "this.color"));
        }

        @Test
        void shouldRefuseAnElementOfACollection() throws ToolFailure {
            // ARRANGE
            String stop = stopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new SetVariableTool(environment()),
                                                          "{\"stop\":\"%s\",\"variable\":\"this.names[0]\",\"value\":\"\\\"x\\\"\"}"
                                                              .formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("is a collection"), failure.getMessage());
        }

        @Test
        void shouldSetALiteralButRefuseACallInAStopFromSuspend() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", ",\"breakpoints\":[]");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");
            JsonObject suspended = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));
            JsonObject main = null;
            for (JsonElement element : suspended.getAsJsonArray("stops")) {
                if (element.getAsJsonObject().get("thread").getAsString().equals("main")) {
                    main = element.getAsJsonObject();
                }
            }
            assertNotNull(main, suspended.toString());
            String stop = main.get("id").getAsString();
            int found = -1;
            for (JsonElement element : main.getAsJsonArray("frames")) {
                if (element.getAsJsonObject().get("method").getAsString().equals("app.Looper.main(String[])")) {
                    found = element.getAsJsonObject().get("index").getAsInt();
                }
            }
            assertTrue(found >= 0, main.toString());
            int frame = found;
            String address = "{\"stop\":\"%s\",\"frame\":%d,\"variable\":\"ticks\",\"value\":\"%s\"}";

            // ACT
            JsonObject literal = structured(new SetVariableTool(environment()), address.formatted(stop, frame, "-5"));
            ToolFailure call = assertThrows(ToolFailure.class,
                                            () -> call(new SetVariableTool(environment()),
                                                       address.formatted(stop, frame, "Math.abs(-5)")));

            // ASSERT
            assertEquals("-5", literal.getAsJsonObject("after").get("value").getAsString());
            assertTrue(call.getMessage().contains("comes from a suspend"), call.getMessage());
        }

        private JsonObject set(String stop, String variable, String value) throws ToolFailure {
            return structured(new SetVariableTool(environment()),
                              "{\"stop\":\"%s\",\"variable\":\"%s\",\"value\":\"%s\"}".formatted(stop, variable, value));
        }

        private String read(String stop, String path) throws ToolFailure {
            return structured(new GetVariablesTool(environment()),
                              "{\"stop\":\"%s\",\"path\":\"%s\"}".formatted(stop, path))
                .getAsJsonObject("value").get("value").getAsString();
        }

        private JsonObject described(String stop, String path) throws ToolFailure {
            return structured(new GetVariablesTool(environment()),
                              "{\"stop\":\"%s\",\"path\":\"%s\",\"toString\":true}".formatted(stop, path));
        }

        private String stopIn(String configuration, String path, int line) throws ToolFailure {
            setLine(path, line, "");
            return firstStop(launch(configuration, "")).get("id").getAsString();
        }

        private JsonObject firstStop(LaunchRegistry.Entry entry) throws ToolFailure {
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            return result.getAsJsonArray("stops").get(0).getAsJsonObject();
        }

        /// Variables keyed by their name.
        private static JsonObject byName(com.google.gson.JsonArray variables) {
            JsonObject named = new JsonObject();
            for (JsonElement element : variables) {
                named.add(element.getAsJsonObject().get("name").getAsString(), element);
            }

            return named;
        }
    }

    @Nested
    class Resume {

        @Test
        void shouldStepOverToTheNextLine() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            JsonObject result = resume(stop, "step_over");

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertEquals("step", next.get("reason").getAsString());
            assertEquals(7, topFrame(next).get("line").getAsInt());
        }

        @Test
        void shouldStepIntoACall() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Looper", LOOPER_PATH, LOOPER_CALL_LINE);

            // ACT
            JsonObject result = resume(stop, "step_into");

            // ASSERT
            JsonObject top = topFrame(result.getAsJsonObject("stop"));
            assertEquals("app.Looper.tick()", top.get("method").getAsString());
            assertEquals(LOOPER_TICK_LINE, top.get("line").getAsInt());
        }

        @Test
        void shouldStepBackToTheCaller() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Looper", LOOPER_PATH, LOOPER_TICK_LINE);

            // ACT
            JsonObject result = resume(stop, "step_return");

            // ASSERT
            JsonObject top = topFrame(result.getAsJsonObject("stop"));
            assertEquals("app.Looper.main(String[])", top.get("method").getAsString());
        }

        @Test
        void shouldResumeToTheNextHit() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            JsonObject result = resume(stop, "resume");

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertEquals("breakpoint", next.get("reason").getAsString());
            assertEquals(COUNTER_LOOP_LINE, topFrame(next).get("line").getAsInt());
            assertFalse(next.get("id").getAsString().equals(stop));
        }

        @Test
        void shouldReportTheEndOfTheLaunch() throws ToolFailure, CoreException {
            // ARRANGE
            String stop = firstStopIn("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);
            for (String id : debugger().breakpoints().all().keySet()) {
                debugger().breakpoints().remove(id);
            }

            // ACT
            JsonObject result = resume(stop, "resume");

            // ASSERT
            assertEquals("ended", result.get("state").getAsString());
            assertEquals(0, result.get("exitCode").getAsInt());
        }

        @Test
        void shouldWaitForItsOwnThreadAndNameTheOtherStop() throws ToolFailure, InterruptedException, DebugException {
            // ARRANGE
            setLine(TWINS_PATH, TWINS_WORK_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Twins", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).size() == 2), "Both threads did not stop");
            Stops.Stop first = debugger().stops().of(entry.launch()).getFirst();
            Stops.Stop second = debugger().stops().of(entry.launch()).getLast();

            // ACT
            JsonObject result = resume(first.id(), "step_over");

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertEquals(first.thread().getName(), next.get("thread").getAsString());
            assertTrue(result.getAsJsonArray("otherStops").toString().contains(second.id()), result.toString());
        }

        @Test
        void shouldReportALaunchThatStillRuns() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", "");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");
            JsonObject suspended = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));
            String stop = null;
            for (JsonElement element : suspended.getAsJsonArray("stops")) {
                if (element.getAsJsonObject().get("thread").getAsString().equals("main")) {
                    stop = element.getAsJsonObject().get("id").getAsString();
                }
            }
            assertNotNull(stop);

            // ACT
            JsonObject result = structured(new ResumeTool(environment()),
                                           "{\"stop\":\"%s\",\"waitSeconds\":1}".formatted(stop));

            // ASSERT
            assertEquals("running", result.get("state").getAsString());
        }

        @Test
        void shouldNameEclipsesUncaughtExceptionBreakpointAndTheThrownType() throws ToolFailure, CoreException {
            // ARRANGE
            setLine(THROWER_PATH, THROWER_PRINT_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Thrower", ",\"userBreakpoints\":true");
            JsonObject stack = structured(new GetStackTool(environment()),
                                          "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            String stop = stack.getAsJsonArray("stops").get(0).getAsJsonObject().get("id").getAsString();
            IJavaExceptionBreakpoint uncaught = eclipsesUncaughtExceptionBreakpoint();
            for (IDebugTarget target : entry.launch().getDebugTargets()) {
                target.breakpointAdded(uncaught);
            }

            // ACT
            JsonObject result = resume(stop, "resume");

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertNotNull(next, result.toString());
            assertEquals("exception", next.get("reason").getAsString());
            assertEquals("eclipse", next.get("breakpoint").getAsString());
            assertEquals("java.lang.IllegalStateException", next.get("exception").getAsString());
        }

        @Test
        void shouldDropToAFrameAndStopAtTheStartOfItsMethod() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            JsonObject result = structured(new ResumeTool(environment()),
                                           "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":0}".formatted(stop));

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertNotNull(next, result.toString());
            assertFalse(next.get("id").getAsString().equals(stop));
            JsonObject top = topFrame(next);
            assertEquals("app.Shapes.draw(int)", top.get("method").getAsString());
            assertEquals(SHAPES_DRAW_START_LINE, top.get("line").getAsInt());
            assertTrue(result.get("note").getAsString().contains("side effect"), result.toString());
        }

        @Test
        void shouldDropToAFrameOfAFilteredClassAndStopAtItsStart() throws ToolFailure {
            // ARRANGE
            JsonObject stop = firstStopObject("Debug Each", EACH_PATH, EACH_LAMBDA_LINE);
            String id = stop.get("id").getAsString();
            Stops.Stop open = debugger().stops().find(id);
            assertNotNull(open);
            ((IJavaDebugTarget) open.thread().getDebugTarget()).setStepFilters(new String[] { "java.*" });
            int forEach = -1;
            for (JsonElement element : stop.getAsJsonArray("frames")) {
                if (element.getAsJsonObject().get("method").getAsString().contains(".forEach(")) {
                    forEach = element.getAsJsonObject().get("index").getAsInt();
                }
            }
            assertTrue(forEach > 0, stop.toString());

            // ACT
            JsonObject result = structured(new ResumeTool(environment()),
                                           "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":%d}".formatted(id,
                                                                                                                         forEach));

            // ASSERT
            JsonObject next = result.getAsJsonObject("stop");
            assertNotNull(next, result.toString());
            assertTrue(topFrame(next).get("method").getAsString().contains(".forEach("), result.toString());
        }

        @Test
        void shouldRefuseToDropToAFrameWhileTheThreadRunsAnEvaluation() throws ToolFailure, InterruptedException {
            // ARRANGE: the evaluation of size() sleeps for a minute and runs on after its timeout
            setLine(SLOW_LISTS_PATH, SLOW_LISTS_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug SlowLists", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "main did not stop");
            String stop = debugger().stops().of(entry.launch()).getFirst().id();
            ToolResult evaluated = call(new EvaluateTool(environment()),
                                        "{\"stop\":\"%s\",\"expression\":\"slow.size()\",\"timeoutSeconds\":1}"
                                            .formatted(stop));
            assertTrue(evaluated.isError(), evaluated.text());

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new ResumeTool(environment()),
                                                          "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":0}"
                                                              .formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("runs an evaluation"), failure.getMessage());
        }

        @Test
        void shouldRefuseToDropToTheBottomFrame() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new ResumeTool(environment()),
                                                          "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":1}"
                                                              .formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("bottom frame"), failure.getMessage());
        }

        @Test
        void shouldRefuseAFrameBeyondTheStack() throws ToolFailure {
            // ARRANGE
            String stop = firstStopIn("Debug Shapes", SHAPES_PATH, SHAPES_DRAW_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new ResumeTool(environment()),
                                                          "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":9}"
                                                              .formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("frame 9 does not exist"), failure.getMessage());
        }

        private JsonObject firstStopObject(String configuration, String path, int line) throws ToolFailure {
            setLine(path, line, "");
            LaunchRegistry.Entry entry = launch(configuration, "");
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            return result.getAsJsonArray("stops").get(0).getAsJsonObject();
        }

        private String firstStopIn(String configuration, String path, int line) throws ToolFailure {
            setLine(path, line, "");
            LaunchRegistry.Entry entry = launch(configuration, "");
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            return result.getAsJsonArray("stops").get(0).getAsJsonObject().get("id").getAsString();
        }

        private JsonObject resume(String stop, String action) throws ToolFailure {
            JsonObject result = structured(new ResumeTool(environment()),
                                           "{\"stop\":\"%s\",\"action\":\"%s\"}".formatted(stop, action));
            return result;
        }

        private static JsonObject topFrame(JsonObject stop) {
            return stop.getAsJsonArray("frames").get(0).getAsJsonObject();
        }
    }

    @Nested
    class TestRuns {

        @Test
        void shouldStopADebugTestRunAtABreakpoint() throws ToolFailure {
            // ARRANGE
            setLine(ADDER_TEST_PATH, ADDER_ASSERT_LINE, "");

            // ACT
            JsonObject result = structured(new RunTestsTool(environment()),
                                           "{\"symbol\":\"tests.AdderTest\",\"debug\":true}");

            // ASSERT
            JsonObject stop = result.getAsJsonObject("stop");
            assertNotNull(stop, result.toString());
            JsonObject top = stop.getAsJsonArray("frames").get(0).getAsJsonObject();
            assertEquals(ADDER_ASSERT_LINE, top.get("line").getAsInt());
            assertFalse(stop.getAsJsonArray("variables").isEmpty(), result.toString());
            JsonObject sum = stop.getAsJsonArray("variables").get(0).getAsJsonObject();
            assertEquals("sum", sum.get("name").getAsString());
            assertEquals("4", sum.get("value").getAsString());
        }

        @Test
        void shouldReadTheResultsAfterResuming() throws ToolFailure {
            // ARRANGE
            setLine(ADDER_TEST_PATH, ADDER_ASSERT_LINE, "");
            JsonObject started = structured(new RunTestsTool(environment()),
                                            "{\"symbol\":\"tests.AdderTest\",\"debug\":true}");
            String stop = started.getAsJsonObject("stop").get("id").getAsString();
            String launch = started.get("launch").getAsString();

            // ACT
            JsonObject resumed = structured(new ResumeTool(environment()), "{\"stop\":\"%s\"}".formatted(stop));
            JsonObject results = structured(new GetTestResultsTool(environment()),
                                            "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(launch));

            // ASSERT
            assertEquals("ended", resumed.get("state").getAsString(), resumed.toString());
            assertTrue(resumed.get("testRun").getAsBoolean());
            assertTrue(results.get("finished").getAsBoolean(), results.toString());
            assertEquals(1, results.get("failed").getAsInt());
        }

        @Test
        void shouldStopListeningToARunThatEndedUnreadWhenTheNextStarts() throws ToolFailure, InterruptedException {
            // ARRANGE
            JsonObject started = structured(new RunTestsTool(environment()),
                                            "{\"symbol\":\"tests.SlowTest\",\"debug\":true,\"timeoutSeconds\":1}");
            LaunchRegistry.Entry entry = registry().find(started.get("launch").getAsString());
            assertNotNull(entry);
            JUnitRuns.Live first = registry().testRun(entry.launch());
            assertNotNull(first);
            assertTrue(waitFor(first::isOver), "The first run did not end");

            // ACT
            structured(new RunTestsTool(environment()), "{\"symbol\":\"tests.AdderTest\"}");

            // ASSERT
            assertFalse(first.isListening(), "The finished run still listens to JUnit");
        }

        @Test
        void shouldLeaveADebugRunGoingWhenTheTimeRunsOut() throws ToolFailure {
            // ACT
            JsonObject started = structured(new RunTestsTool(environment()),
                                            "{\"symbol\":\"tests.SlowTest\",\"debug\":true,\"timeoutSeconds\":1}");
            String launch = started.get("launch").getAsString();
            LaunchRegistry.Entry entry = registry().find(launch);
            assertNotNull(entry);
            boolean runningAfterTheCall = entry.launch().isTerminated() == false;
            JsonObject results = structured(new GetTestResultsTool(environment()),
                                            "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(launch));

            // ASSERT
            assertFalse(started.get("finished").getAsBoolean(), started.toString());
            assertTrue(runningAfterTheCall, "The timeout ended the debug run");
            assertTrue(results.get("finished").getAsBoolean(), results.toString());
            assertEquals(1, results.get("passed").getAsInt());
        }

        @Test
        void shouldRefuseDebugWithoutTheDebugTier() {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(false, false));

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new RunTestsTool(environment()),
                                                          "{\"symbol\":\"tests.AdderTest\",\"debug\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("debug tier"), failure.getMessage());
        }

        @Test
        void shouldRefuseResultsOfALaunchThatIsNoTestRun() throws ToolFailure {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Counter", "");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new GetTestResultsTool(environment()),
                                                          "{\"launch\":\"%s\"}".formatted(entry.id())));

            // ASSERT
            assertTrue(failure.getMessage().contains("no test run"), failure.getMessage());
        }
    }

    @Nested
    class Evaluate {

        @Test
        void shouldEvaluateAnExpressionOverTheFramesLocals() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            JsonObject result = evaluate(stop, "i + 40 + args.length");

            // ASSERT
            assertEquals("40", result.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldChangeTheProgramWithASideEffect() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Looper", LOOPER_PATH, LOOPER_TICK_LINE);
            evaluate(stop, "ticks = 1000");

            // ACT
            JsonObject result = evaluate(stop, "ticks");

            // ASSERT
            assertEquals("1000", result.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldExpandAResultWithGetVariables() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);
            String name = evaluate(stop, "java.util.List.of(7, 8, 9)").get("name").getAsString();

            // ACT
            JsonObject result = structured(new GetVariablesTool(environment()),
                                           "{\"stop\":\"%s\",\"path\":\"%s[2]\"}".formatted(stop, name));

            // ASSERT
            assertEquals("9", result.getAsJsonObject("value").get("value").getAsString());
        }

        @Test
        void shouldReportTheExceptionTheExpressionThrew() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            ToolResult result = call(new EvaluateTool(environment()),
                                     "{\"stop\":\"%s\",\"expression\":\"Integer.parseInt(\\\"x\\\")\"}".formatted(stop));

            // ASSERT
            assertTrue(result.isError(), result.text());
            JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals("java.lang.NumberFormatException", json.get("exception").getAsString(), result.text());
            assertEquals("For input string: \"x\"", json.get("message").getAsString());
        }

        @Test
        void shouldRefuseAnExpressionThatDoesNotCompile() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new EvaluateTool(environment()),
                                                          "{\"stop\":\"%s\",\"expression\":\"nothing + 1\"}".formatted(stop)));

            // ASSERT
            assertTrue(failure.getMessage().contains("does not compile"), failure.getMessage());
        }

        @Test
        void shouldEndAnEvaluationThatOutlivesItsTimeout() throws ToolFailure {
            // ARRANGE
            String stop = stopAt("Debug Counter", COUNTER_PATH, COUNTER_LOOP_LINE);

            // ACT
            ToolResult result = call(new EvaluateTool(environment()),
                                     "{\"stop\":\"%s\",\"expression\":\"Thread.sleep(5000)\",\"timeoutSeconds\":1}".formatted(stop));

            // ASSERT
            JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertTrue(json.has("timedOut"), result.text());
        }

        @Test
        void shouldRefuseAStopFromSuspend() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", ",\"breakpoints\":[]");
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")), "Looper did not run");
            JsonObject suspended = structured(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));
            String stop = suspended.getAsJsonArray("stops").get(0).getAsJsonObject().get("id").getAsString();

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> evaluate(stop, "1 + 1"));

            // ASSERT
            assertTrue(failure.getMessage().contains("comes from a suspend"), failure.getMessage());
        }

        private String stopAt(String configuration, String path, int line) throws ToolFailure {
            setLine(path, line, "");
            LaunchRegistry.Entry entry = launch(configuration, "");
            JsonObject result = structured(new GetStackTool(environment()),
                                           "{\"launch\":\"%s\",\"waitSeconds\":30}".formatted(entry.id()));
            return result.getAsJsonArray("stops").get(0).getAsJsonObject().get("id").getAsString();
        }

        private JsonObject evaluate(String stop, String expression) throws ToolFailure {
            return structured(new EvaluateTool(environment()),
                              "{\"stop\":\"%s\",\"expression\":\"%s\"}".formatted(stop, expression));
        }
    }

    @Nested
    class HotCodeReplace {

        private final List<String> globalCalls = new ArrayList<>();

        private final IJavaHotCodeReplaceListener spy = new IJavaHotCodeReplaceListener() {

            @Override
            public void hotCodeReplaceSucceeded(@Nullable IJavaDebugTarget target) {
                HotCodeReplace.this.globalCalls.add("succeeded");
            }

            @Override
            public void hotCodeReplaceFailed(@Nullable IJavaDebugTarget target, @Nullable DebugException exception) {
                HotCodeReplace.this.globalCalls.add("failed");
            }

            @Override
            public void obsoleteMethods(@Nullable IJavaDebugTarget target) {
                HotCodeReplace.this.globalCalls.add("obsolete");
            }
        };

        @Test
        void shouldReportASupportedChangeAsReplaced() throws Exception {
            // ARRANGE
            LaunchRegistry.Entry entry = stoppedSwapper();

            // ACT
            JsonObject result = afterChange(entry, SWAPPER.replace("int value = 1;", "int value = 2;"));

            // ASSERT
            assertTrue(result.getAsJsonArray("hotCodeReplace").toString().contains("\"replaced\""), result.toString());
        }

        @Test
        void shouldReportAnAddedFieldAsFailedWithoutTheGlobalListeners() throws Exception {
            // ARRANGE
            LaunchRegistry.Entry entry = stoppedSwapper();

            // ACT
            JsonObject result = afterChange(entry, SWAPPER.replace("public class Swapper {", "public class Swapper { static int added;"));

            // ASSERT
            assertTrue(result.getAsJsonArray("hotCodeReplace").toString().contains("\"failed\""), result.toString());
            assertEquals(List.of(), this.globalCalls);
        }

        @Test
        void shouldMarkTheFrameOfAClassThatWasNotReplacedAsStale() throws Exception {
            // ARRANGE
            LaunchRegistry.Entry entry = stoppedSwapper();
            afterChange(entry, SWAPPER.replace("public class Swapper {", "public class Swapper { static int added;"));

            // ACT
            JsonObject result = structured(new GetStackTool(environment()), "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ASSERT
            JsonObject top = result.getAsJsonArray("stops").get(0).getAsJsonObject().getAsJsonArray("frames").get(0).getAsJsonObject();
            assertTrue(top.has("stale"), top.toString());
        }

        private LaunchRegistry.Entry stoppedSwapper() throws ToolFailure, InterruptedException {
            JDIDebugModel.addHotCodeReplaceListener(this.spy);
            setLine(SWAPPER_PATH, SWAPPER_RETURN_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Swapper", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false), "Swapper did not stop");
            return entry;
        }

        /// Saves the source and builds, then reads the launch's stack until it carries a report.
        /// Restores the source and ends the launch afterwards.
        private JsonObject afterChange(LaunchRegistry.Entry entry, String source) throws Exception {
            TestJavaProject app = DebugToolsTest.this.project;
            assertNotNull(app);
            AtomicReference<JsonObject> reported = new AtomicReference<>();
            try {
                app.write("app/Swapper.java", source);
                app.project().build(IncrementalProjectBuilder.INCREMENTAL_BUILD, new NullProgressMonitor());

                assertTrue(waitFor(() -> {
                    try {
                        JsonObject stack = structured(new GetStackTool(environment()),
                                                      "{\"launch\":\"%s\"}".formatted(entry.id()));
                        if (stack.has("hotCodeReplace")) {
                            reported.set(stack);
                            return true;
                        }
                        return false;
                    }
                    catch (ToolFailure e) {
                        throw new IllegalStateException(e);
                    }
                }), "No hot code replace was reported");
            }
            finally {
                JDIDebugModel.removeHotCodeReplaceListener(this.spy);
            }

            JsonObject result = reported.get();
            assertNotNull(result);
            return result;
        }

        @AfterEach
        void restoreTheSource() throws CoreException {
            for (ILaunch launch : DebugToolsTest.this.manager.getLaunches()) {
                if (launch.isTerminated() == false) {
                    launch.terminate();
                }
            }

            TestJavaProject app = DebugToolsTest.this.project;
            assertNotNull(app);
            app.write("app/Swapper.java", SWAPPER);
            app.project().build(IncrementalProjectBuilder.INCREMENTAL_BUILD, new NullProgressMonitor());
        }
    }

    @Nested
    class UserLaunchRefusals {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "evaluate", "get_variables", "resume", "suspend", "set_breakpoint", "read_logpoints",
                                 "set_variable", "drop_to_frame", "watchpoint", "class_load" })
        void shouldRefuseAUserLaunchWithTheSettingOff(String tool) throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(true, true));
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");
            ILaunch launch = userLaunch("Debug Looper");
            assertTrue(waitFor(() -> debugger().stops().of(launch).isEmpty() == false), "The user launch did not stop");
            String stop = debugger().stops().of(launch).getFirst().id();
            LaunchRegistry.Entry entry = registry().entry(launch);
            assertNotNull(entry);
            DebugToolsTest.this.settings.set(settings(false, true));

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> callOn(tool, stop, entry.id()));

            // ASSERT
            assertTrue(failure.getMessage().contains("The agent may debug launches I started"), failure.getMessage());
        }
    }

    /// Calls a debug tool on a stop or a launch.
    private ToolResult callOn(String tool, //
                              String stop,
                              String launch) throws ToolFailure {
        return switch (tool) {
            case "evaluate" -> call(new EvaluateTool(environment()), "{\"stop\":\"%s\",\"expression\":\"1\"}".formatted(stop));
            case "get_variables" -> call(new GetVariablesTool(environment()), "{\"stop\":\"%s\"}".formatted(stop));
            case "resume" -> call(new ResumeTool(environment()), "{\"stop\":\"%s\"}".formatted(stop));
            case "suspend" -> call(new SuspendTool(environment()), "{\"launch\":\"%s\"}".formatted(launch));
            case "read_logpoints" -> call(new ReadLogpointsTool(environment()), "{\"launch\":\"%s\"}".formatted(launch));
            case "set_breakpoint" -> call(new SetBreakpointTool(environment()),
                                          "{\"path\":\"%s\",\"line\":%d,\"launches\":[\"%s\"]}".formatted(COUNTER_PATH,
                                                                                                             COUNTER_LOOP_LINE,
                                                                                                             launch));
            case "set_variable" -> call(new SetVariableTool(environment()),
                                        "{\"stop\":\"%s\",\"variable\":\"ticks\",\"value\":\"1\"}".formatted(stop));
            case "drop_to_frame" -> call(new ResumeTool(environment()),
                                         "{\"stop\":\"%s\",\"action\":\"drop_to_frame\",\"frame\":0}".formatted(stop));
            case "watchpoint" -> call(new SetBreakpointTool(environment()),
                                      "{\"field\":\"app.Looper#ticks\",\"launches\":[\"%s\"]}".formatted(launch));
            case "class_load" -> call(new SetBreakpointTool(environment()),
                                      "{\"classLoad\":\"app.Looper\",\"launches\":[\"%s\"]}".formatted(launch));
            default -> throw new IllegalArgumentException(tool);
        };
    }

    @Nested
    class DebugTier {

        @Test
        void shouldOfferNoDebugToolWithoutTheDebugTier() {
            // ARRANGE
            List<TierTool> tools = List.of(new SetBreakpointTool(environment()),
                                           new RemoveBreakpointTool(environment()),
                                           new ListBreakpointsTool(environment()),
                                           new GetStackTool(environment()),
                                           new SuspendTool(environment()),
                                           new GetVariablesTool(environment()),
                                           new ResumeTool(environment()),
                                           new EvaluateTool(environment()),
                                           new ReadLogpointsTool(environment()));

            // ACT
            ToolRegistry registry = new ToolRegistry(tools, () -> EnumSet.complementOf(EnumSet.of(Tier.DEBUG)));

            // ASSERT
            assertEquals(List.of(), registry.tools());
        }

        @Test
        void shouldRefuseDebugTestsWithoutTheTierBeforeLookingForThem() {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(false, false));

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new RunTestsTool(environment()),
                                                          "{\"symbol\":\"no.such.Test\",\"debug\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("debug tier"), failure.getMessage());
        }
    }

    @Nested
    class Attaching {

        @Test
        void shouldDebugAJvmOnLocalhost() throws Exception {
            // ARRANGE
            String name = attachConfiguration("127.0.0.1", startJdwpLooper());
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");

            // ACT
            LaunchRegistry.Entry entry = launch(name, "");

            // ASSERT
            assertTrue(waitFor(() -> entry.suspension() != null), "The attached JVM did not stop");
        }

        @Test
        void shouldRefuseAnotherHost() throws CoreException {
            // ARRANGE
            String name = attachConfiguration("example.org", 8000);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(new LaunchTool(environment()),
                                                          "{\"configuration\":\"%s\",\"mode\":\"debug\"}".formatted(name)));

            // ASSERT
            assertTrue(failure.getMessage().contains("localhost or 127.0.0.1"), failure.getMessage());
        }

        @Test
        void shouldDisconnectOnTerminateAndLeaveTheJvmRunning() throws Exception {
            // ARRANGE
            int port = startJdwpLooper();
            LaunchRegistry.Entry entry = launch(attachConfiguration("localhost", port), "");

            // ACT
            JsonObject result = structured(new TerminateTool(environment()),
                                           "{\"launch\":\"%s\"}".formatted(entry.id()));

            // ASSERT
            assertTrue(result.get("disconnected").getAsBoolean(), result.toString());
            assertTrue(entry.launch().isTerminated(), "The attach launch did not end");
            assertFalse(jdwpLooper().isTerminated(), "The JVM ended with the disconnect");
        }
    }

    @Nested
    class ServerStop {

        @Test
        void shouldResumeAUserLaunchThatAnAgentBreakpointStopped() throws ToolFailure, CoreException, InterruptedException {
            // ARRANGE
            DebugToolsTest.this.settings.set(settings(true, true));
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");
            ILaunch launch = userLaunch("Debug Looper");
            assertTrue(waitFor(() -> debugger().stops().of(launch).isEmpty() == false), "The user launch did not stop");

            // ACT
            debugger().serverStopped(Assertions::fail);

            // ASSERT
            assertTrue(waitFor(() -> debugger().stops().of(launch).isEmpty()), "The user launch stayed stopped");
            assertFalse(launch.isTerminated(), "The user launch was ended");
        }

        @Test
        void shouldRemoveTheAgentBreakpoints() throws ToolFailure {
            // ARRANGE
            setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");

            // ACT
            debugger().serverStopped(Assertions::fail);

            // ASSERT
            assertEquals(Set.of(), debugger().breakpoints().all().keySet());
        }

        @Test
        void shouldKeepABreakpointSetAfterTheLeftoversWereNoted() throws ToolFailure {
            // ARRANGE
            String before = setLine(COUNTER_PATH, COUNTER_LOOP_LINE, "");
            Debugger.Leftovers leftovers = debugger().leftovers();
            String after = setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");

            // ACT
            debugger().cleanUp(leftovers, Assertions::fail);

            // ASSERT
            assertEquals(Set.of(after), debugger().breakpoints().all().keySet(), "Removed: " + before);
        }

        @Test
        void shouldTerminateAStoppedAgentLaunch() throws ToolFailure, InterruptedException {
            // ARRANGE
            setLine(LOOPER_PATH, LOOPER_TICK_LINE, "");
            LaunchRegistry.Entry entry = launch("Debug Looper", "");
            assertTrue(waitFor(() -> debugger().stops().of(entry.launch()).isEmpty() == false),
                       "The agent launch did not stop");

            // ACT
            debugger().serverStopped(Assertions::fail);

            // ASSERT
            assertTrue(entry.launch().isTerminated(), "The stopped agent launch still runs");
        }

        @Test
        void shouldKeepARunningAgentLaunch() throws ToolFailure, InterruptedException {
            // ARRANGE
            LaunchRegistry.Entry entry = launch("Debug Looper", ",\"breakpoints\":[]");

            // ACT
            debugger().serverStopped(Assertions::fail);

            // ASSERT
            Thread.sleep(500);
            assertFalse(entry.launch().isTerminated(), "The running agent launch was ended");
        }

        @Test
        void shouldDisconnectAnAttachedLaunch() throws Exception {
            // ARRANGE
            LaunchRegistry.Entry entry = launch(attachConfiguration("127.0.0.1", startJdwpLooper()), "");

            // ACT
            debugger().serverStopped(Assertions::fail);

            // ASSERT
            assertTrue(entry.launch().isTerminated(), "The attach launch did not end");
            assertFalse(jdwpLooper().isTerminated(), "The JVM ended with the disconnect");
        }
    }

    /// Starts [#LOOPER] in run mode in a JVM that listens for a debugger on a free port of the
    /// loopback address, and waits until it listens.
    ///
    /// @return the port
    private int startJdwpLooper() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }

        ILaunchConfigurationWorkingCopy copy =
            this.manager.getLaunchConfigurationType(JAVA_APPLICATION).newInstance(null, "JDWP Looper " + port);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "debug-app");
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "app.Looper");
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_VM_ARGUMENTS,
                          "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port);
        ILaunchConfiguration configuration = copy.doSave();
        this.configurations.add(configuration);

        ILaunch launch = configuration.launch(ILaunchManager.RUN_MODE, new NullProgressMonitor());
        this.jdwpLooper = launch.getProcesses()[0];
        LaunchRegistry.Entry entry = registry().entry(launch);
        assertNotNull(entry);
        assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("looping")),
                   "The JVM did not start: " + entry.console().read(null, 10).text());

        return port;
    }

    private IProcess jdwpLooper() {
        IProcess process = this.jdwpLooper;
        if (process == null) {
            throw new IllegalStateException("No JVM with JDWP");
        }

        return process;
    }

    /// A Remote Java Application configuration that attaches to the host and port, and may
    /// terminate the JVM.
    ///
    /// @return its name
    private String attachConfiguration(String host, int port) throws CoreException {
        String name = "Attach " + host + " " + port;
        ILaunchConfigurationWorkingCopy copy =
            this.manager.getLaunchConfigurationType(IJavaLaunchConfigurationConstants.ID_REMOTE_JAVA_APPLICATION)
                        .newInstance(null, name);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "debug-app");
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_VM_CONNECTOR,
                          IJavaLaunchConfigurationConstants.ID_SOCKET_ATTACH_VM_CONNECTOR);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_CONNECT_MAP,
                          Map.of("hostname", host, "port", Integer.toString(port)));
        // A plain terminate would end the JVM, so only a disconnect keeps it running
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_ALLOW_TERMINATE, true);
        this.configurations.add(copy.doSave());
        return name;
    }

    private String setLine(String path, int line, String more) throws ToolFailure {
        JsonObject result = structured(new SetBreakpointTool(environment()),
                                       "{\"path\":\"%s\",\"line\":%d%s}".formatted(path, line, more));
        return result.get("id").getAsString();
    }

    private LaunchRegistry.Entry launch(String configuration, String more) throws ToolFailure {
        JsonObject result = structured(new LaunchTool(environment()),
                                       "{\"configuration\":\"%s\",\"mode\":\"debug\"%s}".formatted(configuration, more));
        LaunchRegistry.Entry entry = registry().find(result.get("launch").getAsString());
        assertNotNull(entry);
        return entry;
    }

    /// Starts a debug launch as the user would, without announcing it.
    private ILaunch userLaunch(String name) throws CoreException {
        for (ILaunchConfiguration configuration : this.configurations) {
            if (configuration.getName().equals(name)) {
                return configuration.launch(ILaunchManager.DEBUG_MODE, new NullProgressMonitor());
            }
        }

        throw new IllegalArgumentException("No configuration " + name);
    }

    private void userBreakpoint(String path, String typeName, int line) throws CoreException {
        TestJavaProject app = this.project;
        assertNotNull(app);
        IFile file = app.project().getFile(path.substring(("/" + app.name() + "/").length()));
        this.userBreakpoints.add(JDIDebugModel.createLineBreakpoint(file, typeName, line, -1, -1, 0, true, new HashMap<>()));
    }

    /// Eclipse's suspend on uncaught exceptions, made as JDT makes it: not registered, and stopping
    /// at every subclass of `Throwable`.
    private IJavaExceptionBreakpoint eclipsesUncaughtExceptionBreakpoint() throws CoreException {
        IJavaExceptionBreakpoint breakpoint = JDIDebugModel.createExceptionBreakpoint(ResourcesPlugin.getWorkspace().getRoot(),
                                                                                       "java.lang.Throwable",
                                                                                       false,
                                                                                       true,
                                                                                       false,
                                                                                       false,
                                                                                       new HashMap<>());
        breakpoint.setPersisted(false);
        breakpoint.getMarker().setAttribute("org.eclipse.jdt.debug.core.suspend_on_subclasses", true);
        this.userBreakpoints.add(breakpoint);
        return breakpoint;
    }

    private ILaunchConfiguration configuration(String name, String mainType) throws CoreException {
        ILaunchConfigurationWorkingCopy copy =
            this.manager.getLaunchConfigurationType(JAVA_APPLICATION).newInstance(null, name);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "debug-app");
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, mainType);
        return copy.doSave();
    }

    private static Settings settings(boolean userLaunchesAllowed, boolean debugTier) {
        EnumSet<Tier> tiers = EnumSet.allOf(Tier.class);
        if (debugTier == false) {
            tiers.remove(Tier.DEBUG);
        }

        return new Settings(true,
                            "ws",
                            "127.0.0.1",
                            5189,
                            tiers,
                            List.of("*"),
                            List.of(),
                            List.of(),
                            false,
                            userLaunchesAllowed);
    }

    private Environment environment() {
        Environment current = this.environment;
        if (current == null) {
            throw new IllegalStateException("No environment");
        }

        return current;
    }

    private Debugger debugger() {
        Debugger current = this.debugger;
        if (current == null) {
            throw new IllegalStateException("No debugger");
        }

        return current;
    }

    private LaunchRegistry registry() {
        LaunchRegistry current = this.launches;
        if (current == null) {
            throw new IllegalStateException("No registry");
        }

        return current;
    }

    /// The exit code of the launch's program. 0 shows it ran to its end rather than failing to start.
    private static int exitCode(ILaunch launch) throws DebugException {
        return launch.getProcesses()[0].getExitValue();
    }

    private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }

            Thread.sleep(100);
        }

        return false;
    }

    private static ToolResult call(Tool tool, String arguments) throws ToolFailure {
        RequestMeta meta = new RequestMeta(Protocol.VERSION, new JsonObject(), null, null);
        CallContext context = CallContext.of(meta, //
                                             _ -> {
                                             },
                                             () -> false);

        ToolResult result = tool.call(JsonParser.parseString(arguments).getAsJsonObject(), context);
        OutputSchemas.check(tool.definition(), result);

        return result;
    }

    /// Calls the tool as a client that gave up before the call started.
    private static ToolResult cancelledCall(Tool tool, String arguments) throws ToolFailure {
        RequestMeta meta = new RequestMeta(Protocol.VERSION, new JsonObject(), null, null);
        CallContext context = CallContext.of(meta, //
                                             _ -> {
                                             },
                                             () -> true);

        return tool.call(JsonParser.parseString(arguments).getAsJsonObject(), context);
    }

    private static JsonObject structured(Tool tool, String arguments) throws ToolFailure {
        ToolResult result = call(tool, arguments);

        assertFalse(result.isError(), result.text());

        return assertInstanceOf(JsonObject.class, result.structuredContent());
    }
}
