package net.netzgut.eclipse.mcp.internal.tools.edit;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Ui;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `open_in_editor`: opens a file in the user's Eclipse and puts the cursor on a line. Changes no file.
@NullMarked
public final class OpenInEditorTool extends BaseTool {

    private static final String NAME  = "open_in_editor";
    private static final String TITLE = "Open in Editor";

    private static final String DESCRIPTION =
        "Opens a file in the user's Eclipse, in the editor Eclipse picks for it, and moves the cursor to a "
                                              + "line and column. Use it to show the user a place in the code. Changes no file.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "File; absolute client path or /project/... path"},
           "line": {"type": "integer", "minimum": 1, "description": "1-based line; default the first"},
           "column": {"type": "integer", "minimum": 1, "description": "1-based character index in the line; a tab counts as one; default the first"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {"path": {"type": "string"}, "line": {"type": "integer"},
                                "editor": {"type": "string"}}, "required": ["path", "editor"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public OpenInEditorTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.EDIT, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        String path = arguments.string("path");
        IResource resource = paths.resource(path);
        try {
            Freshness.ensureText(resource, Jobs.monitor(context, Jobs.Deadline.after(Jobs.READ_TIMEOUT)));
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot refresh %s: %s".formatted(path, e.getStatus().getMessage()));
        }
        catch (OperationCanceledException _) {
            return ToolResult.error("Cancelled.");
        }

        if (resource instanceof IFile == false || resource.exists() == false) {
            throw new ToolFailure(path + " is no file.");
        }

        IFile file = (IFile) resource;
        int line = arguments.integer("line", 0);
        int column = arguments.integer("column", 1);

        Opened opened = Ui.call(() -> open(file, line, column), Ui.DEFAULT_WAIT);
        String error = opened.error();
        if (error != null) {
            throw new ToolFailure(error);
        }

        String where = paths.output(file);
        JsonObject json = new JsonObject();
        json.addProperty("path", where);
        json.addProperty("editor", opened.editor());

        String text = "Opened %s in the %s.".formatted(where, opened.editor());
        if (opened.line() > 0) {
            json.addProperty("line", opened.line());
            text = "Opened %s at line %d in the %s.".formatted(where, opened.line(), opened.editor());
        }

        return ToolResult.of(text, //
                             json);
    }

    /// What happened on the UI thread.
    ///
    /// @param line the line the cursor is on, 0 when the editor has no lines
    /// @param error why it failed, absent on success
    private record Opened(String editor, //
                          int line,
                          @Nullable String error) {
    }

    private static Opened open(IFile file, //
                               int line,
                               int column) {
        IWorkbench workbench = PlatformUI.getWorkbench();
        IWorkbenchWindow window = workbench.getActiveWorkbenchWindow();
        if (window == null && workbench.getWorkbenchWindows().length > 0) {
            window = workbench.getWorkbenchWindows()[0];
        }

        IWorkbenchPage page = null;
        if (window != null) {
            page = window.getActivePage();
        }

        if (page == null) {
            return new Opened("", //
                              0,
                              "Eclipse has no open workbench window.");
        }

        IEditorPart part;
        try {
            part = IDE.openEditor(page, //
                                  file,
                                  true);
        }
        catch (PartInitException e) {
            return new Opened("", //
                              0,
                              "Eclipse could not open %s: %s".formatted(file.getFullPath(), e.getMessage()));
        }

        if (part == null) {
            return new Opened("", //
                              0,
                              "Eclipse opened %s outside the workbench.".formatted(file.getFullPath()));
        }

        String editor = part.getSite().getRegisteredName();
        if (part instanceof ITextEditor textEditor && line > 0) {
            return new Opened(editor, //
                              moveCursor(textEditor, line, column),
                              null);
        }

        return new Opened(editor, //
                          0,
                          null);
    }

    /// Moves the cursor to the line and column, within the document's bounds. Returns the line it is on.
    private static int moveCursor(ITextEditor editor, //
                                  int line,
                                  int column) {
        IDocument document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
        if (document == null) {
            return 0;
        }

        try {
            int target = Math.min(line, document.getNumberOfLines());
            int lineOffset = document.getLineOffset(target - 1);
            int offset = lineOffset + Math.min(column - 1, document.getLineLength(target - 1));
            editor.selectAndReveal(offset, 0);
            return target;
        }
        catch (BadLocationException _) {
            return 0;
        }
    }
}
