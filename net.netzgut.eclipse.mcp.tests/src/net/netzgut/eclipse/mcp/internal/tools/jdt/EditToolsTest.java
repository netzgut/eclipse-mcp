package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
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
