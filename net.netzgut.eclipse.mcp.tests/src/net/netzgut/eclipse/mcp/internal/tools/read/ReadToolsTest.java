package net.netzgut.eclipse.mcp.internal.tools.read;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.eclipse.jdt.core.IClasspathContainer;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jface.text.TextSelection;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.OutputSchemas;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;

/// The read tools against the test workbench: real projects, markers, editors, launch configurations and processes.
@NullMarked
class ReadToolsTest {

    private static final String JAVA_APPLICATION = "org.eclipse.jdt.launching.localJavaApplication";

    private final ILaunchManager             launchManager = DebugPlugin.getDefault().getLaunchManager();
    private final LaunchRegistry             launches      = LaunchRegistry.start(this.launchManager);
    private final AtomicReference<Settings>  settings      = new AtomicReference<>(Settings.defaults("ws"));
    private final Environment                environment   =
        new Environment(this.settings::get, this.launches, Debugger.idle(this.launches), "9.9.9");
    private final List<IProject>             projects      = new ArrayList<>();
    private final List<ILaunchConfiguration> configs       = new ArrayList<>();

    @AfterEach
    void cleanUp() throws CoreException {
        this.launches.stop();
        for (ILaunch launch : this.launchManager.getLaunches()) {
            this.launchManager.removeLaunch(launch);
        }

        for (ILaunchConfiguration config : this.configs) {
            config.delete();
        }

        for (IProject project : this.projects) {
            project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
        }
    }

    @Nested
    class ServerInfo {

        @Test
        void shouldReportVersionAndTiers() throws ToolFailure {
            // ARRANGE
            ReadToolsTest.this.settings.set(new Settings(true,
                                                         "ws",
                                                         "127.0.0.1",
                                                         5189,
                                                         EnumSet.of(Tier.READ, Tier.BUILD),
                                                         List.of("*"),
                                                         List.of(),
                                                         List.of(),
                                                         false,
                                                         false));

            // ACT
            JsonObject info = structured(new GetServerInfoTool(ReadToolsTest.this.environment), "{}");

            // ASSERT
            assertEquals("9.9.9", info.get("version").getAsString());
            assertEquals(JsonParser.parseString("[\"read\",\"build\"]"), info.get("tiers"));
            assertEquals(Protocol.VERSION, info.get("protocolVersion").getAsString());
        }
    }

    @Nested
    class Projects {

        @Test
        void shouldListAProjectWithItsWorkspacePath() throws CoreException, ToolFailure {
            // ARRANGE
            project("list-a");

            // ACT
            JsonObject result = structured(new ListProjectsTool(ReadToolsTest.this.environment), "{}");

            // ASSERT
            JsonObject entry = find(result.getAsJsonArray("projects"), "name", "list-a");
            assertEquals("/list-a", entry.get("path").getAsString());
            assertTrue(entry.get("open").getAsBoolean());
        }

        @Test
        void shouldRefreshAFileWrittenOnDisk() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = project("refresh-a");
            writeOnDisk(project, "R.txt", "r");

            // ACT
            call(new RefreshTool(ReadToolsTest.this.environment), "{\"paths\":[\"/refresh-a/R.txt\"]}");

