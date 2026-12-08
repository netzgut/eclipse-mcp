package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.ltk.core.refactoring.RefactoringCore;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.ide.ResourceUtil;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.osgi.service.prefs.BackingStoreException;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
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
import net.netzgut.eclipse.mcp.internal.tools.edit.OpenInEditorTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.GetProblemsTool;

/// The edit tools against a generated Java project: the files on disk, the diffs, undo and unsaved editors.
@NullMarked
class EditToolsTest {

    private static final String GREETER = """
        package com.example;

        public class Greeter {

            public String greet(String who) {
                return "Hello " + who;
            }
        }
        """;

    private static final String APP = """
        package com.example;

        class App {

            String run() {
                return new Greeter().greet("app");
            }
        }
        """;

    private static final String IMPORTS = """
        package com.example;

        import java.util.Set;

        class Imports {

            Date created() {
                return null;
            }
        }
        """;

    private static final String MESSY = """
        package com.example;
        class Messy {
        int   x ;
        void m( ){ x=1; }
        }
        """;

    private static final String MISSING_IMPORT = """
        package com.example;

        class MissingImport {

            ArrayList<String> names() {
                return null;
            }
        }
        """;

    private static final String SHAPES = """
        package com.example;

        class Shapes {
        }

        class Circle {
        }
        """;

    private static final String CALLER = """
        package com.example;

        class Caller {

            void call() {
                new Greeter().missing();
            }
        }
        """;

    /// Calls the greeter and something that does not exist, so it has a compile error of its own.
    private static final String BROKEN = """
        package com.example;

        class Broken {

            void call() {
                new Greeter().greet("broken");
                undefinedCall();
            }
        }
        """;

    private final LaunchRegistry      launches    = LaunchRegistry.start(DebugPlugin.getDefault().getLaunchManager());
    private final Environment         environment =
        new Environment(() -> Settings.defaults("ws"), this.launches, Debugger.idle(this.launches), "9.9.9");
    private @Nullable TestJavaProject project;

    @BeforeEach
    void createProject() throws CoreException {
        TestJavaProject created = new TestJavaProject("edit-tools");
        created.write("com/example/Greeter.java", GREETER);
        created.write("com/example/App.java", APP);
        created.write("com/example/Imports.java", IMPORTS);
        created.write("com/example/Messy.java", MESSY);
        created.write("com/example/MissingImport.java", MISSING_IMPORT);
        created.write("com/example/Shapes.java", SHAPES);
        this.project = created;
    }

    @AfterEach
    void deleteProject() throws CoreException {
        onUi(() -> PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().closeAllEditors(false));
        this.launches.stop();
        if (this.project != null) {
            this.project.close();
        }
    }

    @Nested
    class Rename {

        @Test
        void shouldRenameAMethodWithItsReferences() throws ToolFailure, IOException {
            // ACT
            JsonObject result =
                structured(new RenameSymbolTool(EditToolsTest.this.environment),
                           "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"welcome\"}");

            // ASSERT
            assertTrue(disk("App.java").contains("new Greeter().welcome(\"app\")"));
            assertTrue(diff(result, "Greeter.java").contains("+    public String welcome(String who) {"),
                       result.toString());
            JsonObject file = result.getAsJsonArray("files").get(0).getAsJsonObject();
            assertTrue(file.get("projectPath").getAsString().startsWith("src/"), file.toString());
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            call(new RenameSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"welcome\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertEquals(APP, disk("App.java"));
        }

        @Test
        void shouldRenameATypeAndItsFile() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RenameSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Greeter\",\"newName\":\"Welcomer\"}");

            // ASSERT
            assertTrue(file("Welcomer.java").exists());
            assertFalse(file("Greeter.java").exists());
            assertTrue(diff(result, "Welcomer.java").contains("+public class Welcomer {"), result.toString());
        }

        @Test
        void shouldShowAMovedPackageAsChangedFiles() throws ToolFailure {
            // ACT
            JsonObject result =
                structured(new RenameSymbolTool(EditToolsTest.this.environment),
                           "{\"path\":\"/edit-tools/src/com/example/App.java\",\"line\":1,"
                                                                                 + "\"name\":\"com.example\",\"newName\":\"com.renamed\"}");

            // ASSERT
            String diff = diff(result, "App.java");
            assertTrue(diff.contains("+++ /edit-tools/src/com/renamed/App.java"), diff);
            assertTrue(diff.contains("+package com.renamed;"), diff);
            assertFalse(diff.contains("-class App {"), diff);
        }

        @Test
        void shouldRenameAPackageThatHoldsABinaryFile() throws ToolFailure, CoreException {
            // ARRANGE
            byte[] icon = { (byte) 0x89, 'P', 'N', 'G', (byte) 0xFF, (byte) 0xFE, 0 };
            project().project().getFile("src/com/example/icon.png").create(new ByteArrayInputStream(icon), true, null);

            // ACT
            JsonObject result =
                structured(new RenameSymbolTool(EditToolsTest.this.environment),
                           "{\"path\":\"/edit-tools/src/com/example/App.java\",\"line\":1,"
                                                                                 + "\"name\":\"com.example\",\"newName\":\"com.renamed\"}");

            // ASSERT
            assertTrue(diff(result, "App.java").contains("+package com.renamed;"), result.toString());
            assertTrue(project().project().getFile("src/com/renamed/icon.png").exists());
        }

