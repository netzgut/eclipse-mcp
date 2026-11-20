package net.netzgut.eclipse.mcp.internal.tools.read;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.ResourceUtil;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Ui;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Json;

/// `get_editor_context`: what the user is looking at: active editor, caret, selection, open and unsaved files.
@NullMarked
public final class GetEditorContextTool extends BaseTool {

    /// The longest selection text returned. Longer selections are cut and say so.
    static final int MAX_SELECTION_CHARS = 4000;

    /// The active text editor, read on the UI thread. Lines and columns are 1-based.
    record Active(@Nullable String hostPath,
                  String title,
                  int caretLine,
                  int caretColumn,
                  @Nullable Selection selection) {
    }

    /// A non-empty selection.
    record Selection(int startLine, int startColumn, int endLine, int endColumn, String text) {
    }

    /// The editor state, read on the UI thread.
    record State(@Nullable Active active, List<String> openHostPaths) {
    }

    private static final String NAME  = "get_editor_context";
    private static final String TITLE = "Get Editor Context";

    private static final String DESCRIPTION =
        "Shows what the user is looking at in Eclipse: the active editor's file, caret position and "
                                              + "selected text, the open editors and the files with unsaved changes. Lines are 1-based. A column is the "
                                              + "1-based character index in the line; a tab counts as one.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {}, "additionalProperties": false}
                                               """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "active": {"type": "object"},
                                  "openEditors": {"type": "array", "items": {"type": "string"}},
                                  "unsavedFiles": {"type": "array", "items": {"type": "string"}}},
                                "required": ["openEditors", "unsavedFiles"]}
                               """).getAsJsonObject();

    private final Environment environment;

    public GetEditorContextTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        State state = Ui.call(GetEditorContextTool::readState, Ui.DEFAULT_WAIT);
        PathContext paths = this.environment.paths();
        JsonObject json = json(state, paths);
        return ToolResult.of(text(json, paths.note()), json);
    }

    /// The editor state as structured content, with paths in the best known form.
    static JsonObject json(State state, //
                           PathContext paths) {
        JsonObject json = new JsonObject();
        Active active = state.active();
        if (active != null) {
            JsonObject activeJson = new JsonObject();

            String hostPath = active.hostPath();
            if (hostPath != null) {
                activeJson.addProperty("path", paths.output(hostPath));
            }

            activeJson.addProperty("title", active.title());
            activeJson.addProperty("caretLine", active.caretLine());
            activeJson.addProperty("caretColumn", active.caretColumn());

            Selection selection = active.selection();
            if (selection != null) {
                JsonObject selectionJson = new JsonObject();
                selectionJson.addProperty("startLine", selection.startLine());
                selectionJson.addProperty("startColumn", selection.startColumn());
                selectionJson.addProperty("endLine", selection.endLine());
                selectionJson.addProperty("endColumn", selection.endColumn());
                selectionJson.addProperty("text", selection.text());
                activeJson.add("selection", selectionJson);
            }

            json.add("active", activeJson);
        }

        json.add("openEditors",
                 Json.strings(state.openHostPaths() //
                                   .stream() //
                                   .map(paths::output) //
                                   .toList()));
        json.add("unsavedFiles",
                 Json.strings(UnsavedFiles.hostPaths() //
                                          .stream() //
                                          .map(paths::output) //
                                          .toList()));

        return json;
    }

    private static String text(JsonObject json, //
                               @Nullable String note) {
        List<String> lines = new ArrayList<>();
        if (json.get("active") instanceof JsonObject active) {
            String where = active.get("title").getAsString();
            if (active.has("path")) {
                where = active.get("path").getAsString();
            }

            lines.add("Active editor: %s, caret at line %d, column %d".formatted(where,
                                                                                 active.get("caretLine").getAsInt(),
                                                                                 active.get("caretColumn").getAsInt()));

            if (active.get("selection") instanceof JsonObject selection) {
                lines.add("Selection, lines %d-%d:".formatted(selection.get("startLine").getAsInt(),
                                                              selection.get("endLine").getAsInt()));
                lines.add(selection.get("text").getAsString());
            }
        }
        else {
            lines.add("No active text editor.");
        }

        lines.add("Open editors: " + joined(json.getAsJsonArray("openEditors")));
        lines.add("Unsaved: " + joined(json.getAsJsonArray("unsavedFiles")));

        if (note != null) {
            lines.add(note);
        }

        return String.join("\n", lines);
    }

    /// Reads the state of the active workbench window. Runs on the UI thread.
    static State readState() {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null) {
            IWorkbenchWindow[] windows = PlatformUI.getWorkbench().getWorkbenchWindows();
            if (windows.length == 0) {
                return new State(null, List.of());
            }

            window = windows[0];
        }

        IWorkbenchPage page = window.getActivePage();
        if (page == null) {
            return new State(null, List.of());
        }

        List<String> open = new ArrayList<>();
        for (IEditorReference reference : page.getEditorReferences()) {
            try {
                String path = hostPath(reference.getEditorInput());
                if (path != null && open.contains(path) == false) {
                    open.add(path);
                }
            }
            catch (PartInitException e) {
                // An editor that cannot restore its input has no path to report
            }
        }

        Active active = null;
        IEditorPart editor = page.getActiveEditor();
        if (editor instanceof ITextEditor textEditor) {
            active = active(textEditor);
        }

        return new State(active, open);
    }

    private static @Nullable Active active(ITextEditor editor) {
        IEditorInput input = editor.getEditorInput();
        IDocument document = editor.getDocumentProvider().getDocument(input);
        ISelection selection = editor.getSelectionProvider().getSelection();
        if (document == null || (selection instanceof ITextSelection) == false) {
            return null;
        }

        ITextSelection textSelection = (ITextSelection) selection;
        try {
            int startOffset = textSelection.getOffset();
            int endOffset = startOffset + textSelection.getLength();
            int caretLine = document.getLineOfOffset(startOffset);
            int caretColumn = startOffset - document.getLineOffset(caretLine);

            Selection selected = null;
            if (textSelection.getLength() > 0) {
                int endLine = document.getLineOfOffset(endOffset);
                int endColumn = endOffset - document.getLineOffset(endLine);
                String text = document.get(startOffset, textSelection.getLength());
                if (text.length() > MAX_SELECTION_CHARS) {
                    text = text.substring(0, MAX_SELECTION_CHARS)
                           + "\n[selection cut after "
                           + MAX_SELECTION_CHARS
                           + " characters]";
                }

                selected = new Selection(caretLine + 1, caretColumn + 1, endLine + 1, endColumn + 1, text);
            }

            return new Active(hostPath(input), //
                              editor.getTitle(),
                              caretLine + 1,
                              caretColumn + 1,
                              selected);
        }
        catch (BadLocationException _) {
            return null;
        }
    }

    private static @Nullable String hostPath(@Nullable IEditorInput input) {
        if (input == null) {
            return null;
        }

        IFile file = ResourceUtil.getFile(input);
        if (file != null) {
            IPath location = file.getLocation();
            if (location != null) {
                return location.toString();
            }
        }

        if (input instanceof IURIEditorInput uriInput) {
            URI uri = uriInput.getURI();
            if (uri != null && "file".equals(uri.getScheme())) {
                return Path.of(uri).toString();
            }
        }

        return null;
    }

    private static String joined(JsonArray paths) {
        if (paths.isEmpty()) {
            return "none";
        }

        return String.join(", ", Json.strings(paths));
    }
}