            // ASSERT
            assertTrue(project.getFile("R.txt").exists());
        }
    }

    @Nested
    class Classpath {

        @Test
        void shouldListTheSourceFolderTheJreAndTheOutput() throws CoreException, ToolFailure {
            try (TestJavaProject _ = new TestJavaProject("cp-plain")) {
                // ACT
                JsonObject result = structured(classpathTool(), "{\"path\": \"/cp-plain\"}");

                // ASSERT
                assertEquals("cp-plain", result.get("project").getAsString());
                assertEquals("/cp-plain/bin", result.get("output").getAsString());
                assertEquals(String.valueOf(Runtime.version().feature()), result.get("javaVersion").getAsString());
                JsonArray entries = result.getAsJsonArray("entries");
                assertEquals("/cp-plain/src", find(entries, "kind", "source").get("path").getAsString());
                assertFalse(find(entries, "kind", "jre").has("missing"));
            }
        }

        @Test
        void shouldResolveAContainerIntoItsJars() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("cp-junit", true)) {
                // ARRANGE
                IClasspathContainer junit = JavaCore.getClasspathContainer(JUnitCore.JUNIT6_CONTAINER_PATH,
                                                                           project.javaProject());
                assertNotNull(junit);

                // ACT
                JsonObject result = structured(classpathTool(), "{\"path\": \"/cp-junit/src\"}");

                // ASSERT
                List<JsonObject> libraries = new ArrayList<>();
                for (JsonElement entry : result.getAsJsonArray("entries")) {
                    if (entry.getAsJsonObject().get("kind").getAsString().equals("library")) {
                        libraries.add(entry.getAsJsonObject());
                    }
                }

                assertEquals(junit.getClasspathEntries().length, libraries.size());
                for (JsonObject library : libraries) {
                    assertEquals(junit.getDescription(), library.get("container").getAsString());
                    assertFalse(library.has("missing"), library.toString());
                }
            }
        }

        @Test
        void shouldKeepTheEntriesThatMatchTheFilter() throws CoreException, ToolFailure {
            try (TestJavaProject _ = new TestJavaProject("cp-filter")) {
                // ACT
                JsonObject result = structured(classpathTool(), "{\"path\": \"/cp-filter\", \"filter\": \"sr?\"}");

                // ASSERT
                JsonArray entries = result.getAsJsonArray("entries");
                assertEquals(1, entries.size());
                assertEquals("source", entries.get(0).getAsJsonObject().get("kind").getAsString());
            }
        }

        @Test
        void shouldListARequiredProject() throws CoreException, ToolFailure {
            try (TestJavaProject base = new TestJavaProject("cp-base");
                 TestJavaProject app = new TestJavaProject("cp-app")) {
                // ARRANGE
                app.requires(base);

                // ACT
                JsonObject result = structured(classpathTool(), "{\"path\": \"/cp-app\"}");

                // ASSERT
                JsonObject required = find(result.getAsJsonArray("entries"), "kind", "project");
                assertEquals("cp-base", required.get("name").getAsString());
                assertEquals("/cp-base", required.get("path").getAsString());
            }
        }

        @Test
        void shouldMarkALibraryThatIsNotOnDisk() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("cp-missing")) {
                // ARRANGE
                List<IClasspathEntry> classpath = new ArrayList<>(List.of(project.javaProject().getRawClasspath()));
                classpath.add(JavaCore.newLibraryEntry(IPath.fromOSString("/nowhere/gone-1.0.jar"), null, null));
                project.javaProject()
                       .setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());

                // ACT
                ToolResult result = call(classpathTool(), "{\"path\": \"/cp-missing\"}");

                // ASSERT
                JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
                JsonObject library = find(structured.getAsJsonArray("entries"), "name", "gone-1.0.jar");
                assertTrue(library.get("missing").getAsBoolean());
                assertTrue(result.text().contains("1 missing"), result.text());
            }
        }

        @Test
        void shouldMarkAHostPathAndLeaveOutSourcesThatAreTheLibraryItself() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("cp-host")) {
                // ARRANGE
                IPath jar = IPath.fromOSString("/nowhere/bundle-1.0.jar");
                List<IClasspathEntry> classpath = new ArrayList<>(List.of(project.javaProject().getRawClasspath()));
                classpath.add(JavaCore.newLibraryEntry(jar, jar, null));
                project.javaProject()
                       .setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());

                // ACT
                JsonObject result = structured(classpathTool(), "{\"path\": \"/cp-host\"}");

                // ASSERT
                JsonObject library = find(result.getAsJsonArray("entries"), "name", "bundle-1.0.jar");
                assertFalse(library.get("clientPath").getAsBoolean());
                assertFalse(library.has("sources"), library.toString());
            }
        }

        @Test
        void shouldRefuseAProjectWithoutJava() throws CoreException {
            // ARRANGE
            project("cp-no-java");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(classpathTool(), "{\"path\": \"/cp-no-java\"}"));

            // ASSERT
            assertEquals("cp-no-java is not a Java project.", failure.getMessage());
        }

        private GetClasspathTool classpathTool() {
            return new GetClasspathTool(ReadToolsTest.this.environment);
        }
    }

    @Nested
    class Problems {

        @Test
        void shouldListAMarkerWithLineSeverityAndId() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IFile file = fileWithMarkers("problems-a");

            // ACT
            ToolResult result = call(new GetProblemsTool(ReadToolsTest.this.environment), "{\"path\":\"/problems-a\"}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            JsonArray problems = structured.getAsJsonArray("problems");
            assertEquals(2, problems.size());
            JsonObject first = problems.get(0).getAsJsonObject();
            assertEquals("error", first.get("severity").getAsString());
            assertEquals(3, first.get("line").getAsInt());
            assertEquals("/problems-a/P.txt", first.get("path").getAsString());
            assertEquals("problems-a", first.get("project").getAsString());
            assertEquals("P.txt", first.get("projectPath").getAsString());
            assertTrue(result.text().startsWith("1 error, 1 warning in 1 file."), result.text());
            assertTrue(file.exists());
        }

        @Test
        void shouldFilterBySeverity() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            fileWithMarkers("problems-b");

            // ACT
            JsonObject result = structured(new GetProblemsTool(ReadToolsTest.this.environment),
                                           "{\"path\":\"/problems-b\",\"severity\":\"error\"}");

            // ASSERT
            assertEquals(1, result.get("total").getAsInt());
        }

        @Test
        void shouldFailForAnUnknownPath() {
            // ACT & ASSERT
            assertThrows(ToolFailure.class,
                         () -> call(new GetProblemsTool(ReadToolsTest.this.environment),
                                    "{\"path\":\"/no-such-project/x\"}"));
        }

        @Test
        void shouldServeProblemsAsAResource() throws CoreException, IOException {
            // ARRANGE
            fileWithMarkers("problems-c");
            ResourceCatalog resources = resources();

            // ACT
            ResourceCatalog.Contents contents = resources.read("eclipse://problems/problems-c");

            // ASSERT
            assertNotNull(contents);
            JsonObject json = JsonParser.parseString(contents.text()).getAsJsonObject();
            assertEquals(2, json.get("total").getAsInt());
            assertNull(resources.read("eclipse://problems/no-such-project"));
        }

        @Test
        void shouldDecodeTheProjectNameOfTheResource() throws CoreException, IOException {
            // ARRANGE
            fileWithMarkers("problems d \u00e4");

            // ACT
            ResourceCatalog.Contents contents = resources().read("eclipse://problems/problems%20d%20%C3%A4");

            // ASSERT
            assertNotNull(contents);
            assertEquals(2, JsonParser.parseString(contents.text()).getAsJsonObject().get("total").getAsInt());
        }

        @Test
        void shouldRefuseAnEncodedSlashInTheResource() {
            assertNull(resources().read("eclipse://problems/a%2Fb"));
        }

        @Test
        void shouldListOnlyTheProblemsAddedSinceABaseline() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IFile file = fileWithMarkers("problems-e");
            GetProblemsTool tool = new GetProblemsTool(ReadToolsTest.this.environment);
            String baseline = structured(tool, "{\"path\":\"/problems-e\",\"baseline\":true}").get("baseline")
                                                                                               .getAsString();
            marker(file, IMarker.SEVERITY_ERROR, 2, "New thing");

            // ACT
            ToolResult result = call(tool, "{\"since\":\"" + baseline + "\"}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals(1, structured.get("total").getAsInt());
            assertEquals("New thing",
                         structured.getAsJsonArray("problems").get(0).getAsJsonObject().get("message").getAsString());
            assertEquals(0, structured.get("fixed").getAsInt());
            assertTrue(result.text().startsWith("1 new, 0 fixed since baseline " + baseline), result.text());
        }

        @Test
        void shouldKeepAProblemOnAMovedLineOld() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IFile file = fileWithMarkers("problems-f");
            GetProblemsTool tool = new GetProblemsTool(ReadToolsTest.this.environment);
            String baseline = structured(tool, "{\"path\":\"/problems-f\",\"baseline\":true}").get("baseline")
                                                                                               .getAsString();
            writeOnDisk(file.getProject(), "P.txt", "zero\none\ntwo\nthree\n");
            file.refreshLocal(IResource.DEPTH_ZERO, new NullProgressMonitor());
            file.deleteMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO);
            marker(file, IMarker.SEVERITY_WARNING, 2, "Unused thing");
            marker(file, IMarker.SEVERITY_ERROR, 4, "Broken thing");

            // ACT
            JsonObject result = structured(tool, "{\"since\":\"" + baseline + "\"}");

            // ASSERT
            assertEquals(0, result.get("total").getAsInt());
            assertEquals(0, result.get("fixed").getAsInt());
        }

        @Test
        void shouldCountAFixedProblem() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IFile file = fileWithMarkers("problems-g");
            GetProblemsTool tool = new GetProblemsTool(ReadToolsTest.this.environment);
            String baseline = structured(tool, "{\"path\":\"/problems-g\",\"baseline\":true}").get("baseline")
                                                                                               .getAsString();
            for (IMarker marker : file.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO)) {
                if (marker.getAttribute(IMarker.SEVERITY, 0) == IMarker.SEVERITY_ERROR) {
                    marker.delete();
                }
            }

            // ACT
            JsonObject result = structured(tool, "{\"since\":\"" + baseline + "\"}");

            // ASSERT
            assertEquals(0, result.get("total").getAsInt());
            assertEquals(1, result.get("fixed").getAsInt());
        }

        @Test
        void shouldRefuseABaselineOfAnotherPath() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            fileWithMarkers("problems-h");
            project("problems-i");
            GetProblemsTool tool = new GetProblemsTool(ReadToolsTest.this.environment);
            String baseline = structured(tool, "{\"path\":\"/problems-h\",\"baseline\":true}").get("baseline")
                                                                                               .getAsString();

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool,
                                                          "{\"path\":\"/problems-i\",\"since\":\"" + baseline + "\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("/problems-h"), failure.getMessage());
        }

        @Test
        void shouldRefuseAnUnknownBaseline() {
            // ARRANGE
            GetProblemsTool tool = new GetProblemsTool(ReadToolsTest.this.environment);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> call(tool, "{\"since\":\"nothing1\"}"));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("Unknown baseline nothing1."), failure.getMessage());
        }

        private IFile fileWithMarkers(String projectName) throws CoreException, IOException {
            IProject project = project(projectName);
            writeOnDisk(project, "P.txt", "one\ntwo\nthree\n");
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            IFile file = project.getFile("P.txt");
            marker(file, IMarker.SEVERITY_WARNING, 1, "Unused thing");
            marker(file, IMarker.SEVERITY_ERROR, 3, "Broken thing");
            return file;
        }

        private void marker(IFile file, int severity, int line, String message) throws CoreException {
            IMarker marker = file.createMarker(IMarker.PROBLEM);
            marker.setAttributes(Map.of(IMarker.SEVERITY,
                                        severity,
                                        IMarker.LINE_NUMBER,
                                        line,
                                        IMarker.MESSAGE,
                                        message));
        }
    }

    @Nested
    class Editor {

        @Test
        void shouldReportTheActiveEditorAndSelection() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = project("editor-a");
            writeOnDisk(project, "E.txt", "first line\nsecond line\n");
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            IFile file = project.getFile("E.txt");
            IEditorPart editor = onUi(() -> openWithSelection(file, 11, 6));

            try {
                // ACT
                JsonObject result = structured(new GetEditorContextTool(ReadToolsTest.this.environment), "{}");

                // ASSERT
                JsonObject active = result.getAsJsonObject("active");
                assertEquals("/editor-a/E.txt", active.get("path").getAsString());
                assertEquals(2, active.get("caretLine").getAsInt());
                assertEquals("second", active.getAsJsonObject("selection").get("text").getAsString());
            }
            finally {
                onUi(() -> editor.getSite().getPage().closeEditor(editor, false));
            }
        }

        @Test
        void shouldServeTheActiveEditorAndSelectionAsResources() throws CoreException, IOException {
            // ARRANGE
            IProject project = project("editor-b");
            writeOnDisk(project, "E.txt", "first line\nsecond line\n");
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            IEditorPart editor = onUi(() -> openWithSelection(project.getFile("E.txt"), 11, 6));

            try {
                // ACT
                ResourceCatalog.Contents active = resources().read("eclipse://editor/active");
                ResourceCatalog.Contents selection = resources().read("eclipse://editor/selection");

                // ASSERT
                assertNotNull(active);
                assertNotNull(selection);
                JsonObject activeJson = JsonParser.parseString(active.text()).getAsJsonObject();
                assertEquals("/editor-b/E.txt", activeJson.getAsJsonObject("active").get("path").getAsString());
                assertEquals("second",
                             JsonParser.parseString(selection.text()).getAsJsonObject().get("text").getAsString());
            }
            finally {
                onUi(() -> editor.getSite().getPage().closeEditor(editor, false));
            }
        }

        private IEditorPart openWithSelection(IFile file, int offset, int length) {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            try {
                IEditorPart editor = IDE.openEditor(page, file);
                ITextEditor textEditor = assertInstanceOf(ITextEditor.class, editor);
                textEditor.getSelectionProvider().setSelection(new TextSelection(offset, length));
                return editor;
            }
            catch (PartInitException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Nested
    class Launches {

        @Test
        void shouldListAConfigurationWithoutItsEnvironmentOrArguments() throws CoreException, ToolFailure {
            // ARRANGE
            config("Secret App", Map.of("API_TOKEN", "environment-s3cr3t"));

            // ACT
            ToolResult result = call(new ListLaunchConfigsTool(ReadToolsTest.this.environment), "{}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            JsonObject entry = find(structured.getAsJsonArray("configurations"), "name", "Secret App");
            assertEquals("demo", entry.get("project").getAsString());
            assertEquals("com.example.Main", entry.get("mainClass").getAsString());
            assertTrue(entry.get("allowed").getAsBoolean());
            for (String secret : List.of("environment-s3cr3t", "program-s3cr3t", "vm-s3cr3t")) {
                assertFalse(result.text().contains(secret), secret);
                assertFalse(structured.toString().contains(secret), secret);
            }
        }

        @Test
        void shouldMarkAConfigurationOutsideTheAllowlist() throws CoreException, ToolFailure {
            // ARRANGE
            config("Production Deploy", Map.of());
            ReadToolsTest.this.settings.set(new Settings(true,
                                                         "ws",
                                                         "127.0.0.1",
                                                         5189,
                                                         EnumSet.allOf(Tier.class),
                                                         List.of("Test*"),
                                                         List.of(),
                                                         List.of(),
                                                         false,
                                                         false));

            // ACT
            JsonObject result = structured(new ListLaunchConfigsTool(ReadToolsTest.this.environment), "{}");

            // ASSERT
            JsonObject entry = find(result.getAsJsonArray("configurations"), "name", "Production Deploy");
            assertFalse(entry.get("allowed").getAsBoolean());
        }

        @Test
        void shouldListALaunchAndReadItsConsole() throws IOException, InterruptedException, ToolFailure {
            // ARRANGE
            String id = startProcess("echo out1; echo err1 1>&2; echo out2");

            // ACT
            JsonObject launches = structured(new ListLaunchesTool(ReadToolsTest.this.environment), "{}");
            JsonObject console =
                structured(new ReadConsoleTool(ReadToolsTest.this.environment), "{\"launch\":\"" + id + "\"}");

            // ASSERT
            JsonObject entry = find(launches.getAsJsonArray("launches"), "id", id);
            assertEquals("user", entry.get("origin").getAsString());
            assertTrue(entry.get("terminated").getAsBoolean());
            assertEquals(0, entry.get("exitCode").getAsInt());
            String text = console.get("text").getAsString();
            assertTrue(text.contains("out1") && text.contains("err1") && text.contains("out2"), text);
        }

        @Test
        void shouldContinueFromAnOffset() throws IOException, InterruptedException, ToolFailure {
            // ARRANGE
            String id = startProcess("echo one; echo two; echo three");
            ReadConsoleTool tool = new ReadConsoleTool(ReadToolsTest.this.environment);
            JsonObject first = structured(tool, "{\"launch\":\"" + id + "\",\"offset\":0,\"maxLines\":1}");

            // ACT
            JsonObject second = structured(tool,
                                           "{\"launch\":\""
                                                 + id
                                                 + "\",\"offset\":"
                                                 + first.get("nextOffset").getAsLong()
                                                 + ",\"maxLines\":1}");

            // ASSERT
            assertEquals("one\n", first.get("text").getAsString());
            assertEquals("two\n", second.get("text").getAsString());
            assertTrue(second.get("more").getAsBoolean());
        }

        @Test
        void shouldFailForAnUnknownLaunch() {
            // ACT & ASSERT
            assertThrows(ToolFailure.class,
                         () -> call(new ReadConsoleTool(ReadToolsTest.this.environment), "{\"launch\":\"L999999\"}"));
        }

        private void config(String name, Map<String, String> environmentVariables) throws CoreException {
            ILaunchConfigurationType type =
                ReadToolsTest.this.launchManager.getLaunchConfigurationType(JAVA_APPLICATION);
            ILaunchConfigurationWorkingCopy copy = type.newInstance(null, name);
            copy.setAttribute("org.eclipse.jdt.launching.PROJECT_ATTR", "demo");
            copy.setAttribute("org.eclipse.jdt.launching.MAIN_TYPE", "com.example.Main");
            copy.setAttribute("org.eclipse.jdt.launching.PROGRAM_ARGUMENTS", "--token program-s3cr3t");
            copy.setAttribute("org.eclipse.jdt.launching.VM_ARGUMENTS", "-Dtoken=vm-s3cr3t");
            copy.setAttribute(ILaunchManager.ATTR_ENVIRONMENT_VARIABLES, environmentVariables);
            ReadToolsTest.this.configs.add(copy.doSave());
        }

        /// Starts `sh -c script` as a launch the user started and waits until its output is in.
        private String startProcess(String script) throws IOException, InterruptedException {
            Process process = new ProcessBuilder("sh", "-c", script).start();
            ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
            ReadToolsTest.this.launchManager.addLaunch(launch);
            DebugPlugin.newProcess(launch, process, "test process");
            process.waitFor();

            LaunchRegistry.Entry entry = null;
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (System.nanoTime() < deadline) {
                for (LaunchRegistry.Entry candidate : ReadToolsTest.this.launches.entries()) {
                    if (candidate.launch() == launch) {
                        entry = candidate;
                    }
                }
                if (entry != null
                    && launch.isTerminated()
                    && entry.console().read(null, 100).text().lines().count() == script.split(";").length) {
                    return entry.id();
                }
                Thread.sleep(20);
            }
            throw new IllegalStateException("The process output never arrived");
        }
    }

    private ResourceCatalog resources() {
        return new EclipseResources(new GetEditorContextTool(this.environment), new GetProblemsTool(this.environment));
    }

    private IProject project(String name) throws CoreException {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (project.exists() == false) {
            project.create(new NullProgressMonitor());
        }
        project.open(new NullProgressMonitor());
        this.projects.add(project);
        return project;
    }

    @Nested
    class ProjectSettings {

        @Test
        void shouldReportTheComplianceSetByTheProject() throws CoreException, ToolFailure {
            try (TestJavaProject _ = new TestJavaProject("ps-plain")) {
                // ACT
                JsonObject result = structured(settingsTool(), "{\"path\": \"/ps-plain\"}");

                // ASSERT
                JsonObject compliance = result.getAsJsonObject("compiler").getAsJsonObject("compliance");
                assertEquals(String.valueOf(Runtime.version().feature()), compliance.get("value").getAsString());
                assertEquals("project", compliance.get("origin").getAsString());
                JsonObject nullAnalysis = result.getAsJsonObject("nullAnalysis").getAsJsonObject("enabled");
                assertEquals("workspace", nullAnalysis.get("origin").getAsString());
                assertTrue(result.getAsJsonObject("jre").has("version"), result.toString());
            }
        }

        @Test
        void shouldReportNullAnalysisWithItsAnnotations() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("ps-null")) {
                // ARRANGE
                IJavaProject javaProject = project.javaProject();
                Map<String, String> options = javaProject.getOptions(false);
                options.put(JavaCore.COMPILER_ANNOTATION_NULL_ANALYSIS, JavaCore.ENABLED);
                options.put(JavaCore.COMPILER_NULLABLE_ANNOTATION_NAME, "org.jspecify.annotations.Nullable");
                javaProject.setOptions(options);

                // ACT
                ToolResult result = call(settingsTool(), "{\"path\": \"/ps-null\"}");

                // ASSERT
                JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
                JsonObject nullable = structured.getAsJsonObject("nullAnalysis").getAsJsonObject("nullable");
                assertEquals("org.jspecify.annotations.Nullable", nullable.get("value").getAsString());
                assertEquals("project", nullable.get("origin").getAsString());
                assertTrue(result.text().contains("@Nullable: org.jspecify.annotations.Nullable (project)"),
                           result.text());
            }
        }

        @Test
        void shouldCountAFileWithItsOwnEncoding() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("ps-encoding")) {
                // ARRANGE
                project.write("Latin.java", "class Latin {}\n");
                project.project().getFile("src/Latin.java").setCharset("ISO-8859-1", new NullProgressMonitor());

                // ACT
                JsonObject result = structured(settingsTool(), "{\"path\": \"/ps-encoding\"}");

                // ASSERT
                assertEquals(1, result.getAsJsonObject("encoding").get("filesWithOwnEncoding").getAsInt());
            }
        }

        @Test
        void shouldListAProblemRaisedToError() throws CoreException, ToolFailure {
            try (TestJavaProject project = new TestJavaProject("ps-raised")) {
                // ARRANGE
                IJavaProject javaProject = project.javaProject();
                Map<String, String> options = javaProject.getOptions(false);
                options.put(JavaCore.COMPILER_PB_UNUSED_IMPORT, JavaCore.ERROR);
                javaProject.setOptions(options);

                // ACT
                JsonObject result = structured(settingsTool(), "{\"path\": \"/ps-raised\"}");

                // ASSERT
                assertEquals(JsonParser.parseString("[{\"value\": \"unusedImport\", \"origin\": \"project\"}]"),
                             result.get("raisedToError"));
            }
        }

        @Test
        void shouldRefuseAProjectWithoutJava() throws CoreException {
            // ARRANGE
            project("ps-no-java");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(settingsTool(), "{\"path\": \"/ps-no-java\"}"));

            // ASSERT
            assertEquals("ps-no-java is not a Java project.", failure.getMessage());
        }

        private GetProjectSettingsTool settingsTool() {
            return new GetProjectSettingsTool(ReadToolsTest.this.environment);
        }
    }

    @Nested
    class ErrorLog {

        private static final String LOG = """
            !SESSION 2026-11-30 09:00:00.000 -----------------------------------------------
            eclipse.buildId=4.41.0
            Command-line arguments:  -os linux -data /home/someone/ws

            !ENTRY org.a 4 0 2026-11-30 10:00:00.000
            !MESSAGE first error
            !STACK 0
            java.lang.IllegalStateException: boom
            \tat a.A.one(A.java:1)
            \tat a.A.two(A.java:2)
            \tat a.A.three(A.java:3)

            !ENTRY org.b 2 0 2026-11-30 10:01:00.000
            !MESSAGE a warning with password=hunter2

            !ENTRY org.a 1 0 2026-11-30 10:02:00.000
            !MESSAGE info only

            """;

        private final Path directory;

        ErrorLog(@TempDir Path directory) {
            this.directory = directory;
        }

        @Test
        void shouldRefuseWhileTheSettingIsOff() throws IOException {
            // ARRANGE
            Path log = log(LOG);

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> call(tool(log), "{}"));

            // ASSERT
            assertEquals("Reading the error log needs \"The agent may read the error log\" in Preferences > MCP Server.",
                         failure.getMessage());
        }

        @Test
        void shouldListWarningsAndErrorsNewestFirst() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);

            // ACT
            ToolResult result = call(tool(log), "{}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            JsonArray entries = structured.getAsJsonArray("entries");
            assertEquals(2, entries.size());
            assertEquals("org.b", entries.get(0).getAsJsonObject().get("plugin").getAsString());
            assertEquals("error", entries.get(1).getAsJsonObject().get("severity").getAsString());
            assertFalse(result.text().contains("eclipse.buildId"), result.text());
        }

        @Test
        void shouldMaskAPassword() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);

            // ACT
            ToolResult result = call(tool(log), "{\"plugin\":\"org.b\"}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            JsonObject entry = structured.getAsJsonArray("entries").get(0).getAsJsonObject();
            assertEquals("a warning with password=[masked]", entry.get("message").getAsString());
            assertEquals(1, structured.get("masked").getAsInt());
            assertFalse(result.text().contains("hunter2"), result.text());
        }

        @Test
        void shouldFilterByPluginAndSeverity() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);

            // ACT
            JsonObject result = structured(tool(log), "{\"plugin\":\"org.a\",\"severity\":\"info\"}");

            // ASSERT
            JsonArray entries = result.getAsJsonArray("entries");
            assertEquals(2, entries.size());
            assertEquals("info only", entries.get(0).getAsJsonObject().get("message").getAsString());
            assertEquals("first error", entries.get(1).getAsJsonObject().get("message").getAsString());
        }

        @Test
        void shouldReturnOnlyTheEntriesAfterAMark() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);
            ReadErrorLogTool tool = tool(log);
            String mark = structured(tool, "{\"limit\":0}").get("mark").getAsString();
            Files.writeString(log,
                              "!ENTRY org.c 4 0 2026-11-30 10:03:00.000\n!MESSAGE later\n\n",
                              StandardCharsets.UTF_8,
                              StandardOpenOption.APPEND);

            // ACT
            JsonObject result = structured(tool, "{\"mark\":\"" + mark + "\"}");

            // ASSERT
            JsonArray entries = result.getAsJsonArray("entries");
            assertEquals(1, entries.size());
            assertEquals("later", entries.get(0).getAsJsonObject().get("message").getAsString());
        }

        @Test
        void shouldReturnOnlyTheMarkForLimitZero() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);

            // ACT
            JsonObject result = structured(tool(log), "{\"limit\":0}");

            // ASSERT
            assertEquals(0, result.getAsJsonArray("entries").size());
            assertFalse(result.get("mark").getAsString().isEmpty());
        }

        @Test
        void shouldCutAStackTrace() throws IOException, ToolFailure {
            // ARRANGE
            allowLog();
            Path log = log(LOG);

            // ACT
            JsonObject result = structured(tool(log), "{\"severity\":\"error\",\"stackFrames\":1}");

            // ASSERT
            JsonArray stack = result.getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonArray("stack");
            assertEquals(JsonParser.parseString("""
                                                ["java.lang.IllegalStateException: boom", "\\tat a.A.one(A.java:1)",
                                                 "\\t... 2 more frames"]
                                                """),
                         stack);
        }

        private ReadErrorLogTool tool(Path log) {
            return new ReadErrorLogTool(ReadToolsTest.this.environment, () -> log, () -> "server-token-0123456789");
        }

        private Path log(String content) throws IOException {
            Path log = this.directory.resolve(".log");
            Files.writeString(log, content, StandardCharsets.UTF_8);
            return log;
        }

        private void allowLog() {
            Settings defaults = Settings.defaults("ws");
            ReadToolsTest.this.settings.set(new Settings(defaults.enabled(),
                                                         defaults.label(),
                                                         defaults.bindAddress(),
                                                         defaults.port(),
                                                         defaults.tiers(),
                                                         defaults.launchAllowlist(),
                                                         defaults.allowedOrigins(),
                                                         defaults.pathMappings(),
                                                         false,
                                                         false,
                                                         false,
                                                         true));
        }
    }

    private static void writeOnDisk(IProject project, String relativePath, String content) throws IOException {
        IPath location = project.getLocation();
        assertNotNull(location);
        Path file = location.toPath().resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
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

    private static JsonObject find(JsonArray items, String key, String value) {
        for (JsonElement item : items) {
            JsonObject object = item.getAsJsonObject();
            if (object.get(key).getAsString().equals(value)) {
                return object;
            }
        }
        throw new AssertionError("No item with " + key + "=" + value + " in " + items);
    }

    private static <T> T onUi(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        PlatformUI.getWorkbench().getDisplay().syncExec(() -> result.set(action.get()));
        return result.get();
    }
}
