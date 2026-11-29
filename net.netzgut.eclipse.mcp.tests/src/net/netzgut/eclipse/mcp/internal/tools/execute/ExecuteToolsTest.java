package net.netzgut.eclipse.mcp.internal.tools.execute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.buildship.core.BuildConfiguration;
import org.eclipse.buildship.core.GradleCore;
import org.eclipse.buildship.core.GradleDistribution;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.m2e.core.MavenPlugin;
import org.eclipse.m2e.core.project.ResolverConfiguration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchGroups;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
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
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.ListLaunchesTool;

/// The execute tools against generated Java projects: builds, Java launches and JUnit 6 runs in the test workbench.
@NullMarked
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExecuteToolsTest {

    private static final String JAVA_APPLICATION = "org.eclipse.jdt.launching.localJavaApplication";

    private static final String HELLO = """
        package app;

        public class Hello {

            public static void main(String[] args) {
                System.out.println("hello from app");
            }
        }
        """;

    private static final String SLEEPER = """
        package app;

        public class Sleeper {

            public static void main(String[] args) throws InterruptedException {
                System.out.println("sleeping");
                Thread.sleep(60_000);
            }
        }
        """;

    private static final String BROKEN = """
        package app;

        public class Broken {

            public static void main(String[] args) {
                undefined();
            }
        }
        """;

    private static final String SAMPLE_TEST = """
        package tests;

        import static org.junit.jupiter.api.Assertions.assertEquals;

        import org.junit.jupiter.api.Disabled;
        import org.junit.jupiter.api.Test;

        class SampleTest {

            @Test
            void passes() {
                assertEquals(2, 1 + 1);
            }

            @Test
            void fails() {
                assertEquals("expected", "actual", "values differ");
            }

            @Disabled
            @Test
            void skipped() {
            }
        }
        """;

    private static final String BROKEN_SETUP_TEST = """
        package more;

        import org.junit.jupiter.api.BeforeAll;
        import org.junit.jupiter.api.Test;

        class BrokenSetupTest {

            @BeforeAll
            static void setUp() {
                throw new IllegalStateException("no setup");
            }

            @Test
            void never() {
            }
        }
        """;

    private static final String PARAM_TEST = """
        package more;

        import static org.junit.jupiter.api.Assertions.assertEquals;

        import org.junit.jupiter.api.Nested;
        import org.junit.jupiter.api.Test;
        import org.junit.jupiter.api.TestInfo;
        import org.junit.jupiter.params.ParameterizedTest;
        import org.junit.jupiter.params.provider.ValueSource;

        class ParamTest {

            @ParameterizedTest
            @ValueSource(ints = { 2, 4 })
            void even(int n) {
                assertEquals(0, n % 2);
            }

            @Test
            void check() {
            }

            @Test
            void check(TestInfo info) {
            }

            @Nested
            class Inner {

                @Test
                void inside() {
                }
            }
        }
        """;

    private static final String LIB = """
        package lib;

        public class Lib {

            public static String value() {
                return undefined();
            }
        }
        """;

    private static final String MID = """
        package mid;

        public class Mid {

            public static String value() {
                return lib.Lib.value();
            }
        }
        """;

    private static final String TOP = """
        package top;

        public class Top {

            public static void main(String[] args) {
                System.out.println(mid.Mid.value());
            }
        }
        """;

    private final ILaunchManager             manager        = DebugPlugin.getDefault().getLaunchManager();
    private final AtomicReference<Settings>  settings       = new AtomicReference<>(Settings.defaults("ws"));
    private final List<ILaunchConfiguration> configurations = new ArrayList<>();
    private final List<TestJavaProject>      projects       = new ArrayList<>();
    private @Nullable LaunchRegistry         launches;
    private @Nullable Environment            environment;

    @BeforeAll
    void createProjects() throws CoreException {
        TestJavaProject app = new TestJavaProject("exec-app");
        app.write("app/Hello.java", HELLO);
        app.write("app/Sleeper.java", SLEEPER);
        TestJavaProject broken = new TestJavaProject("exec-broken");
        broken.write("app/Broken.java", BROKEN);
        TestJavaProject tests = new TestJavaProject("exec-tests", true);
        tests.write("tests/SampleTest.java", SAMPLE_TEST);
        tests.write("more/BrokenSetupTest.java", BROKEN_SETUP_TEST);
        tests.write("more/ParamTest.java", PARAM_TEST);
        tests.write("many/ManyTest.java", manyTests());
        TestJavaProject lib = new TestJavaProject("exec-lib");
        lib.write("lib/Lib.java", LIB);
        TestJavaProject mid = new TestJavaProject("exec-mid");
        mid.write("mid/Mid.java", MID);
        mid.requires(lib);
        TestJavaProject top = new TestJavaProject("exec-top");
        top.write("top/Top.java", TOP);
        top.requires(mid);
        this.projects.addAll(List.of(app, broken, tests, lib, mid, top));

        this.configurations.add(configuration("Exec Hello", "exec-app", "app.Hello"));
        this.configurations.add(configuration("Exec Sleeper", "exec-app", "app.Sleeper"));
        this.configurations.add(configuration("Exec Broken", "exec-broken", "app.Broken"));
        this.configurations.add(configuration("Exec Top", "exec-top", "top.Top"));

        LaunchRegistry registry = LaunchRegistry.start(this.manager);
        this.launches = registry;
        this.environment = new Environment(this.settings::get, registry, Debugger.idle(registry), "9.9.9");
    }

    @AfterEach
    void stopLaunches() throws CoreException {
        for (ILaunch launch : this.manager.getLaunches()) {
            if (launch.isTerminated() == false) {
                launch.terminate();
            }
            this.manager.removeLaunch(launch);
        }
        this.settings.set(Settings.defaults("ws"));
    }

    @AfterAll
    void deleteProjects() throws CoreException {
        if (this.launches != null) {
            this.launches.stop();
        }
        for (ILaunchConfiguration configuration : this.configurations) {
            configuration.delete();
        }
        for (TestJavaProject project : this.projects) {
            project.close();
        }
    }

    @Nested
    class Build {

        @Test
        void shouldReturnTheErrorsAfterABuild() throws ToolFailure {
            // ACT
            JsonObject result = structured(new BuildTool(environment()), "{\"path\":\"/exec-broken\"}");

            // ASSERT
            assertEquals(1, result.get("errors").getAsInt());
            JsonObject problem = result.getAsJsonArray("problems").get(0).getAsJsonObject();
            assertEquals("/exec-broken/src/app/Broken.java", problem.get("path").getAsString());
        }

        @Test
        void shouldCleanAndBuildAProject() throws ToolFailure {
            // ACT
            ToolResult result = call(new BuildTool(environment()), "{\"path\":\"/exec-app\",\"clean\":true}");

            // ASSERT
            assertTrue(result.text().startsWith("Cleaned and built exec-app"), result.text());
        }

        @Test
        void shouldListTheProblemsOfEveryBuiltProject() throws ToolFailure {
            // ACT
            JsonObject result = structured(new BuildTool(environment()), "{\"path\":\"/exec-top\"}");

            // ASSERT
            assertTrue(strings(result.getAsJsonArray("projects")).containsAll(List.of("exec-top",
                                                                                      "exec-mid",
                                                                                      "exec-lib")),
                       result.toString());
            JsonObject first = result.getAsJsonArray("problems").get(0).getAsJsonObject();
            assertEquals("exec-lib", first.get("project").getAsString(), result.toString());
        }

        @Test
        void shouldRefuseACursor() {
            assertThrows(ToolFailure.class, () -> call(new BuildTool(environment()), "{\"cursor\":\"offset:1\"}"));
        }

        @Test
        void shouldNameAClosedProject() throws CoreException {
            // ARRANGE
            TestJavaProject closed = new TestJavaProject("exec-closed");
            closed.project().close(new NullProgressMonitor());

            try {
                // ACT
                ToolFailure failure =
                    assertThrows(ToolFailure.class,
                                 () -> call(new BuildTool(environment()), "{\"path\":\"/exec-closed\"}"));

                // ASSERT
                assertTrue(failure.getMessage().contains("exec-closed"), failure.getMessage());
                assertTrue(failure.getMessage().contains("closed"), failure.getMessage());
            }
            finally {
                closed.project().delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE,
                                        new NullProgressMonitor());
            }
        }

        @Test
        void shouldBuildTheWorkspace() throws ToolFailure {
            // ACT
            JsonObject result = structured(new BuildTool(environment()), "{}");

            // ASSERT
            List<String> built = strings(result.getAsJsonArray("projects"));
            assertTrue(built.containsAll(List.of("exec-app", "exec-broken", "exec-tests")), built.toString());
        }
    }

    @Nested
    class Launch {

        @Test
        void shouldStartAnAgentLaunchAndKeepItsOutput() throws ToolFailure, InterruptedException {
            // ACT
            JsonObject result = structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Hello\"}");

            // ASSERT
            LaunchRegistry.Entry entry = registry().find(result.get("launch").getAsString());
            assertNotNull(entry);
            assertEquals(LaunchRegistry.Origin.AGENT, entry.origin());
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("hello from app")));
        }

        @Test
        void shouldRefuseAConfigurationOffTheAllowlist() {
            // ARRANGE
            allow(List.of("Exec Hello"), false);

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new LaunchTool(environment()), "{\"configuration\":\"Exec Sleeper\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("allowlist"), failure.getMessage());
        }

        @Test
        void shouldRefuseAGroupWithAMemberOffTheAllowlist() throws CoreException {
            // ARRANGE
            ILaunchConfiguration group = group("Exec Group A", "Exec Hello");
            allow(List.of("Exec Group A"), false);
            try {
                // ACT
                ToolFailure failure =
                    assertThrows(ToolFailure.class,
                                 () -> call(new LaunchTool(environment()), "{\"configuration\":\"Exec Group A\"}"));

                // ASSERT
                assertTrue(failure.getMessage().contains("Exec Hello"), failure.getMessage());
            }
            finally {
                group.delete();
            }
        }

        @Test
        void shouldRefuseAGroupThatStartsAMemberInDebugModeWithoutTheDebugTier() throws CoreException {
            // ARRANGE
            ILaunchConfiguration group = group("Exec Group D", "Exec Hello", "debug");
            ExecuteToolsTest.this.settings.set(new Settings(true,
                                                            "ws",
                                                            "127.0.0.1",
                                                            5189,
                                                            EnumSet.complementOf(EnumSet.of(Tier.DEBUG)),
                                                            List.of("Exec Group D", "Exec Hello"),
                                                            List.of(),
                                                            List.of(),
                                                            false,
                                                            false));
            try {
                // ACT
                ToolFailure failure =
                    assertThrows(ToolFailure.class,
                                 () -> call(new LaunchTool(environment()), "{\"configuration\":\"Exec Group D\"}"));

                // ASSERT
                assertTrue(failure.getMessage().contains("starts Exec Hello in debug mode"), failure.getMessage());
            }
            finally {
                group.delete();
            }
        }

        @Test
        void shouldMarkTheLaunchesOfAGroupAsTheAgents() throws CoreException, ToolFailure {
            // ARRANGE
            ILaunchConfiguration group = group("Exec Group B", "Exec Sleeper");
            allow(List.of("Exec Group B", "Exec Sleeper"), false);
            try {
                // ACT
                JsonObject result = structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Group B\"}");

                // ASSERT
                List<String> members = strings(result.getAsJsonArray("members"));
                assertEquals(1, members.size());
                LaunchRegistry.Entry member = registry().find(members.getFirst());
                assertNotNull(member);
                assertEquals(LaunchRegistry.Origin.AGENT, member.origin());
            }
            finally {
                group.delete();
            }
        }

        @Test
        void shouldRefuseAProjectWithCompileErrors() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new LaunchTool(environment()), "{\"configuration\":\"Exec Broken\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Broken.java:6"), failure.getMessage());
        }

        @Test
        void shouldRefuseAProjectWhoseIndirectDependencyHasErrors() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new LaunchTool(environment()), "{\"configuration\":\"Exec Top\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("exec-lib"), failure.getMessage());
            assertTrue(failure.getMessage().contains("Lib.java:6"), failure.getMessage());
        }

        @Test
        void shouldKeepTheOutputOfAProcessThatEndsAtOnce() throws ToolFailure, InterruptedException {
            for (int i = 0; i < 10; i++) {
                // ACT
                String id =
                    structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Hello\"}").get("launch")
                                                                                                   .getAsString();

                // ASSERT
                LaunchRegistry.Entry entry = registry().find(id);
                assertNotNull(entry);
                assertTrue(waitFor(() -> entry.launch().isTerminated()), id);
                assertTrue(entry.console().read(null, 10).text().contains("hello from app"),
                           "Run %d lost its output: %s".formatted(i, entry.console().read(null, 10)));
            }
        }

        @Test
        void shouldReportASuspendedDebugLaunch() throws ToolFailure, InterruptedException, DebugException {
            // ARRANGE
            JsonObject started =
                structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Sleeper\",\"mode\":\"debug\"}");
            LaunchRegistry.Entry entry = registry().find(started.get("launch").getAsString());
            assertNotNull(entry);
            // A new VM starts suspended, and JDT ignores a suspend until it resumed the VM. The output shows it did.
            assertTrue(waitFor(() -> entry.console().read(null, 10).text().contains("sleeping")));
            IThread main = mainThread(entry.launch());
            assertNotNull(main);

            // ACT
            main.suspend();
            assertTrue(waitFor(main::isSuspended));
            JsonObject launches = structured(new ListLaunchesTool(environment()), "{}");

            // ASSERT
            JsonObject listed = null;
            for (JsonElement element : launches.getAsJsonArray("launches")) {
                if (element.getAsJsonObject().get("id").getAsString().equals(entry.id())) {
                    listed = element.getAsJsonObject();
                }
            }
            assertNotNull(listed);
            assertTrue(listed.get("suspended").getAsBoolean(), listed.toString());
            assertEquals("main", listed.get("suspendedThread").getAsString());
        }

        private @Nullable IThread mainThread(ILaunch launch) {
            try {
                for (IDebugTarget target : launch.getDebugTargets()) {
                    for (IThread thread : target.getThreads()) {
                        if ("main".equals(thread.getName())) {
                            return thread;
                        }
                    }
                }
            }
            catch (DebugException e) {
                return null;
            }
            return null;
        }

        @Test
        void shouldStopTheAgentsEarlierLaunchOnRestart() throws ToolFailure {
            // ARRANGE
            String first =
                structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Sleeper\"}").get("launch")
                                                                                                 .getAsString();
            LaunchRegistry.Entry entry = registry().find(first);
            assertNotNull(entry);

            // ACT
            JsonObject second =
                structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Sleeper\",\"restart\":true}");

            // ASSERT
            assertEquals(List.of(first), strings(second.getAsJsonArray("stopped")));
            assertTrue(entry.launch().isTerminated());
        }
    }

    @Nested
    class Terminate {

        @Test
        void shouldRefuseAnUnknownLaunch() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new TerminateTool(environment()), "{\"launch\":\"L999999\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Unknown launch L999999"), failure.getMessage());
        }

        @Test
        void shouldSayALaunchHasAlreadyEnded() throws ToolFailure, InterruptedException {
            // ARRANGE
            String id = structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Hello\"}").get("launch")
                                                                                                       .getAsString();
            LaunchRegistry.Entry entry = registry().find(id);
            assertNotNull(entry);
            assertTrue(waitFor(() -> entry.launch().isTerminated()));

            // ACT
            ToolResult result = call(new TerminateTool(environment()), "{\"launch\":\"%s\"}".formatted(id));

            // ASSERT
            assertTrue(result.text().startsWith(id + " has already ended with exit code 0"), result.text());
        }

        @Test
        void shouldStopAnAgentLaunch() throws ToolFailure {
            // ARRANGE
            String id = structured(new LaunchTool(environment()), "{\"configuration\":\"Exec Sleeper\"}").get("launch")
                                                                                                         .getAsString();

            // ACT
            JsonObject result = structured(new TerminateTool(environment()), "{\"launch\":\"%s\"}".formatted(id));

            // ASSERT
            assertTrue(result.get("terminated").getAsBoolean());
        }

        @Test
        void shouldRefuseToStopAUserLaunchByDefault() throws CoreException {
            // ARRANGE
            String id = userLaunch();

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new TerminateTool(environment()), "{\"launch\":\"%s\"}".formatted(id)));

            // ASSERT
            assertTrue(failure.getMessage().contains("started by the user"), failure.getMessage());
        }

        @Test
        void shouldStopAUserLaunchWhenAllowed() throws CoreException, ToolFailure {
            // ARRANGE
            String id = userLaunch();
            allow(List.of("*"), true);

            // ACT
            JsonObject result = structured(new TerminateTool(environment()), "{\"launch\":\"%s\"}".formatted(id));

            // ASSERT
            assertTrue(result.get("terminated").getAsBoolean());
        }

        private String userLaunch() throws CoreException {
            ILaunch launch =
                ExecuteToolsTest.this.configurations.get(1).launch(ILaunchManager.RUN_MODE, new NullProgressMonitor());
            LaunchRegistry.Entry entry = null;
            for (LaunchRegistry.Entry candidate : registry().entries()) {
                if (candidate.launch() == launch) {
                    entry = candidate;
                }
            }
            assertNotNull(entry);
            return entry.id();
        }
    }

    @Nested
    class RunTests {

        @Test
        void shouldReportEachOutcomeOfAClass() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RunTestsTool(environment()), "{\"symbol\":\"tests.SampleTest\"}");

            // ASSERT
            assertEquals(List.of(1, 1, 1),
                         List.of(result.get("passed").getAsInt(),
                                 result.get("failed").getAsInt(),
                                 result.get("skipped").getAsInt()),
                         result.toString());
            JsonObject failed = result.getAsJsonArray("tests").get(0).getAsJsonObject();
            assertEquals("failed", failed.get("outcome").getAsString());
            assertTrue(failed.get("trace").getAsString().contains("values differ"), failed.toString());
        }

        @Test
        void shouldRunOneMethod() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RunTestsTool(environment()), "{\"symbol\":\"tests.SampleTest#passes\"}");

            // ASSERT
            assertEquals(1, result.get("total").getAsInt(), result.toString());
        }

        @Test
        void shouldRunAPackage() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RunTestsTool(environment()), "{\"path\":\"/exec-tests/src/tests\"}");

            // ASSERT
            assertEquals(3, result.get("total").getAsInt(), result.toString());
        }

        @Test
        void shouldReportAFailureOfTheClassItself() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RunTestsTool(environment()), "{\"symbol\":\"more.BrokenSetupTest\"}");

            // ASSERT
            JsonObject first = result.getAsJsonArray("tests").get(0).getAsJsonObject();
            assertEquals("error", first.get("outcome").getAsString(), result.toString());
            assertEquals("(class)", first.get("name").getAsString(), result.toString());
            assertTrue(first.get("trace").getAsString().contains("no setup"), first.toString());
        }

        @Test
        void shouldRunAParameterizedMethod() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new RunTestsTool(environment()), "{\"symbol\":\"more.ParamTest#even(int)\"}");

            // ASSERT
            assertEquals(2, result.get("passed").getAsInt(), result.toString());
        }

        @Test
        void shouldRunOneOverload() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new RunTestsTool(environment()), "{\"symbol\":\"more.ParamTest#check(TestInfo)\"}");

            // ASSERT
            assertEquals(1, result.get("total").getAsInt(), result.toString());
        }

        @Test
        void shouldRunANestedClass() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RunTestsTool(environment()), "{\"symbol\":\"more.ParamTest.Inner\"}");

            // ASSERT
            assertEquals(1, result.get("total").getAsInt(), result.toString());
            assertEquals("inside", result.getAsJsonArray("tests").get(0).getAsJsonObject().get("name").getAsString());
        }

        @Test
        void shouldCountPassedTestsBeyondTheListLimit() throws ToolFailure {
            // ACT
            ToolResult result = call(new RunTestsTool(environment()), "{\"symbol\":\"many.ManyTest\"}");

            // ASSERT
            JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals(105, json.get("total").getAsInt());
            assertEquals(105, json.get("passed").getAsInt());
            assertEquals(RunTestsTool.LISTED_OTHERS, json.getAsJsonArray("tests").size());
            assertTrue(result.text().contains("5 passed or skipped tests are counted above but not listed"),
                       result.text());
        }

        @Test
        void shouldRefuseACursor() {
            assertThrows(ToolFailure.class,
                         () -> call(new RunTestsTool(environment()),
                                    "{\"symbol\":\"tests.SampleTest\",\"cursor\":\"offset:1\"}"));
        }

        @Test
        void shouldRefuseAProjectWithoutJUnit() {
            assertThrows(ToolFailure.class,
                         () -> call(new RunTestsTool(environment()), "{\"path\":\"/exec-app/src/app/Hello.java\"}"));
        }
    }

    @Nested
    class SyncGradle {

        /// In the local wrapper cache of the devcontainer; elsewhere Gradle downloads it once.
        private static final String GRADLE_VERSION = "9.8.1";

        @Test
        void shouldSynchronizeAGradleBuild() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = importGradleBuild("exec-gradle");

            try {
                // ACT
                JsonObject result = structured(new SyncGradleTool(environment()), "{\"path\":\"/exec-gradle\"}");

                // ASSERT
                assertTrue(result.get("ok").getAsBoolean(), result.toString());
            }
            finally {
                project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        @Test
        void shouldReportAFailedSync() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = importGradleBuild("exec-gradle-broken");
            Path buildFile = project.getLocation().toPath().resolve("build.gradle");
            Files.writeString(buildFile, "plugins { id 'java' }\nthis is not a build script\n");

            try {
                // ACT
                ToolResult result = call(new SyncGradleTool(environment()), "{\"path\":\"/exec-gradle-broken\"}");

                // ASSERT
                assertTrue(result.isError(), result.text());
                JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
                assertFalse(json.get("ok").getAsBoolean(), json.toString());
                assertTrue(json.has("message"), json.toString());
            }
            finally {
                project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        /// Writes a one-project Gradle build next to the workspace's projects and imports it with Buildship.
        private IProject importGradleBuild(String name) throws IOException, CoreException {
            Path root = ResourcesPlugin.getWorkspace().getRoot().getLocation().toPath().resolve(name);
            Files.createDirectories(root.resolve("src/main/java/g"));
            Files.writeString(root.resolve("settings.gradle"), "rootProject.name = '%s'\n".formatted(name));
            Files.writeString(root.resolve("build.gradle"), "plugins { id 'java' }\n");
            // The tooling API starts a daemon; it should not outlive the test run by long
            Files.writeString(root.resolve("gradle.properties"), "org.gradle.daemon.idletimeout=60000\n");
            Files.writeString(root.resolve("src/main/java/g/G.java"), "package g;\n\npublic class G {\n}\n");

            // Buildship applies the distribution only when the build overrides the workspace settings
            BuildConfiguration configuration =
                BuildConfiguration.forRootProjectDirectory(root.toFile()).overrideWorkspaceConfiguration(true)
                                  .gradleDistribution(GradleDistribution.forVersion(GRADLE_VERSION)).build();
            IStatus status =
                GradleCore.getWorkspace().createBuild(configuration).synchronize(new NullProgressMonitor()).getStatus();
            assertTrue(status.isOK(), () -> causes(status));
            return ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        }

        @Test
        void shouldRefuseAProjectThatIsNotGradle() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new SyncGradleTool(environment()), "{\"path\":\"/exec-app\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("not a Gradle project"), failure.getMessage());
        }
    }

    @Nested
    class SyncMaven {

        @Test
        void shouldUpdateAParentAndTheModuleInsideIt() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject parent = importMavenProject("exec-maven", null, POM.formatted("exec-maven", "pom", """
                                                                                      <modules><module>child</module></modules>"""));
            IProject child = importMavenProject("exec-maven-child", "exec-maven/child", POM.formatted("exec-maven-child", "pom", ""));

            try {
                // ACT
                JsonObject result = structured(new SyncMavenTool(environment()), "{\"path\":\"/exec-maven/pom.xml\"}");

                // ASSERT
                assertTrue(result.get("ok").getAsBoolean(), result.toString());
                assertEquals(JsonParser.parseString("[\"exec-maven\",\"exec-maven-child\"]"), result.get("projects"));
            }
            finally {
                child.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
                parent.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        @Test
        void shouldReportADependencyThatCannotBeResolved() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = importMavenProject("exec-maven-missing", null, POM.formatted("exec-maven-missing", "pom", ""));
            Files.writeString(project.getLocation().toPath().resolve("pom.xml"),
                              POM.formatted("exec-maven-missing", "pom", """
                                            <dependencies><dependency>
                                              <groupId>net.netzgut.missing</groupId><artifactId>nothing</artifactId><version>1.0</version>
                                            </dependency></dependencies>"""));
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());

            try {
                // ACT
                ToolResult result = call(new SyncMavenTool(environment()), "{\"path\":\"/exec-maven-missing\"}");

                // ASSERT
                assertTrue(result.isError(), result.text());
                JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
                assertFalse(json.get("ok").getAsBoolean(), json.toString());
                String problems = json.getAsJsonArray("problems").toString();
                assertTrue(problems.contains("net.netzgut.missing"), problems);
            }
            finally {
                project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        @Test
        void shouldUpdateEveryModuleAndReportTheBrokenPom() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject parent = importMavenProject("exec-maven-p", null, POM.formatted("exec-maven-p", "pom", """
                                                                                      <modules><module>a</module><module>b</module></modules>"""));
            IProject broken = importMavenProject("exec-maven-a", "exec-maven-p/a", POM.formatted("exec-maven-a", "pom", ""));
            IProject fine = importMavenProject("exec-maven-b", "exec-maven-p/b", POM.formatted("exec-maven-b", "pom", ""));
            Files.writeString(broken.getLocation().toPath().resolve("pom.xml"), "<project><modelVersion>4.0.0");
            broken.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());

            try {
                // ACT
                ToolResult result = call(new SyncMavenTool(environment()), "{\"path\":\"/exec-maven-p\"}");

                // ASSERT
                assertTrue(result.isError(), result.text());
                JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
                assertFalse(json.get("ok").getAsBoolean(), json.toString());
                assertEquals(JsonParser.parseString("[\"exec-maven-p\",\"exec-maven-a\",\"exec-maven-b\"]"),
                             json.get("projects"));
                String problems = json.getAsJsonArray("problems").toString();
                assertTrue(problems.contains("/exec-maven-a/pom.xml") && problems.contains("Non-readable POM"), problems);
            }
            finally {
                fine.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
                broken.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
                parent.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        @Test
        void shouldReadAPomChangedOnDisk() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = importMavenProject("exec-maven-disk", null, POM.formatted("exec-maven-disk", "pom", ""));
            Files.writeString(project.getLocation().toPath().resolve("pom.xml"),
                              POM.formatted("exec-maven-disk", "pom", """
                                            <dependencies><dependency>
                                              <groupId>net.netzgut.missing</groupId><artifactId>nothing</artifactId><version>1.0</version>
                                            </dependency></dependencies>"""));

            try {
                // ACT
                ToolResult result = call(new SyncMavenTool(environment()), "{\"path\":\"/exec-maven-disk\"}");

                // ASSERT
                JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
                assertTrue(String.valueOf(json.get("problems")).contains("net.netzgut.missing"), json.toString());
            }
            finally {
                project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
            }
        }

        @Test
        void shouldRefuseAProjectThatIsNotMaven() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new SyncMavenTool(environment()), "{\"path\":\"/exec-app\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("not a Maven project"), failure.getMessage());
        }

        /// A pom with artifact id, packaging and further elements.
        private static final String POM = """
                                          <project xmlns="http://maven.apache.org/POM/4.0.0">
                                            <modelVersion>4.0.0</modelVersion>
                                            <groupId>net.netzgut.test</groupId>
                                            <artifactId>%s</artifactId>
                                            <version>1.0</version>
                                            <packaging>%s</packaging>
                                            %s
                                          </project>
                                          """;

        /// Outside the workspace location, where a project folder may lie inside another project's folder.
        private @Nullable Path base;

        /// Writes a pom into a new project and turns on the Maven nature, as an import with m2e does.
        ///
        /// @param folder the project folder below a temporary folder, absent for one named like the project
        private IProject importMavenProject(String name, @Nullable String folder, String pom) throws IOException, CoreException {
            Path base = this.base;
            if (base == null) {
                base = Files.createTempDirectory("mcp-maven");
                this.base = base;
            }

            Path root = base.resolve(folder != null ? folder : name);
            Files.createDirectories(root);
            Files.writeString(root.resolve("pom.xml"), pom);

            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
            IProjectDescription description = ResourcesPlugin.getWorkspace().newProjectDescription(name);
            description.setLocation(IPath.fromPath(root));
            project.create(description, new NullProgressMonitor());
            project.open(new NullProgressMonitor());

            MavenPlugin.getProjectConfigurationManager()
                       .enableMavenNature(project, new ResolverConfiguration(), new NullProgressMonitor());
            return project;
        }
    }

    /// A test class with 105 passing tests.
    private static String manyTests() {
        StringBuilder source =
            new StringBuilder("package many;\n\nimport org.junit.jupiter.api.Test;\n\nclass ManyTest {\n");
        for (int i = 0; i < 105; i++) {
            source.append("\n    @Test\n    void test").append(i).append("() {\n    }\n");
        }
        return source.append("}\n").toString();
    }

    private static String causes(IStatus status) {
        StringBuilder text = new StringBuilder(status.toString());
        Throwable cause = status.getException();
        while (cause != null) {
            text.append("\ncaused by ").append(cause);
            cause = cause.getCause();
        }
        return text.toString();
    }

    private void allow(List<String> allowlist, boolean mayStopUserLaunches) {
        this.settings.set(new Settings(true,
                                       "ws",
                                       "127.0.0.1",
                                       5189,
                                       EnumSet.allOf(Tier.class),
                                       allowlist,
                                       List.of(),
                                       List.of(),
                                       mayStopUserLaunches,
                                       false));
    }

    private ILaunchConfiguration configuration(String name, String project, String mainType) throws CoreException {
        ILaunchConfigurationWorkingCopy copy =
            this.manager.getLaunchConfigurationType(JAVA_APPLICATION).newInstance(null, name);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, project);
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, mainType);
        return copy.doSave();
    }

    private ILaunchConfiguration group(String name, String child) throws CoreException {
        return group(name, child, "inherit");
    }

    private ILaunchConfiguration group(String name, String child, String childMode) throws CoreException {
        ILaunchConfigurationWorkingCopy copy =
            this.manager.getLaunchConfigurationType(LaunchGroups.TYPE).newInstance(null, name);
        copy.setAttribute("org.eclipse.debug.core.launchGroup.0.name", child);
        copy.setAttribute("org.eclipse.debug.core.launchGroup.0.enabled", true);
        copy.setAttribute("org.eclipse.debug.core.launchGroup.0.adoptIfRunning", false);
        copy.setAttribute("org.eclipse.debug.core.launchGroup.0.mode", childMode);
        copy.setAttribute("org.eclipse.debug.core.launchGroup.0.action", "NONE");
        return copy.doSave();
    }

    private Environment environment() {
        Environment current = this.environment;
        if (current == null) {
            throw new IllegalStateException("No environment");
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

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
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

    private static JsonObject structured(Tool tool, String arguments) throws ToolFailure {
        ToolResult result = call(tool, arguments);

        assertFalse(result.isError(), result.text());

        return assertInstanceOf(JsonObject.class, result.structuredContent());
    }

    private static List<String> strings(JsonArray array) {
        List<String> values = new ArrayList<>();
        for (JsonElement element : array) {
            values.add(element.getAsString());
        }

        return values;
    }
}
