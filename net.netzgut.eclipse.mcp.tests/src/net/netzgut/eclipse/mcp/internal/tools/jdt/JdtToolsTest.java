package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.JavaCore;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.tools.OutputSchemas;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.GetProblemsTool;

/// The JDT tools against a generated Java project in the test workbench.
@NullMarked
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JdtToolsTest {

    private static final String NAMED = """
        package com.example;

        /// Something with a name.
        public interface Named {

            /// The name.
            String name();
        }
        """;

    private static final String GREETER = """
        package com.example;

        /**
         * Greets people.
         */
        public class Greeter implements Named {

            private final String name;

            public Greeter(String name) {
                this.name = name;
            }

            /** Says hello to {@code who}. */
            public String greet(String who) {
                return "Hello " + who + " from " + name();
            }

            public String greet(String who, int times) {
                return greet(who).repeat(times);
            }

            /** {@inheritDoc} Never empty. */ @Override
            public String name() {
                return this.name;
            }
        }
        """;

    private static final String LOUD_GREETER = """
        package com.example;

        class LoudGreeter extends Greeter {

            LoudGreeter() {
                super("loud");
            }

            @Override
            public String greet(String who) {
                return super.greet(who).toUpperCase();
            }
        }
        """;

    private static final String APP = """
        package com.example;

        class App {

            String run() {
                Greeter greeter = new Greeter("app");
                return greeter.greet(greeter.greet("x"));
            }
        }
        """;

    private static final String BROKEN = """
        package com.example;

        class Broken {

            List<String> names() {
                return null;
            }
        }
        """;

    private static final String SHADOW = """
        package com.example;

        class Shadow {

            int value;

            int value() {
                return value + value(); // value
            }

            int twice() { return value * 2; } // value

            {
                value = 1;
            }

            Runnable task() {
                class Local {
                }
                return new Runnable() {
                    public void run() {
                    }
                };
            }

            void a() { b(); c(); }

            void b() { c(); }

            void c() { a(); c(); }

            static class Inner {
            }

            enum Color { RED }

            /**
             * A point.
             *
             * @param x the horizontal place
             */
            record Point(int x) {
            }

            int implicitCalls() {
                return Color.values().length + new Point(1).x();
            }
        }
        """;

    private static final String PACKAGE_INFO = """
        /** The examples. */
        package com.example;
        """;

    private @Nullable TestJavaProject project;
    private @Nullable LaunchRegistry  launches;
    private @Nullable Environment     environment;
    private String                    app     = "";
    private String                    greeter = "";

    @BeforeAll
    void createProject() throws CoreException {
        TestJavaProject created = new TestJavaProject("jdt-tools");
        created.write("com/example/Named.java", NAMED);
        this.greeter = created.write("com/example/Greeter.java", GREETER);
        created.write("com/example/LoudGreeter.java", LOUD_GREETER);
        this.app = created.write("com/example/App.java", APP);
        created.write("com/example/Broken.java", BROKEN);
        created.write("com/example/Shadow.java", SHADOW);
        created.write("com/example/package-info.java", PACKAGE_INFO);
        created.write("com/example/Wide.java", wide());
        this.project = created;
        LaunchRegistry registry = LaunchRegistry.start(DebugPlugin.getDefault().getLaunchManager());
        this.launches = registry;
        AtomicReference<Settings> settings = new AtomicReference<>(Settings.defaults("ws"));
        this.environment = new Environment(settings::get, registry, Debugger.idle(registry), "9.9.9");
    }

    @AfterAll
    void deleteProject() throws CoreException {
        if (this.launches != null) {
            this.launches.stop();
        }

        if (this.project != null) {
            this.project.close();
        }
    }

    @Nested
    class FindTypes {

        @Test
        void shouldMatchAWildcardPattern() throws ToolFailure {
            // ACT
            JsonObject result = structured(new FindTypesTool(environment()), "{\"pattern\":\"*Greeter\"}");

            // ASSERT
            assertEquals(List.of("com.example.Greeter", "com.example.LoudGreeter"),
                         values(result.getAsJsonArray("types"), "qualifiedName"));
        }

        @Test
        void shouldMatchCamelCase() throws ToolFailure {
            // ACT
            JsonObject result = structured(new FindTypesTool(environment()), "{\"pattern\":\"LG\"}");

            // ASSERT
            JsonObject type = result.getAsJsonArray("types").get(0).getAsJsonObject();
            assertEquals("com.example.LoudGreeter", type.get("qualifiedName").getAsString());
            assertEquals("/jdt-tools/src/com/example/LoudGreeter.java", type.get("path").getAsString());
            assertEquals(3, type.get("line").getAsInt());
        }

        @Test
        void shouldFindLibraryTypesOnlyWhenAsked() throws ToolFailure {
            // ACT
            JsonObject sources =
                structured(new FindTypesTool(environment()), "{\"pattern\":\"java.lang.StringBuilder\"}");
            JsonObject libraries = structured(new FindTypesTool(environment()),
                                              "{\"pattern\":\"java.lang.StringBuilder\",\"includeLibraries\":true}");

            // ASSERT
            assertEquals(0, sources.get("total").getAsInt());
            assertTrue(libraries.getAsJsonArray("types").get(0).getAsJsonObject().get("library").getAsBoolean());
        }

        @Test
        void shouldNameTheClassFileOfALibraryType() throws ToolFailure {
            // ACT
            JsonObject result = structured(new FindTypesTool(environment()),
                                           "{\"pattern\":\"java.lang.StringBuilder\",\"includeLibraries\":true}");

            // ASSERT
            JsonObject type = result.getAsJsonArray("types").get(0).getAsJsonObject();
            assertEquals("java/lang/StringBuilder.class", type.get("entry").getAsString(), type.toString());
            assertFalse(type.get("clientPath").getAsBoolean(), type.toString());
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            Shadow.Inner     | com.example.Shadow.Inner
            Shadow$Inner     | com.example.Shadow.Inner
            Map.Entry        | java.util.Map.Entry
            """, delimiter = '|')
        void shouldFindAMemberTypeByItsOuterType(String pattern, String expected) throws ToolFailure {
            // ACT
            JsonObject result = structured(new FindTypesTool(environment()),
                                           "{\"pattern\":\"%s\",\"includeLibraries\":true}".formatted(pattern));

            // ASSERT
            assertTrue(values(result.getAsJsonArray("types"), "qualifiedName").contains(expected), result.toString());
        }
    }

    @Nested
    class Symbols {

        @Test
        void shouldResolveANameOnALine() throws ToolFailure {
            // ACT
            JsonObject result =
                definition("{\"path\":\"%s\",\"line\":6,\"name\":\"Greeter\",\"column\":9}".formatted(app()));

            // ASSERT
            assertEquals("com.example.Greeter", result.get("qualifiedName").getAsString());
            assertEquals(6, result.get("line").getAsInt());
        }

        @Test
        void shouldResolveTwoOccurrencesOfOneSymbol() throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"path\":\"%s\",\"line\":7,\"name\":\"greet\"}".formatted(app()));

            // ASSERT
            assertEquals("com.example.Greeter#greet(String)", result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldListTheColumnsOfANameThatNamesTwoSymbols() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> definition("{\"path\":\"/jdt-tools/src/com/example/Shadow.java\",\"line\":8,\"name\":\"value\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("com.example.Shadow#value at column 16"), failure.getMessage());
            assertTrue(failure.getMessage().contains("com.example.Shadow#value() at column 24"), failure.getMessage());
        }

        @Test
        void shouldIgnoreAnOccurrenceInAComment() throws ToolFailure {
            // ACT
            JsonObject result =
                definition("{\"path\":\"/jdt-tools/src/com/example/Shadow.java\",\"line\":11,\"name\":\"value\"}");

            // ASSERT
            assertEquals("com.example.Shadow#value", result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldFindAnInheritedOverload() throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"symbol\":\"com.example.LoudGreeter#greet(String, int)\"}");

            // ASSERT
            assertEquals("com.example.Greeter#greet(String, int)", result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldListInheritedOverloadsWithoutOverriddenOnes() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class, () -> definition("{\"symbol\":\"com.example.LoudGreeter#greet\"}"));

            // ASSERT
            String message = failure.getMessage();
            assertTrue(message.contains("2 overloads"), message);
            assertTrue(message.contains("com.example.LoudGreeter#greet(String)"), message);
            assertTrue(message.contains("com.example.Greeter#greet(String, int)"), message);
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            Shadow.Inner                | com.example.Shadow.Inner
            com.example.Shadow$Inner	| com.example.Shadow.Inner
            Map.Entry                   | java.util.Map.Entry
            java.util.Map.Entry         | java.util.Map.Entry
            """, delimiter = '|')
        void shouldResolveANestedType(String symbol, String expected) throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"symbol\":\"%s\"}".formatted(symbol));

            // ASSERT
            assertEquals(expected, result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldAddressALocalVariableByNameAndColumn() throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"path\":\"%s\",\"line\":6,\"name\":\"greeter\"}".formatted(app()));

            // ASSERT
            assertFalse(result.has("symbol"), result.toString());
            assertEquals("greeter", result.get("name").getAsString());
            assertEquals(17, result.get("column").getAsInt());
        }

        @Test
        void shouldPickTheOccurrenceAtTheColumn() throws ToolFailure {
            // ACT
            JsonObject result =
                definition("{\"path\":\"%s\",\"line\":7,\"name\":\"greet\",\"column\":40}".formatted(app()));

            // ASSERT
            assertEquals("com.example.Greeter#greet(String)", result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldResolveAnOverloadByParameterTypes() throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"symbol\":\"com.example.Greeter#greet(String, int)\"}");

            // ASSERT
            assertEquals(19, result.get("line").getAsInt());
        }

        @Test
        void shouldListTheOverloadsOfAnAmbiguousMethod() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> definition("{\"symbol\":\"Greeter#greet\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("com.example.Greeter#greet(String, int)"), failure.getMessage());
        }

        @Test
        void shouldFindAnInheritedMethod() throws ToolFailure {
            // ACT
            JsonObject result = definition("{\"symbol\":\"com.example.LoudGreeter#name()\"}");

            // ASSERT
            assertEquals("com.example.Greeter#name()", result.get("qualifiedName").getAsString());
        }

        @Test
        void shouldReturnTheDeclarationSource() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetDefinitionTool(environment()), "{\"symbol\":\"com.example.Greeter#greet(String)\"}");

            // ASSERT
            assertTrue(result.get("source").getAsString().contains("\"Hello \" + who"));
        }

        private JsonObject definition(String arguments) throws ToolFailure {
            return structured(new GetDefinitionTool(environment()), arguments).getAsJsonObject("definition");
        }
    }

    @Nested
    class References {

        @Test
        void shouldFindCallsWithTheirContainingMember() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new FindReferencesTool(environment()), "{\"symbol\":\"com.example.Greeter#greet(String)\"}");

            // ASSERT
            List<String> found = new ArrayList<>();
            for (JsonElement element : result.getAsJsonArray("references")) {
                JsonObject reference = element.getAsJsonObject();
                found.add("%s:%d %s".formatted(reference.get("path").getAsString(),
                                               reference.get("line").getAsInt(),
                                               reference.get("in").getAsString()));
            }
            assertTrue(found.contains(app() + ":7 com.example.App#run()"), found.toString());
            assertTrue(found.contains(greeter() + ":20 com.example.Greeter#greet(String, int)"), found.toString());
            JsonObject first = result.getAsJsonArray("references").get(0).getAsJsonObject();
            assertTrue(first.get("projectPath").getAsString().startsWith("src/com/example/"), first.toString());
            assertTrue(first.has("project"), first.toString());
        }
    }

    @Nested
    class Hierarchies {

        @ParameterizedTest
        @CsvSource(textBlock = """
            subtypes
            supertypes
            """)
        void shouldAnswerOneDirectionWithinTheSchema(String direction) throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetTypeHierarchyTool(environment()),
                           "{\"symbol\":\"com.example.Greeter\",\"direction\":\"%s\"}".formatted(direction));

            // ASSERT
            assertTrue(result.has("type"), result.toString());
        }

        @Test
        void shouldShowSupertypesAndSubtypes() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetTypeHierarchyTool(environment()), "{\"symbol\":\"com.example.Greeter\"}");

            // ASSERT
            assertEquals(List.of("java.lang.Object"), values(result.getAsJsonArray("superclasses"), "qualifiedName"));
            assertEquals(List.of("com.example.Named"), values(result.getAsJsonArray("interfaces"), "qualifiedName"));
            assertEquals(List.of("com.example.LoudGreeter"),
                         values(result.getAsJsonArray("subtypes"), "qualifiedName"));
        }

        @Test
        void shouldShowTheCallersOfAMethod() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetCallHierarchyTool(environment()),
                                           "{\"symbol\":\"com.example.Greeter#greet(String)\"}");

            // ASSERT
            JsonObject run = member(result, "com.example.App#run()");
            assertEquals(JsonParser.parseString("[7]"), run.get("callLines"));
        }

        @Test
        void shouldShowTheCalleesOfAMethod() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetCallHierarchyTool(environment()),
                                           "{\"symbol\":\"com.example.App#run()\",\"direction\":\"callees\"}");

            // ASSERT
            assertEquals(JsonParser.parseString("[6]"),
                         member(result, "com.example.Greeter#Greeter(String)").get("callLines"));
            assertEquals(JsonParser.parseString("[7]"),
                         member(result, "com.example.Greeter#greet(String)").get("callLines"));
        }

        @Test
        void shouldExpandCallersToTheGivenDepth() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetCallHierarchyTool(environment()),
                                           "{\"symbol\":\"com.example.Greeter#name()\",\"depth\":2}");

            // ASSERT
            JsonObject greet = member(result, "com.example.Greeter#greet(String)");
            assertEquals(1, greet.get("depth").getAsInt());
            assertEquals(2, member(result, "com.example.App#run()").get("depth").getAsInt());
        }

        @Test
        void shouldExpandAMemberWhereItIsNearestTheRoot() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetCallHierarchyTool(environment()),
                           "{\"symbol\":\"com.example.Shadow#a()\",\"direction\":\"callees\",\"depth\":3}");

            // ASSERT
            assertEquals(List.of("1 b() ", "2 c() repeated", "1 c() ", "2 a() repeated", "2 c() repeated"),
                         tree(result));
        }

        @Test
        void shouldNotMarkAnEntryAtTheDepthLimitAsRepeated() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetCallHierarchyTool(environment()),
                           "{\"symbol\":\"com.example.Shadow#b()\",\"direction\":\"callees\",\"depth\":2}");

            // ASSERT
            assertEquals(List.of("1 c() ", "2 a() ", "2 c() "), tree(result));
        }

        @Test
        void shouldStopAtTheEntryCap() throws ToolFailure {
            // ACT
            ToolResult result = call(new GetCallHierarchyTool(environment()),
                                     "{\"symbol\":\"com.example.Wide#all()\",\"direction\":\"callees\"}");

            // ASSERT
            JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals(GetCallHierarchyTool.MAX_ENTRIES, json.get("total").getAsInt());
            assertTrue(result.text().contains("Stopped after 500 entries"), result.text());
        }

        @Test
        void shouldListImplicitCallees() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetCallHierarchyTool(environment()),
                           "{\"symbol\":\"com.example.Shadow#implicitCalls()\",\"direction\":\"callees\"}");

            // ASSERT
            JsonObject values = member(result, "com.example.Shadow.Color#values()");
            assertTrue(values.get("implicit").getAsBoolean(), values.toString());
            assertEquals("/jdt-tools/src/com/example/Shadow.java",
                         values.getAsJsonObject("member").get("path").getAsString());
        }

        /// Each entry as depth, signature and whether it is repeated.
        private List<String> tree(JsonObject result) {
            List<String> entries = new ArrayList<>();
            for (JsonElement element : result.getAsJsonArray("calls")) {
                JsonObject entry = element.getAsJsonObject();
                entries.add("%d %s %s".formatted(entry.get("depth").getAsInt(),
                                                 entry.getAsJsonObject("member").get("signature").getAsString()
                                                      .replace(" : void", ""),
                                                 entry.has("repeated") ? "repeated" : ""));
            }
            return entries;
        }

        private JsonObject member(JsonObject result, String qualifiedName) {
            for (JsonElement element : result.getAsJsonArray("calls")) {
                JsonObject entry = element.getAsJsonObject();
                if (entry.getAsJsonObject("member").get("qualifiedName").getAsString().equals(qualifiedName)) {
                    return entry;
                }
            }
            throw new AssertionError("No " + qualifiedName + " in " + result);
        }
    }

    @Nested
    class Outline {

        @Test
        void shouldListMembersWithTheirLines() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetOutlineTool(environment()), "{\"path\":\"%s\"}".formatted(greeter()));

            // ASSERT
            List<String> members = new ArrayList<>();
            for (JsonElement element : result.getAsJsonArray("members")) {
                JsonObject member = element.getAsJsonObject();
                members.add("%d %s %d-%d".formatted(member.get("depth").getAsInt(),
                                                    member.get("signature").getAsString(),
                                                    member.get("line").getAsInt(),
                                                    member.get("endLine").getAsInt()));
            }
            assertEquals(List.of("0 Greeter 6-27",
                                 "1 name : String 8-8",
                                 "1 Greeter(String) 10-12",
                                 "1 greet(String) : String 15-17",
                                 "1 greet(String, int) : String 19-21",
                                 "1 name() : String 24-26"),
                         members);
        }

        @Test
        void shouldListLocalAndAnonymousTypes() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetOutlineTool(environment()), "{\"path\":\"/jdt-tools/src/com/example/Shadow.java\"}");

            // ASSERT
            List<String> members = new ArrayList<>();
            for (JsonElement element : result.getAsJsonArray("members")) {
                JsonObject member = element.getAsJsonObject();
                members.add("%d %s".formatted(member.get("depth").getAsInt(), member.get("signature").getAsString()));
            }
            int task = members.indexOf("1 task() : Runnable");
            assertEquals(List.of("2 Local", "2 ", "3 run() : void"),
                         members.subList(task + 1, task + 4),
                         members.toString());
        }

        @Test
        void shouldGiveEveryMemberAnAddressThatFindsItAgain() throws ToolFailure {
            // ARRANGE
            String path = "/jdt-tools/src/com/example/Shadow.java";
            JsonObject outline = structured(new GetOutlineTool(environment()), "{\"path\":\"%s\"}".formatted(path));

            // ACT & ASSERT
            int addressed = 0;
            for (JsonElement element : outline.getAsJsonArray("members")) {
                JsonObject member = element.getAsJsonObject();
                String arguments;
                if (member.has("symbol")) {
                    arguments = "{\"symbol\":\"%s\"}".formatted(member.get("symbol").getAsString());
                }
                else if (member.has("name")) {
                    arguments =
                        "{\"path\":\"%s\",\"line\":%d,\"name\":\"%s\",\"column\":%d}".formatted(path,
                                                                                                member.get("line")
                                                                                                      .getAsInt(),
                                                                                                member.get("name")
                                                                                                      .getAsString(),
                                                                                                member.get("column")
                                                                                                      .getAsInt());
                }
                else {
                    continue;
                }
                JsonObject found =
                    structured(new GetDefinitionTool(environment()), arguments).getAsJsonObject("definition");
                assertEquals(member.get("qualifiedName").getAsString(),
                             found.get("qualifiedName").getAsString(),
                             arguments);
                addressed++;
            }
            assertTrue(addressed >= 15, "Only " + addressed + " members were addressed");
        }

        @Test
        void shouldRejectAFileThatIsNotJava() {
            assertThrows(ToolFailure.class,
                         () -> call(new GetOutlineTool(environment()), "{\"path\":\"/jdt-tools/.project\"}"));
        }
    }

    @Nested
    class Source {

        @Test
        void shouldReturnTheWholeFileOfATopLevelType() throws ToolFailure {
            // ACT
            JsonObject result = source("{\"symbol\":\"com.example.Greeter\"}");

            // ASSERT
            assertTrue(result.get("source").getAsString().startsWith("package com.example;"), result.toString());
            assertTrue(result.get("source").getAsString().contains("Greets people."), result.toString());
            assertEquals(1, result.get("startLine").getAsInt());
            assertFalse(result.has("nextCursor"));
        }

        @Test
        void shouldReturnAMemberWithItsJavadoc() throws ToolFailure {
            // ACT
            ToolResult result = call(new GetSourceTool(environment()), "{\"symbol\":\"com.example.Greeter#greet(String)\"}");

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertTrue(structured.get("source").getAsString().startsWith("/** Says hello"), structured.toString());
            assertEquals(14, structured.get("startLine").getAsInt());
            assertTrue(result.text().contains("    15\t    public String greet(String who) {"), result.text());
        }

        @Test
        void shouldPageALongType() throws ToolFailure {
            // ARRANGE
            JsonObject first = source("{\"symbol\":\"com.example.Wide\"}");
            String cursor = first.get("nextCursor").getAsString();

            // ACT
            JsonObject second = source("{\"symbol\":\"com.example.Wide\", \"cursor\":\"" + cursor + "\"}");

            // ASSERT
            assertEquals(GetSourceTool.PAGE_LINES, first.get("endLine").getAsInt());
            assertEquals(GetSourceTool.PAGE_LINES + 1, second.get("startLine").getAsInt());
        }

        @Test
        void shouldReturnOnlyTheRangeOfANestedType() throws ToolFailure {
            // ACT
            JsonObject result = source("{\"symbol\":\"com.example.Shadow.Inner\"}");

            // ASSERT
            String text = result.get("source").getAsString();
            assertTrue(text.startsWith("static class Inner {"), text);
            assertFalse(text.contains("class Shadow"), text);
            assertTrue(result.get("startLine").getAsInt() > 1, result.toString());
        }

        @Test
        void shouldReturnTheAttachedSourceOfAJdkType() throws ToolFailure {
            // ACT
            JsonObject result = source("{\"symbol\":\"java.lang.Runnable\"}");

            // ASSERT
            Assumptions.assumeTrue(result.has("source"), "The test JRE has no attached source");
            assertTrue(result.get("source").getAsString().contains("interface Runnable"), result.toString());
        }

        @Test
        void shouldReturnTheOutlineWithoutAttachedSource() throws CoreException, IOException, ToolFailure {
            try (TestJavaProject library = new TestJavaProject("jdt-nosource")) {
                // ARRANGE
                IFile jar = library.project().getFile("annotations.jar");
                jar.create(new ByteArrayInputStream(jarOf(NullMarked.class)), true, new NullProgressMonitor());
                List<IClasspathEntry> classpath = new ArrayList<>(List.of(library.javaProject().getRawClasspath()));
                classpath.add(JavaCore.newLibraryEntry(jar.getFullPath(), null, null));
                library.javaProject()
                       .setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());

                // ACT
                ToolResult result = call(new GetSourceTool(environment()),
                                         "{\"symbol\":\"org.jspecify.annotations.NullMarked\"}");

                // ASSERT
                JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
                assertFalse(structured.has("source"), structured.toString());
                assertEquals(1, structured.getAsJsonArray("outline").size(), structured.toString());
                assertTrue(result.text().contains("No source is attached"), result.text());
            }
        }

        private JsonObject source(String arguments) throws ToolFailure {
            return structured(new GetSourceTool(environment()), arguments);
        }

        /// A jar that holds the class file of `type` and nothing else.
        private static byte[] jarOf(Class<?> type) throws IOException {
            String entry = type.getName().replace('.', '/') + ".class";
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (JarOutputStream jar = new JarOutputStream(bytes);
                 InputStream classFile = type.getResourceAsStream(type.getSimpleName() + ".class")) {
                if (classFile == null) {
                    throw new IOException("No class file for " + type.getName());
                }

                jar.putNextEntry(new JarEntry(entry));
                classFile.transferTo(jar);
                jar.closeEntry();
            }

            return bytes.toByteArray();
        }
    }

    @Nested
    class Implementations {

        private static final String REPOSITORY = """
            package impl;

            public interface Repository<T> {
                void save(T item);
            }
            """;

        private static final String BASE = """
            package impl;

            public abstract class BaseRepository<T> implements Repository<T> {
            }
            """;

        private static final String USERS = """
            package impl;

            public class UserRepository extends BaseRepository<String> {

                @Override
                public void save(String item) {
                }

                public void save(Integer other) {
                }
            }
            """;

        private static final String USES = """
            package impl;

            class Uses {

                static final int LIMIT = 1;

                Repository<String> anonymous() {
                    return new Repository<>() {
                        @Override
                        public void save(String item) {
                        }
                    };
                }

                Repository<String> lambda() {
                    return item -> {
                    };
                }

                Repository<String> reference() {
                    return System.out::println;
                }
            }
            """;

        @Test
        void shouldListTheSubtypesOfAnInterface() throws CoreException, ToolFailure {
            try (TestJavaProject _ = project()) {
                // ACT
                ToolResult result = call(new FindImplementationsTool(environment()), "{\"symbol\":\"impl.Repository\"}");

                // ASSERT
                JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
                JsonArray implementations = structured.getAsJsonArray("implementations");
                assertEquals(List.of("abstract class", "anonymous class", "class"),
                             values(implementations, "implementation").stream().sorted().toList(),
                             implementations.toString());
                assertTrue(result.text().contains("pass lambdas: true"), result.text());
            }
        }

        @Test
        void shouldListTheGenericOverridesOfAMethod() throws CoreException, ToolFailure {
            try (TestJavaProject _ = project()) {
                // ACT
                JsonObject result = structured(new FindImplementationsTool(environment()),
                                               "{\"symbol\":\"impl.Repository#save\"}");

                // ASSERT
                JsonArray implementations = result.getAsJsonArray("implementations");
                assertEquals(2, implementations.size(), implementations.toString());
                assertTrue(values(implementations, "signature").contains("save(String) : void"),
                           implementations.toString());
                assertFalse(values(implementations, "signature").contains("save(Integer) : void"),
                            implementations.toString());
            }
        }

        @Test
        void shouldAddLambdasAndMethodReferencesOnRequest() throws CoreException, ToolFailure {
            try (TestJavaProject _ = project()) {
                // ACT
                JsonObject result = structured(new FindImplementationsTool(environment()),
                                               "{\"symbol\":\"impl.Repository\", \"lambdas\": true}");

                // ASSERT
                List<String> labels = values(result.getAsJsonArray("implementations"), "implementation");
                assertTrue(labels.contains("lambda"), labels.toString());
                assertTrue(labels.contains("method reference"), labels.toString());
            }
        }

        @Test
        void shouldRefuseAField() throws CoreException {
            try (TestJavaProject _ = project()) {
                // ACT
                ToolFailure failure = assertThrows(ToolFailure.class,
                                                   () -> call(new FindImplementationsTool(environment()),
                                                              "{\"symbol\":\"impl.Uses#LIMIT\"}"));

                // ASSERT
                assertTrue(failure.getMessage().contains("takes a type or a method"), failure.getMessage());
            }
        }

        private TestJavaProject project() throws CoreException {
            TestJavaProject created = new TestJavaProject("jdt-impl");
            created.write("impl/Repository.java", REPOSITORY);
            created.write("impl/BaseRepository.java", BASE);
            created.write("impl/UserRepository.java", USERS);
            created.write("impl/Uses.java", USES);
            return created;
        }
    }

    @Nested
    class Javadoc {

        @Test
        void shouldStripABlockComment() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.Greeter#greet(String)\"}");

            // ASSERT
            assertEquals("Says hello to {@code who}.", result.get("javadoc").getAsString());
        }

        @Test
        void shouldStripAMarkdownComment() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.Named\"}");

            // ASSERT
            assertEquals("Something with a name.", result.get("javadoc").getAsString());
        }

        @Test
        void shouldSayWhenThereIsNone() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.App\"}");

            // ASSERT
            assertFalse(result.has("javadoc"));
        }

        @Test
        void shouldInheritFromTheOverriddenMethod() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.LoudGreeter#greet(String)\"}");

            // ASSERT
            assertEquals("Says hello to {@code who}.", result.get("javadoc").getAsString());
            assertEquals("com.example.Greeter#greet(String)", result.get("from").getAsString());
        }

        @Test
        void shouldFillInInheritDoc() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.Greeter#name()\"}");

            // ASSERT
            assertEquals("The name. Never empty.", result.get("javadoc").getAsString());
        }

        @Test
        void shouldReadThePackageInfo() throws ToolFailure {
            // ACT
            JsonObject result = structured(new GetJavadocTool(environment()),
                                           "{\"path\":\"%s\",\"line\":1,\"name\":\"com.example\"}".formatted(app()));

            // ASSERT
            assertEquals("The examples.", result.get("javadoc").getAsString());
        }

        @Test
        void shouldReadARecordComponentFromTheRecord() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new GetJavadocTool(environment()), "{\"symbol\":\"com.example.Shadow.Point#x\"}");

            // ASSERT
            assertEquals("the horizontal place", result.get("javadoc").getAsString());
            assertEquals("com.example.Shadow.Point", result.get("from").getAsString());
        }

        @Test
        void shouldRemoveCommonMarkers() {
            assertEquals("First.\n\n@param a the a",
                         GetJavadocTool.strip("/**\n   * First.\n   *\n   * @param a the a\n   */"));
        }
    }

    @Nested
    class QuickFixes {

        @Test
        void shouldOfferToImportAMissingType() throws ToolFailure {
            // ARRANGE
            ToolResult problems = call(new GetProblemsTool(environment()),
                                       "{\"path\":\"/jdt-tools/src/com/example/Broken.java\",\"severity\":\"error\"}");
            JsonArray found =
                assertInstanceOf(JsonObject.class, problems.structuredContent()).getAsJsonArray("problems");
            assertFalse(found.isEmpty(), problems.text());
            long markerId = found.get(0).getAsJsonObject().get("markerId").getAsLong();

            // ACT
            JsonObject result =
                structured(new GetQuickFixesTool(environment()), "{\"markerId\":%d}".formatted(markerId));

            // ASSERT
            List<String> labels = values(result.getAsJsonArray("fixes"), "label");
            assertTrue(labels.stream().anyMatch(label -> label.contains("Import 'List'")), labels.toString());
        }

        @Test
        void shouldRejectAnUnknownMarker() {
            assertThrows(ToolFailure.class,
                         () -> call(new GetQuickFixesTool(environment()), "{\"markerId\":987654321}"));
        }
    }

    /// A class whose method calls 600 others, for the entry cap of the call hierarchy.
    private static String wide() {
        StringBuilder source = new StringBuilder("package com.example;\n\nclass Wide {\n\n    void all() {\n");
        for (int i = 0; i < 600; i++) {
            source.append("        m").append(i).append("();\n");
        }
        source.append("    }\n");
        for (int i = 0; i < 600; i++) {
            source.append("\n    void m").append(i).append("() {\n    }\n");
        }
        return source.append("}\n").toString();
    }

    private Environment environment() {
        Environment current = this.environment;
        if (current == null) {
            throw new IllegalStateException("No environment");
        }
        return current;
    }

    private String app() {
        return this.app;
    }

    private String greeter() {
        return this.greeter;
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

    private static List<String> values(JsonArray items, String key) {
        List<String> values = new ArrayList<>();
        for (JsonElement item : items) {
            values.add(item.getAsJsonObject().get(key).getAsString());
        }

        return values;
    }
}