        @Test
        void shouldKeepTheFileOfARenamedSecondaryType() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RenameSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Circle\",\"newName\":\"Disc\"}");

            // ASSERT
            String diff = diff(result, "Shapes.java");
            assertTrue(diff.contains("+++ /edit-tools/src/com/example/Shapes.java"), diff);
            assertTrue(diff.contains("-class Circle {\n+class Disc {"), diff);
            assertEquals(2, result.get("changedLines").getAsInt(), result.toString());
        }

        @Test
        void shouldPreviewWithoutChangingAnything() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(new RenameSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"welcome\","
                                                                                                 + "\"preview\":true}");

            // ASSERT
            assertTrue(result.get("preview").getAsBoolean(), result.toString());
            assertTrue(diff(result, "App.java").contains("+        return new Greeter().welcome(\"app\");"),
                       result.toString());
            assertEquals(GREETER, disk("Greeter.java"));
            assertEquals(APP, disk("App.java"));
        }

        @Test
        void shouldNameTheFileMoveInAPreview() throws ToolFailure {
            // ACT
            JsonObject result = structured(new RenameSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Greeter\",\"newName\":\"Welcomer\",\"preview\":true}");

            // ASSERT
            String moves = result.getAsJsonArray("moves").toString();
            assertTrue(moves.contains("Greeter.java"), moves);
            assertTrue(file("Greeter.java").exists());
            assertFalse(file("Welcomer.java").exists());
        }

        @Test
        void shouldRefuseARenameEclipseWarnsAbout() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new RenameSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"Welcome\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("acceptWarnings: true"), failure.getMessage());
            assertEquals(GREETER, disk("Greeter.java"));
        }

        @Test
        void shouldApplyAWarnedRenameWhenWarningsAreAccepted() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(new RenameSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"Welcome\","
                                                                                                 + "\"acceptWarnings\":true}");

            // ASSERT
            assertFalse(result.getAsJsonArray("warnings").isEmpty(), result.toString());
            assertTrue(disk("Greeter.java").contains("public String Welcome(String who)"));
        }

        @Test
        void shouldRefuseAnErrorEvenWhenWarningsAreAccepted() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new RenameSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter\",\"newName\":\"App\",\"acceptWarnings\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("Eclipse refuses the rename"), failure.getMessage());
            assertEquals(GREETER, disk("Greeter.java"));
        }

        @Test
        void shouldListTheCompileErrorsInTheChangedFiles() throws ToolFailure, CoreException {
            // ARRANGE
            project().write("com/example/Broken.java", BROKEN);

            // ACT
            JsonObject result =
                structured(new RenameSymbolTool(EditToolsTest.this.environment),
                           "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"welcome\","
                                                                       + "\"acceptWarnings\":true}");

            // ASSERT
            String errors = result.getAsJsonArray("errors").toString();
            assertTrue(errors.contains("Broken.java") && errors.contains("undefined"), errors);
            String warnings = result.getAsJsonArray("warnings").toString();
            assertTrue(warnings.contains("has compile errors"), warnings);
        }

        @Test
        void shouldRefuseAnInvalidName() {
            assertThrows(ToolFailure.class,
                         () -> call(new RenameSymbolTool(EditToolsTest.this.environment),
                                    "{\"symbol\":\"com.example.Greeter#greet\",\"newName\":\"class\"}"));
        }

        @Test
        void shouldRefuseWhenAFileHasUnsavedChanges() throws IOException {
            // ARRANGE
            editWithoutSaving("App.java");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new RenameSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter#greet(String)\",\"newName\":\"welcome\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("App.java"), failure.getMessage());
            assertEquals(GREETER, disk("Greeter.java"));
        }
    }

    @Nested
    class Move {

        private static final String UTIL = """
            package com.example;

            class Util {

                static int twice(int x) {
                    return x * 2;
                }

                int use() {
                    return twice(3);
                }
            }
            """;

        @Test
        void shouldMoveATypeToAnExistingPackageWithItsReferences() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            project().write("com/other/Other.java", "package com.other;\n\npublic class Other {\n}\n");

            // ACT
            call(new MoveSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.other\"}");

            // ASSERT
            assertFalse(file("Greeter.java").exists());
            assertTrue(diskAt("com/other/Greeter.java").startsWith("package com.other;"));
            assertTrue(disk("App.java").contains("import com.other.Greeter;"), disk("App.java"));
        }

        @Test
        void shouldCreateAMissingPackage() throws ToolFailure, IOException {
            // ACT
            ToolResult result = call(new MoveSymbolTool(EditToolsTest.this.environment),
                                     "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.fresh\"}");

            // ASSERT
            assertTrue(diskAt("com/fresh/Greeter.java").startsWith("package com.fresh;"));
            assertTrue(result.text().contains("a second one the package"), result.text());
        }

        @Test
        void shouldRefuseToPreviewAMoveIntoAMissingPackage() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.fresh\",\"preview\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("does not exist yet"), failure.getMessage());
            assertFalse(project().project().getFolder("src/com/fresh").exists());
        }

        @Test
        void shouldRemoveTheCreatedPackageWhenTheMoveIsRefused() {
            // ARRANGE
            editWithoutSaving("App.java");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.fresh\"}"));

            // ASSERT
            assertFalse(project().project().getFolder("src/com/fresh").exists(), failure.getMessage());
        }

        @Test
        void shouldSayNothingWasChangedWhenTheMoveIsRefused() {
            // ARRANGE
            editWithoutSaving("App.java");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.fresh\"}"));

            // ASSERT
            assertFalse(failure.getMessage().contains("was created"), failure.getMessage());
        }

        @Test
        void shouldMoveATypeToAPackageInAnotherProject()throws ToolFailure, CoreException, IOException {
            try (TestJavaProject other = new TestJavaProject("edit-tools-other")) {
                // ARRANGE
                other.write("com/shared/Shared.java", "package com.shared;\n\npublic class Shared {\n}\n");
                project().requires(other);

                // ACT
                call(new MoveSymbolTool(EditToolsTest.this.environment),
                     "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.shared\","
                                                                       + "\"sourceFolder\":\"/edit-tools-other/src\"}");

                // ASSERT
                assertTrue(other.project().getFile("src/com/shared/Greeter.java").exists());
                assertTrue(disk("App.java").contains("import com.shared.Greeter;"), disk("App.java"));
            }
        }

        @Test
        void shouldMoveAStaticMethodWithItsCallers() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            project().write("com/example/Util.java", UTIL);

            // ACT
            call(new MoveSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Util#twice(int)\",\"targetType\":\"com.example.Greeter\"}");

            // ASSERT
            assertTrue(disk("Greeter.java").contains("static int twice(int x)"), disk("Greeter.java"));
            assertTrue(disk("Util.java").contains("Greeter.twice(3)"), disk("Util.java"));
        }

        @Test
        void shouldLeaveADeprecatedDelegate() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            project().write("com/example/Util.java", UTIL);

            // ACT
            call(new MoveSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Util#twice(int)\",\"targetType\":\"com.example.Greeter\","
                                                                       + "\"keepDelegate\":true}");

            // ASSERT
            assertTrue(disk("Util.java").contains("@deprecated Use {@link Greeter#twice(int)} instead"), disk("Util.java"));
            assertTrue(disk("Greeter.java").contains("static int twice(int x)"), disk("Greeter.java"));
        }

        @Test
        void shouldRefuseAnInstanceMethod() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter#greet(String)\",\"targetType\":\"com.example.App\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("instance method"), failure.getMessage());
        }

        @Test
        void shouldRefuseATypeThatSharesItsFile() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Circle\",\"package\":\"com.other\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Shapes, Circle"), failure.getMessage());
        }

        @Test
        void shouldRefuseAMoveOntoAFileOfTheSameName() throws CoreException, IOException {
            // ARRANGE
            String other = "package com.other;\n\npublic class Greeter {\n}\n";
            project().write("com/other/Greeter.java", other);

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Greeter\",\"package\":\"com.other\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("already holds a Greeter.java"), failure.getMessage());
            assertEquals(GREETER, disk("Greeter.java"));
            assertEquals(other, diskAt("com/other/Greeter.java"));
        }

        @Test
        void shouldRefuseAMoveOntoAMethodOfTheSameSignature() throws CoreException, IOException {
            // ARRANGE
            project().write("com/example/Util.java", UTIL);
            project().write("com/example/Doubler.java",
                            "package com.example;\n\nclass Doubler {\n\n    static int twice(int y) {\n        return y + y;\n    }\n}\n");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new MoveSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Util#twice(int)\",\"targetType\":\"com.example.Doubler\","
                                                                                       + "\"acceptWarnings\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("Eclipse refuses the move"), failure.getMessage());
            assertEquals(UTIL, disk("Util.java"));
        }
    }

    @Nested
    class Inline {

        private static final String CALC = """
            package com.example;

            class Calc {

                static final int LIMIT = 10;

                int count = 1;

                int twice(int x) {
                    return x * 2;
                }

                int use() {
                    int base = 4;
                    return twice(base + 1) + LIMIT;
                }

                int fact(int n) {
                    return n <= 1 ? 1 : n * fact(n - 1);
                }
            }
            """;

        @BeforeEach
        void writeCalc() throws CoreException {
            project().write("com/example/Calc.java", CALC);
        }

        @Test
        void shouldInlineAMethodAndRemoveIt() throws ToolFailure, IOException {
            // ACT
            call(new InlineSymbolTool(EditToolsTest.this.environment), "{\"symbol\":\"com.example.Calc#twice(int)\"}");

            // ASSERT
            String calc = disk("Calc.java");
            assertFalse(calc.contains("int twice(int x)"), calc);
            assertTrue(calc.contains("(base + 1) * 2"), calc);
        }

        @Test
        void shouldKeepTheMethodWhenAsked() throws ToolFailure, IOException {
            // ACT
            call(new InlineSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Calc#twice(int)\",\"keepDeclaration\":true}");

            // ASSERT
            String calc = disk("Calc.java");
            assertTrue(calc.contains("int twice(int x)"), calc);
            assertTrue(calc.contains("(base + 1) * 2"), calc);
        }

        @Test
        void shouldInlineALocalVariable() throws ToolFailure, IOException {
            // ACT
            call(new InlineSymbolTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Calc.java\",\"line\":14,\"name\":\"base\"}");

            // ASSERT
            String calc = disk("Calc.java");
            assertFalse(calc.contains("int base = 4;"), calc);
            assertTrue(calc.contains("twice(4 + 1)"), calc);
        }

        @Test
        void shouldInlineAConstantAndRemoveIt() throws ToolFailure, IOException {
            // ACT
            call(new InlineSymbolTool(EditToolsTest.this.environment), "{\"symbol\":\"com.example.Calc#LIMIT\"}");

            // ASSERT
            String calc = disk("Calc.java");
            assertFalse(calc.contains("LIMIT"), calc);
            assertTrue(calc.contains("+ 10;"), calc);
        }

        @Test
        void shouldKeepTheConstantWhenAsked() throws ToolFailure, IOException {
            // ACT
            call(new InlineSymbolTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Calc#LIMIT\",\"keepDeclaration\":true}");

            // ASSERT
            String calc = disk("Calc.java");
            assertTrue(calc.contains("static final int LIMIT = 10;"), calc);
            assertTrue(calc.contains("+ 10;"), calc);
        }

        @Test
        void shouldRefuseAFieldThatIsNotAConstant() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new InlineSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Calc#count\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("count is not a constant"), failure.getMessage());
        }

        @Test
        void shouldRefuseToKeepALocalVariable() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new InlineSymbolTool(EditToolsTest.this.environment),
                                        "{\"path\":\"/edit-tools/src/com/example/Calc.java\",\"line\":14,"
                                                                                       + "\"name\":\"base\",\"keepDeclaration\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("always removes it"), failure.getMessage());
        }

        @Test
        void shouldRefuseARecursiveMethod() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new InlineSymbolTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Calc#fact(int)\",\"acceptWarnings\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("recursive"), failure.getMessage());
            assertEquals(CALC, disk("Calc.java"));
        }

        @Test
        void shouldPreviewAnInlineWithoutChangingAnything() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(new InlineSymbolTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Calc#LIMIT\",\"preview\":true}");

            // ASSERT
            assertTrue(diff(result, "Calc.java").contains("+        return twice(base + 1) + 10;"), result.toString());
            assertEquals(CALC, disk("Calc.java"));
        }
    }

    @Nested
    class ChangeSignature {

        private static final String SHOP = """
            package com.example;

            class Shop {

                int total(int price, int count) {
                    return price * count;
                }

                void log(String message, int level) {
                    System.out.println(message);
                }

                int size() {
                    return 2;
                }

                int order() {
                    log("order", 1);
                    return total(3, 4);
                }
            }
            """;

        private static final String DISCOUNT = """
            package com.example;

            class Discount extends Shop {

                @Override
                int total(int price, int count) {
                    return price * count - 1;
                }
            }
            """;

        @BeforeEach
        void writeShop() throws CoreException {
            project().write("com/example/Shop.java", SHOP);
            project().write("com/example/Discount.java", DISCOUNT);
        }

        @Test
        void shouldReorderAndRenameWithEveryCallerAndOverride() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 """
                 {"symbol":"com.example.Shop#total(int, int)",
                  "parameters":[{"from":"count","name":"quantity"},{"from":"price"}]}
                 """);

            // ASSERT
            String shop = disk("Shop.java");
            assertTrue(shop.contains("int total(int quantity, int price) {"), shop);
            assertTrue(shop.contains("return price * quantity;"), shop);
            assertTrue(shop.contains("return total(4, 3);"), shop);
            String discount = disk("Discount.java");
            assertTrue(discount.contains("int total(int quantity, int price) {"), discount);
        }

        @Test
        void shouldRemoveAParameter() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Shop#log\",\"parameters\":[{\"from\":\"message\"}]}");

            // ASSERT
            String shop = disk("Shop.java");
            assertTrue(shop.contains("void log(String message) {"), shop);
            assertTrue(shop.contains("log(\"order\");"), shop);
        }

        @Test
        void shouldPassTheDefaultOfAnAddedParameterAtEveryCall() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 """
                 {"symbol":"com.example.Shop#total(int, int)",
                  "parameters":[{"from":"price"},{"from":"count"},
                                {"name":"locale","type":"java.util.Locale","default":"java.util.Locale.ROOT"}]}
                 """);

            // ASSERT
            String shop = disk("Shop.java");
            assertTrue(shop.contains("int total(int price, int count, Locale locale) {"), shop);
            assertTrue(shop.contains("import java.util.Locale;"), shop);
            assertTrue(shop.contains("return total(3, 4, java.util.Locale.ROOT);"), shop);
            assertTrue(disk("Discount.java").contains("int total(int price, int count, Locale locale) {"),
                       disk("Discount.java"));
        }

        @Test
        void shouldChangeTheReturnType() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Shop#size\",\"returnType\":\"long\"}");

            // ASSERT
            assertTrue(disk("Shop.java").contains("long size() {"), disk("Shop.java"));
        }

        @Test
        void shouldPassOnEclipsesRefusalOfAReturnTypeACallerCannotTake() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ChangeSignatureTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Shop#total(int, int)\",\"returnType\":\"long\","
                                                                                       + "\"acceptWarnings\":true}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("cannot convert from long to int"), failure.getMessage());
            assertEquals(SHOP, disk("Shop.java"));
        }

        @Test
        void shouldChangeTheVisibility() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 "{\"symbol\":\"com.example.Shop#log\",\"visibility\":\"private\"}");

            // ASSERT
            assertTrue(disk("Shop.java").contains("private void log(String message, int level) {"),
                       disk("Shop.java"));
        }

        @Test
        void shouldLeaveADeprecatedDelegate() throws ToolFailure, IOException {
            // ACT
            call(new ChangeSignatureTool(EditToolsTest.this.environment),
                 """
                 {"symbol":"com.example.Shop#log","keepDelegate":true,
                  "parameters":[{"from":"message"}]}
                 """);

            // ASSERT
            String shop = disk("Shop.java");
            assertTrue(shop.contains("void log(String message) {"), shop);
            assertTrue(shop.contains("void log(String message, int level) {"), shop);
            assertTrue(shop.contains("@deprecated"), shop);
            assertTrue(shop.contains("log(message);"), shop);
        }

        @Test
        void shouldPreviewWithoutChangingAnything() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(new ChangeSignatureTool(EditToolsTest.this.environment),
                                           "{\"symbol\":\"com.example.Shop#log\",\"parameters\":[{\"from\":\"message\"}],"
                                                                                                    + "\"preview\":true}");

            // ASSERT
            assertTrue(diff(result, "Shop.java").contains("+        log(\"order\");"), result.toString());
            assertEquals(SHOP, disk("Shop.java"));
        }

        @Test
        void shouldRefuseAnUnknownParameter() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ChangeSignatureTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Shop#log\",\"parameters\":[{\"from\":\"text\"}]}"));

            // ASSERT
            assertEquals("log has no parameter text. Its parameters are message, level.", failure.getMessage());
            assertEquals(SHOP, disk("Shop.java"));
        }

        @Test
        void shouldRefuseACallThatChangesNothing() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ChangeSignatureTool(EditToolsTest.this.environment),
                                        """
                                        {"symbol":"com.example.Shop#log",
                                         "parameters":[{"from":"message"},{"from":"level","name":"level"}]}
                                        """));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("The call changes nothing"), failure.getMessage());
        }

        @Test
        void shouldRefuseAReturnTypeForAConstructor() throws CoreException {
            // ARRANGE
            project().write("com/example/Box.java", "package com.example;\n\nclass Box {\n\n    Box(int size) {\n    }\n}\n");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ChangeSignatureTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Box#Box(int)\",\"returnType\":\"int\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("constructor, which has no return type"), failure.getMessage());
        }

        @Test
        void shouldPassOnEclipsesRefusalOfAnOverridingMethod() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ChangeSignatureTool(EditToolsTest.this.environment),
                                        "{\"symbol\":\"com.example.Discount#total(int, int)\",\"visibility\":\"public\"}"));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("Eclipse refuses the change of signature"), failure.getMessage());
            assertTrue(failure.getMessage().contains("com.example.Shop"), failure.getMessage());
            assertEquals(DISCOUNT, disk("Discount.java"));
        }
    }

    @Nested
    class Extract {

        private static final String PRICES = """
            package com.example;

            class Prices {

                int net(int price, int count) {
                    int gross = price * count + 7;
                    int tax = gross / 5;
                    return gross - tax + price * count;
                }

                int other(int a) {
                    return a * 7;
                }
            }
            """;

        private static final String PATH = "/edit-tools/src/com/example/Prices.java";

        @BeforeEach
        void writePrices() throws CoreException {
            project().write("com/example/Prices.java", PRICES);
        }

        private JsonObject extract(String arguments) throws ToolFailure {
            return structured(new ExtractCodeTool(EditToolsTest.this.environment),
                              "{\"path\":\"%s\",%s}".formatted(PATH, arguments));
        }

        @Test
        void shouldExtractAMethodAndReplaceOnlyTheNamedCode() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\",\"kind\":\"method\",\"name\":\"subtotal\"");

            // ASSERT
            String prices = disk("Prices.java");
            assertTrue(prices.contains("int gross = subtotal(price, count) + 7;"), prices);
            assertTrue(prices.contains("return gross - tax + price * count;"), prices);
            assertTrue(prices.contains("private int subtotal(int price, int count) {"), prices);
        }

        @Test
        void shouldReplaceTheDuplicatesOfAMethodWhenAsked() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\",\"kind\":\"method\","
                    + "\"name\":\"subtotal\",\"replaceAll\":true,\"visibility\":\"protected\"");

            // ASSERT
            String prices = disk("Prices.java");
            assertTrue(prices.contains("return gross - tax + subtotal(price, count);"), prices);
            assertTrue(prices.contains("protected int subtotal(int price, int count) {"), prices);
        }

        @Test
        void shouldExtractAVariableAndReplaceOnlyTheNamedCode() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\",\"kind\":\"variable\",\"name\":\"subtotal\"");

            // ASSERT
            String prices = disk("Prices.java");
            assertTrue(prices.contains("int subtotal = price * count;"), prices);
            assertTrue(prices.contains("int gross = subtotal + 7;"), prices);
            assertTrue(prices.contains("return gross - tax + price * count;"), prices);
        }

        @Test
        void shouldReplaceEveryOccurrenceOfAVariableWhenAsked() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\",\"kind\":\"variable\","
                    + "\"name\":\"subtotal\",\"replaceAll\":true");

            // ASSERT
            assertTrue(disk("Prices.java").contains("return gross - tax + subtotal;"), disk("Prices.java"));
        }

        @Test
        void shouldExtractAConstantWithItsVisibility() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"7\",\"kind\":\"constant\",\"name\":\"MARKUP\","
                    + "\"visibility\":\"public\"");

            // ASSERT
            String prices = disk("Prices.java");
            assertTrue(prices.contains("public static final int MARKUP = 7;"), prices);
            assertTrue(prices.contains("int gross = price * count + MARKUP;"), prices);
            assertTrue(prices.contains("return a * 7;"), prices);
        }

        @Test
        void shouldReplaceEveryOccurrenceOfAConstantWhenAsked() throws ToolFailure, IOException {
            // ACT
            extract("\"startLine\":6,\"endLine\":6,\"text\":\"7\",\"kind\":\"constant\",\"name\":\"MARKUP\","
                    + "\"replaceAll\":true");

            // ASSERT
            String prices = disk("Prices.java");
            assertTrue(prices.contains("private static final int MARKUP = 7;"), prices);
            assertTrue(prices.contains("return a * MARKUP;"), prices);
        }

        @Test
        void shouldPreviewWithoutChangingAnything() throws ToolFailure, IOException {
            // ACT
            JsonObject result = extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\","
                                        + "\"kind\":\"variable\",\"name\":\"subtotal\",\"preview\":true");

            // ASSERT
            // Eclipse indents what it writes with the project's formatter, which uses tabs by default
            assertTrue(diff(result, "Prices.java").contains("+\t\tint gross = subtotal + 7;"), result.toString());
            assertEquals(PRICES, disk("Prices.java"));
        }

        @Test
        void shouldPassOnEclipsesRefusalOfHalfAStatement() throws IOException {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> extract("\"startLine\":6,\"endLine\":7,\"text\":\"+ 7; int tax\","
                                           + "\"kind\":\"method\",\"name\":\"half\",\"acceptWarnings\":true"));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("Eclipse refuses the extraction:"), failure.getMessage());
            assertEquals(PRICES, disk("Prices.java"));
        }

        @Test
        void shouldRefuseStaleLinesWithTheLinesAsTheyAre() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> extract("\"startLine\":7,\"endLine\":7,\"text\":\"price * count + 7\","
                                           + "\"kind\":\"variable\",\"name\":\"gross2\""));

            // ASSERT
            assertTrue(failure.getMessage().contains("7:         int tax = gross / 5;"), failure.getMessage());
        }

        @Test
        void shouldRefuseAVisibilityForAVariable() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> extract("\"startLine\":6,\"endLine\":6,\"text\":\"price * count\","
                                           + "\"kind\":\"variable\",\"name\":\"subtotal\",\"visibility\":\"public\""));

            // ASSERT
            assertTrue(failure.getMessage().contains("visibility does not apply"), failure.getMessage());
        }
    }

    @Nested
    class CreateType {

        @Test
        void shouldCreateAClassWithItsImports() throws ToolFailure, IOException {
            // ACT
            call(tool(),
                 "{\"name\":\"com.example.Fresh\",\"kind\":\"class\",\"path\":\"/edit-tools\","
                         + "\"interfaces\":[\"java.io.Serializable\"]}");

            // ASSERT
            String text = disk("Fresh.java");
            assertTrue(text.startsWith("package com.example;"), text);
            assertTrue(text.contains("import java.io.Serializable;"), text);
            assertTrue(text.contains("public class Fresh implements Serializable {"), text);
            assertFalse(text.contains("/**"), text);
        }

        @Test
        void shouldCreateARecordInAMissingPackage() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(tool(), "{\"name\":\"com.fresh.Point\",\"kind\":\"record\",\"path\":\"/edit-tools\"}");

            // ASSERT
            assertTrue(diskAt("com/fresh/Point.java").contains("public record Point() {"), result.toString());
        }

        @Test
        void shouldRefuseAPackageNamedLikeAnExistingType() throws ToolFailure {
            // ARRANGE
            call(tool(), "{\"name\":\"com.example.Outer\",\"kind\":\"class\",\"path\":\"/edit-tools\"}");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"name\":\"com.example.Outer.Inner\",\"kind\":\"class\",\"path\":\"/edit-tools\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("com.example.Outer is a type"), failure.getMessage());
            assertFalse(project().project().getFolder("src/com/example/Outer").exists());
        }

        @Test
        void shouldAddTheTypeCommentWhenTheProjectAsksForComments() throws ToolFailure, IOException, BackingStoreException {
            // ARRANGE
            IEclipsePreferences preferences = new ProjectScope(project().project()).getNode("org.eclipse.jdt.ui");
            preferences.put("org.eclipse.jdt.ui.javadoc", "true");
            preferences.flush();

            // ACT
            call(tool(), "{\"name\":\"com.example.Commented\",\"kind\":\"interface\",\"path\":\"/edit-tools\"}");

            // ASSERT
            String text = disk("Commented.java");
            assertTrue(text.indexOf("/**") < text.indexOf("public interface Commented"), text);
        }

        @Test
        void shouldRefuseAnExistingType() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"name\":\"com.example.Greeter\",\"kind\":\"class\",\"path\":\"/edit-tools\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("exists already"), failure.getMessage());
        }

        @Test
        void shouldListTheSourceFoldersWhenThePathNamesNone() throws CoreException {
            // ARRANGE
            IFolder second = project().project().getFolder("src2");
            second.create(true, true, new NullProgressMonitor());
            IJavaProject javaProject = project().javaProject();
            List<IClasspathEntry> classpath = new ArrayList<>(List.of(javaProject.getRawClasspath()));
            classpath.add(JavaCore.newSourceEntry(second.getFullPath()));
            javaProject.setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"name\":\"com.example.Where\",\"kind\":\"class\",\"path\":\"/edit-tools\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("/edit-tools/src2"), failure.getMessage());
        }

        @Test
        void shouldOnlyShowTheFileInAPreview() throws ToolFailure {
            // ACT
            JsonObject result = structured(tool(),
                                           "{\"name\":\"com.example.Later\",\"kind\":\"enum\",\"path\":\"/edit-tools\","
                                                   + "\"preview\":true}");

            // ASSERT
            assertFalse(file("Later.java").exists());
            assertTrue(diff(result, "Later.java").contains("+public enum Later {"), result.toString());
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException {
            // ARRANGE
            call(tool(), "{\"name\":\"com.example.Gone\",\"kind\":\"class\",\"path\":\"/edit-tools\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertFalse(file("Gone.java").exists());
        }

        @Test
        void shouldRemoveTheParentPackagesItCreatedOnUndo() throws ToolFailure, CoreException {
            // ARRANGE
            call(tool(), "{\"name\":\"com.example.deep.nested.Gone\",\"kind\":\"class\",\"path\":\"/edit-tools\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertFalse(project().project().getFolder("src/com/example/deep").exists());
            assertTrue(project().project().getFolder("src/com/example").exists());
        }

        @Test
        void shouldRefuseModifiersThatExcludeEachOther() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"name\":\"com.example.Both\",\"kind\":\"class\",\"path\":\"/edit-tools\","
                                                                  + "\"modifiers\":[\"public\",\"abstract\",\"final\"]}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("abstract and final exclude each other"), failure.getMessage());
            assertFalse(file("Both.java").exists());
        }

        private CreateTypeTool tool() {
            return new CreateTypeTool(EditToolsTest.this.environment);
        }
    }

    @Nested
    class SourceActions {

        private static final String TASK = """
            package com.example;

            public abstract class Task implements Runnable {

                private String name;

                private int priority;

                public abstract int cost();
            }
            """;

        private static final String CHORE = """
            package com.example;

            public class Chore extends Task {
            }
            """;

        private static final String POINT = """
            package com.example;

            public record Point(int x, int y) {
            }
            """;

        private static final String RANK = """
            package com.example;

            public class Rank implements Comparable<Rank> {
            }
            """;

        private static final String PAIR = """
            package com.example;

            public class Pair {

                int left, right;

                void run() {
                }
            }
            """;

        @BeforeEach
        void writeTypes() throws CoreException {
            project().write("com/example/Task.java", TASK);
            project().write("com/example/Chore.java", CHORE);
            project().write("com/example/Point.java", POINT);
            project().write("com/example/Rank.java", RANK);
            project().write("com/example/Pair.java", PAIR);
        }

        @Test
        void shouldOverrideAMethodNamedByTheErasureOfItsDeclaration() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"symbol\":\"com.example.Rank\",\"action\":\"override\",\"methods\":[\"compareTo(Object)\"]}");

            // ASSERT
            String text = disk("Rank.java");
            assertTrue(text.contains("public int compareTo(Rank "), text);
        }

        @Test
        void shouldNameTheOverridableMethodsOfThatNameWhenNoneMatches() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"symbol\":\"com.example.Rank\",\"action\":\"override\","
                                                                  + "\"methods\":[\"compareTo(String)\"]}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("It can override compareTo(Rank)."), failure.getMessage());
        }

        @Test
        void shouldInsertAfterTheWholeDeclarationOfAField() throws ToolFailure, IOException {
            // ACT
            call(tool(),
                 "{\"symbol\":\"com.example.Pair\",\"action\":\"accessors\",\"fields\":[\"left\"],\"setters\":false,"
                         + "\"after\":\"left\"}");

            // ASSERT
            String text = disk("Pair.java");
            int getter = text.indexOf("int getLeft()");
            assertTrue(getter > text.indexOf("int left, right;"), text);
            assertTrue(getter < text.indexOf("void run()"), text);
        }

        @Test
        void shouldRefuseWhenTheFileHasUnsavedChanges() throws IOException {
            // ARRANGE
            editWithoutSaving("Task.java");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"symbol\":\"com.example.Task\",\"action\":\"toString\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Task.java"), failure.getMessage());
            assertEquals(TASK, disk("Task.java"));
        }

        @Test
        void shouldGenerateGettersAndSettersForTwoFields() throws ToolFailure, IOException {
            // ACT
            ToolResult result =
                call(tool(), "{\"symbol\":\"com.example.Task\",\"action\":\"accessors\",\"fields\":[\"name\",\"priority\"]}");

            // ASSERT
            String text = disk("Task.java");
            assertTrue(text.contains("public String getName() {"), text);
            assertTrue(text.contains("public void setPriority(int priority) {"), text);
            assertTrue(result.text().contains("getName(), setName(String)"), result.text());
        }

        @Test
        void shouldGenerateAConstructorFromFields() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"symbol\":\"com.example.Task\",\"action\":\"constructor\",\"fields\":[\"name\",\"priority\"]}");

            // ASSERT
            String text = disk("Task.java");
            assertTrue(text.contains("public Task(String name, int priority) {"), text);
        }

        @Test
        void shouldGenerateToStringForARecordThatDeclaresNone() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"symbol\":\"com.example.Point\",\"action\":\"toString\"}");

            // ASSERT
            String text = disk("Point.java");
            assertTrue(text.contains("public String toString() {"), text);
        }

        @Test
        void shouldRefuseEqualsAndHashCodeThatExistUnlessReplaced() throws ToolFailure, IOException {
            // ARRANGE
            String arguments = "{\"symbol\":\"com.example.Task\",\"action\":\"equalsHashCode\",\"fields\":[\"name\"]";
            call(tool(), arguments + "}");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> call(tool(), arguments + "}"));
            call(tool(), "{\"symbol\":\"com.example.Task\",\"action\":\"equalsHashCode\",\"fields\":[\"name\",\"priority\"],"
                         + "\"replace\":true}");

            // ASSERT
            assertTrue(failure.getMessage().contains("equals(Object), hashCode() exists already"), failure.getMessage());
            String text = disk("Task.java");
            assertTrue(text.contains("priority == other.priority"), text);
            assertEquals(text.indexOf("public int hashCode()"), text.lastIndexOf("public int hashCode()"), text);
        }

        @Test
        void shouldGenerateToString() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"symbol\":\"com.example.Task\",\"action\":\"toString\"}");

            // ASSERT
            String text = disk("Task.java");
            assertTrue(text.contains("public String toString() {"), text);
            assertTrue(text.contains("Task [name="), text);
        }

        @Test
        void shouldImplementEveryAbstractMethod() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(tool(), "{\"symbol\":\"com.example.Chore\",\"action\":\"override\"}");

            // ASSERT
            String text = disk("Chore.java");
            assertTrue(text.contains("public int cost() {"), text);
            assertTrue(text.contains("public void run() {"), text);
            assertFalse(result.has("errors"), result.toString());
        }

        @Test
        void shouldRefuseEqualsAndHashCodeForARecord() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"symbol\":\"com.example.Point\",\"action\":\"equalsHashCode\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("is a record"), failure.getMessage());
        }

        @Test
        void shouldInsertAfterTheNamedMember() throws ToolFailure, IOException {
            // ACT
            call(tool(),
                 "{\"symbol\":\"com.example.Task\",\"action\":\"accessors\",\"fields\":[\"name\"],\"setters\":false,"
                         + "\"after\":\"name\"}");

            // ASSERT
            String text = disk("Task.java");
            int getter = text.indexOf("public String getName()");
            assertTrue(getter > text.indexOf("private String name;"), text);
            assertTrue(getter < text.indexOf("private int priority;"), text);
        }

        @Test
        void shouldOnlyShowTheDiffInAPreview() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(tool(),
                                           "{\"symbol\":\"com.example.Task\",\"action\":\"toString\",\"preview\":true}");

            // ASSERT
            assertEquals(TASK, disk("Task.java"));
            assertTrue(diff(result, "Task.java").contains("public String toString() {"), result.toString());
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            call(tool(), "{\"symbol\":\"com.example.Task\",\"action\":\"toString\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertEquals(TASK, disk("Task.java"));
        }

        private ApplySourceActionTool tool() {
            return new ApplySourceActionTool(EditToolsTest.this.environment);
        }
    }

    @Nested
    class CleanUp {

        private static final String CLEANABLE = """
            package com.example;

            import java.util.List;

            public class Cleanable {

                int total() {
                    int sum = 1;
                    return sum;
                }
            }
            """;

        @BeforeEach
        void writeFileAndProfile() throws CoreException, BackingStoreException {
            project().write("com/example/Cleanable.java", CLEANABLE);
            IEclipsePreferences preferences = new ProjectScope(project().project()).getNode("org.eclipse.jdt.ui");
            preferences.put("cleanup_profile", "_Finals");
            preferences.put("cleanup_settings_version", "2");
            preferences.put("cleanup.remove_unused_imports", "false");
            preferences.put("cleanup.organize_imports", "false");
            preferences.put("cleanup.make_variable_declarations_final", "true");
            preferences.put("cleanup.make_local_variable_final", "true");
            preferences.flush();
        }

        @Test
        void shouldUseTheProjectsProfile() throws ToolFailure, IOException {
            // ACT
            ToolResult result = call(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\"}");

            // ASSERT
            String text = disk("Cleanable.java");
            assertTrue(text.contains("final int sum = 1;"), text);
            assertTrue(text.contains("import java.util.List;"), text);
            assertTrue(result.text().contains("with the profile Finals"), result.text());
            assertTrue(result.text().contains("(1 file)"), result.text());
        }

        @Test
        void shouldUseANamedProfile() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\",\"profile\":\"Eclipse [built-in]\"}");

            // ASSERT
            String text = disk("Cleanable.java");
            assertFalse(text.contains("import java.util.List;"), text);
        }

        @Test
        void shouldRefuseAnUnknownProfileWithTheKnownOnes() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(),
                                                          "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\","
                                                                  + "\"profile\":\"Nobody's\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Eclipse [built-in]"), failure.getMessage());
        }

        @Test
        void shouldRefuseMoreThanTwoHundredFilesUnlessAccepted() throws CoreException, ToolFailure {
            // ARRANGE
            for (int index = 0; index < CleanUpTool.LARGE + 1; index++) {
                project().write("com/many/Many%d.java".formatted(index),
                                "package com.many;\n\nclass Many%d {\n}\n".formatted(index));
            }

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class, () -> call(tool(), "{\"path\":\"/edit-tools/src/com/many\"}"));
            ToolResult preview = call(tool(), "{\"path\":\"/edit-tools/src/com/many\",\"preview\":true}");

            // ASSERT
            assertTrue(failure.getMessage().contains("holds 201 Java files"), failure.getMessage());
            assertTrue(preview.text().contains("would run on 201 files"), preview.text());
        }

        @Test
        void shouldOnlyShowTheDiffInAPreview() throws ToolFailure, IOException {
            // ACT
            JsonObject result =
                structured(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\",\"preview\":true}");

            // ASSERT
            assertEquals(CLEANABLE, disk("Cleanable.java"));
            assertTrue(diff(result, "Cleanable.java").contains("final int sum = 1;"), result.toString());
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            call(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertEquals(CLEANABLE, disk("Cleanable.java"));
        }

        @Test
        void shouldUseAProfileByNameThatOnlyTheProjectKeeps() throws ToolFailure, IOException {
            // ACT
            call(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\",\"profile\":\"Finals\"}");

            // ASSERT
            String text = disk("Cleanable.java");
            assertTrue(text.contains("final int sum = 1;"), text);
        }

        @Test
        void shouldPreviewTheDiffThatTheRunMakes() throws ToolFailure {
            // ARRANGE
            String arguments = "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\",\"profile\":\"Eclipse [built-in]\"%s}";
            JsonObject preview = structured(tool(), arguments.formatted(",\"preview\":true"));

            // ACT
            JsonObject run = structured(tool(), arguments.formatted(""));

            // ASSERT
            assertEquals(diff(preview, "Cleanable.java"), diff(run, "Cleanable.java"));
        }

        @Test
        void shouldRefuseWhenTheFileHasUnsavedChanges() throws IOException {
            // ARRANGE
            editWithoutSaving("Cleanable.java");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> call(tool(), "{\"path\":\"/edit-tools/src/com/example/Cleanable.java\"}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Cleanable.java"), failure.getMessage());
            assertEquals(CLEANABLE, disk("Cleanable.java"));
        }

        private CleanUpTool tool() {
            return new CleanUpTool(EditToolsTest.this.environment);
        }
    }

    @Nested
    class OrganizeImports {

        @Test
        void shouldReportAnAmbiguousName() throws ToolFailure, IOException {
            // ACT
            JsonObject result = structured(new OrganizeImportsTool(EditToolsTest.this.environment),
                                           "{\"path\":\"/edit-tools/src/com/example/Imports.java\"}");

            // ASSERT
            assertTrue(result.toString().contains("Date could be"), result.toString());
            assertFalse(disk("Imports.java").contains("import java.util.Set;"));
        }

        @Test
        void shouldUseTheChosenImport() throws ToolFailure, IOException {
            // ACT
            call(new OrganizeImportsTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Imports.java\",\"imports\":[\"java.util.Date\"]}");

            // ASSERT
            assertTrue(disk("Imports.java").contains("import java.util.Date;"));
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            call(new OrganizeImportsTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Imports.java\",\"imports\":[\"java.util.Date\"]}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertEquals(IMPORTS, disk("Imports.java"));
        }

        @Test
        void shouldRefuseWhenTheFileHasUnsavedChanges() throws IOException {
            // ARRANGE
            editWithoutSaving("Imports.java");

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new OrganizeImportsTool(EditToolsTest.this.environment),
                                        "{\"path\":\"/edit-tools/src/com/example/Imports.java\",\"imports\":[\"java.util.Date\"]}"));

            // ASSERT
            assertTrue(failure.getMessage().contains("Imports.java"), failure.getMessage());
            assertEquals(IMPORTS, disk("Imports.java"));
        }
    }

    @Nested
    class Format {

        @Test
        void shouldFormatAFile() throws ToolFailure, IOException {
            // ACT
            call(new FormatCodeTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Messy.java\"}");

            // ASSERT
            String formatted = disk("Messy.java");
            assertTrue(formatted.contains("\tint x;\n"), formatted);
            assertTrue(formatted.contains("\tvoid m() {\n"), formatted);
        }

        @Test
        void shouldFormatOnlyTheGivenLines() throws ToolFailure, IOException {
            // ACT
            call(new FormatCodeTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Messy.java\",\"startLine\":3,\"endLine\":3}");

            // ASSERT
            String formatted = disk("Messy.java");
            assertTrue(formatted.contains("int x;"), formatted);
            assertTrue(formatted.contains("void m( ){ x=1; }"), formatted);
        }

        @Test
        void shouldBeUndoable() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            call(new FormatCodeTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/Messy.java\"}");

            // ACT
            RefactoringCore.getUndoManager().performUndo(null, new NullProgressMonitor());

            // ASSERT
            assertEquals(MESSY, disk("Messy.java"));
        }
    }

    @Nested
    class QuickFix {

        @Test
        void shouldApplyAndSaveAFix() throws ToolFailure, IOException {
            // ARRANGE
            JsonObject fix = importFix();

            // ACT
            JsonObject result =
                structured(new ApplyQuickFixTool(EditToolsTest.this.environment),
                           "{\"markerId\":%d,\"index\":%d,\"label\":%s}".formatted(fix.get("markerId").getAsLong(),
                                                                                   fix.get("index").getAsInt(),
                                                                                   fix.get("label")));

            // ASSERT
            assertTrue(disk("MissingImport.java").contains("import java.util.ArrayList;"), result.toString());
            assertFalse(Edits.isDirty(file("MissingImport.java")));
        }

        @Test
        void shouldBeUndoableInItsEditor() throws ToolFailure {
            // ARRANGE
            JsonObject fix = importFix();
            apply(fix);

            // ACT
            String text = onUi(() -> {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                ITextEditor editor = (ITextEditor) page.findEditor(new FileEditorInput(file("MissingImport.java")));
                ITextOperationTarget target = editor.getAdapter(ITextOperationTarget.class);
                target.doOperation(ITextOperationTarget.UNDO);
                return editor.getDocumentProvider().getDocument(editor.getEditorInput()).get();
            });

            // ASSERT
            assertEquals(MISSING_IMPORT, text);
        }

        @Test
        void shouldRefuseWhileAnyEditorHasUnsavedChanges() throws ToolFailure, IOException {
            // ARRANGE
            JsonObject fix = importFix();
            editWithoutSaving("App.java");

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> apply(fix));

            // ASSERT
            assertTrue(failure.getMessage().contains("App.java"), failure.getMessage());
            assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
            assertEquals(MISSING_IMPORT, disk("MissingImport.java"));
        }

        @Test
        void shouldRequireTheLabel() throws ToolFailure {
            // ARRANGE
            JsonObject fix = importFix();

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ApplyQuickFixTool(EditToolsTest.this.environment),
                                        "{\"markerId\":%d,\"index\":%d}".formatted(fix.get("markerId").getAsLong(),
                                                                                   fix.get("index").getAsInt())));

            // ASSERT
            assertTrue(failure.getMessage().contains("label"), failure.getMessage());
        }

        @Test
        void shouldShowTheChangeOfAnotherFile() throws ToolFailure, CoreException, IOException {
            // ARRANGE
            TestJavaProject current = EditToolsTest.this.project;
            if (current == null) {
                throw new IllegalStateException("No project");
            }
            current.write("com/example/Caller.java", CALLER);
            JsonObject fix = fix("Caller.java", "Create method 'missing()'");

            // ACT
            JsonObject result = apply(fix);

            // ASSERT
            assertTrue(disk("Greeter.java").contains("missing()"), disk("Greeter.java"));
            assertTrue(diff(result, "Greeter.java").contains("missing()"), result.toString());
            assertFalse(Edits.isDirty(file("Greeter.java")));
        }

        @Test
        void shouldRefuseAChangedLabel() throws ToolFailure {
            // ARRANGE
            JsonObject fix = importFix();

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> call(new ApplyQuickFixTool(EditToolsTest.this.environment),
                                        "{\"markerId\":%d,\"index\":%d,\"label\":\"Something else\"}".formatted(fix.get("markerId")
                                                                                                                   .getAsLong(),
                                                                                                                fix.get("index")
                                                                                                                   .getAsInt())));

            // ASSERT
            assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
        }

        private JsonObject apply(JsonObject fix) throws ToolFailure {
            return structured(new ApplyQuickFixTool(EditToolsTest.this.environment),
                              "{\"markerId\":%d,\"index\":%d,\"label\":%s}".formatted(fix.get("markerId").getAsLong(),
                                                                                      fix.get("index").getAsInt(),
                                                                                      fix.get("label")));
        }

        /// The import fix for MissingImport.java, with its marker id.
        private JsonObject importFix() throws ToolFailure {
            return fix("MissingImport.java", "Import 'ArrayList'");
        }

        /// The fix whose label contains `label` for the first error of the file, with its marker id.
        private JsonObject fix(String fileName, String label) throws ToolFailure {
            JsonObject problems =
                structured(new GetProblemsTool(EditToolsTest.this.environment),
                           "{\"path\":\"/edit-tools/src/com/example/%s\",\"severity\":\"error\"}".formatted(fileName));
            long markerId = problems.getAsJsonArray("problems").get(0).getAsJsonObject().get("markerId").getAsLong();
            JsonObject fixes = structured(new GetQuickFixesTool(EditToolsTest.this.environment),
                                          "{\"markerId\":%d}".formatted(markerId));
            for (JsonElement element : fixes.getAsJsonArray("fixes")) {
                JsonObject fix = element.getAsJsonObject();
                if (fix.get("label").getAsString().contains(label)) {
                    fix.addProperty("markerId", markerId);
                    return fix;
                }
            }
            throw new AssertionError("No fix \"" + label + "\" in " + fixes);
        }
    }

    @Nested
    class OpenInEditor {

        @Test
        void shouldPutTheCursorOnTheLine() throws ToolFailure {
            // ACT
            call(new OpenInEditorTool(EditToolsTest.this.environment),
                 "{\"path\":\"/edit-tools/src/com/example/App.java\",\"line\":6,\"column\":9}");

            // ASSERT
            String where = onUi(() -> {
                IEditorPart part =
                    PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getActiveEditor();
                ITextEditor editor = (ITextEditor) part;
                ITextSelection selection = (ITextSelection) editor.getSelectionProvider().getSelection();
                IFile file = ResourceUtil.getFile(part.getEditorInput());
                return file.getName() + ":" + (selection.getStartLine() + 1) + ":" + selection.getOffset();
            });
            assertEquals("App.java:6:" + (APP.indexOf("        return new Greeter()") + 8), where);
        }
    }

    private TestJavaProject project() {
        TestJavaProject current = this.project;
        if (current == null) {
            throw new IllegalStateException("No project");
        }
        return current;
    }

    private IFile file(String name) {
        return project().project().getFile("src/com/example/" + name);
    }

    private String disk(String name) throws IOException {
        Path location = file(name).getLocation().toPath();
        return Files.readString(location, StandardCharsets.UTF_8);
    }

    /// A file below `src`, such as `com/other/Greeter.java`.
    private String diskAt(String relativePath) throws IOException {
        Path location = project().project().getFile("src/" + relativePath).getLocation().toPath();
        return Files.readString(location, StandardCharsets.UTF_8);
    }

    /// Opens the file in an editor and types into it without saving.
    private void editWithoutSaving(String name) {
        IFile target = file(name);
        onUi(() -> {
            try {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                ITextEditor editor = (ITextEditor) IDE.openEditor(page, target);
                IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
                document.replace(0, 0, "// typing\n");
                return Boolean.TRUE;
            }
            catch (PartInitException | BadLocationException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(Edits.isDirty(target));
    }

    private static String diff(JsonObject result, String fileName) {
        for (JsonElement element : result.getAsJsonArray("files")) {
            JsonObject file = element.getAsJsonObject();
            if (file.get("path").getAsString().endsWith("/" + fileName)) {
                return file.get("diff").getAsString();
            }
        }
        throw new AssertionError("No diff of " + fileName + " in " + result);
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

    private static <T> T onUi(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        PlatformUI.getWorkbench().getDisplay().syncExec(() -> result.set(action.get()));
        return result.get();
    }
}
