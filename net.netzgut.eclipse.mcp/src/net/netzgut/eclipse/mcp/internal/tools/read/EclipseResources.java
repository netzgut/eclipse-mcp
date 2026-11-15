package net.netzgut.eclipse.mcp.internal.tools.read;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// The read-only state offered as MCP resources. Each one mirrors a read tool and returns its
/// structured content.
///
/// - `eclipse://editor/active` and `eclipse://editor/selection` mirror `get_editor_context`.
/// - `eclipse://problems/{project}` mirrors `get_problems` for one project. The name
///   is percent-decoded.
@NullMarked
public final class EclipseResources implements ResourceCatalog {

    static final String EDITOR_ACTIVE    = "eclipse://editor/active";
    static final String EDITOR_SELECTION = "eclipse://editor/selection";
    static final String PROBLEMS_PREFIX  = "eclipse://problems/";

    private static final String JSON = "application/json";

    private final Tool editorContext;
    private final Tool problems;

    public EclipseResources(Tool editorContext, Tool problems) {
        this.editorContext = editorContext;
        this.problems = problems;
    }

    @Override
    public List<Resource> resources() {
        return List.of(new Resource(EDITOR_ACTIVE,
                                    "active-editor",
                                    "The active editor: file, caret and selection, plus open and unsaved files",
                                    JSON),
                       new Resource(EDITOR_SELECTION, //
                                    "selection",
                                    "The selected text in the active editor",
                                    JSON));
    }

    @Override
    public List<Template> templates() {
        return List.of(new Template(PROBLEMS_PREFIX + "{project}",
                                    "problems",
                                    "Errors and warnings of a project, after refreshing and building",
                                    JSON));
    }

    @Override
    public @Nullable Contents read(String uri) {
        if (uri.equals(EDITOR_ACTIVE)) {
            return contents(uri, call(this.editorContext, new JsonObject()));
        }

        if (uri.equals(EDITOR_SELECTION)) {
            JsonElement state = call(this.editorContext, new JsonObject());
            JsonElement selection = null;
            if (state instanceof JsonObject object && object.get("active") instanceof JsonObject active) {
                selection = active.get("selection");
            }

            return contents(uri, selection);
        }

        if (uri.startsWith(PROBLEMS_PREFIX)) {
            String encoded = uri.substring(PROBLEMS_PREFIX.length());
            String project = encoded.contains("/") ? null : percentDecode(encoded);
            if (project == null || project.isEmpty() || project.contains("/")) {
                return null;
            }

            JsonObject arguments = new JsonObject();
            arguments.addProperty("path", "/" + project);
            JsonElement result = call(this.problems, arguments);
            if (result == null) {
                return null;
            }

            return contents(uri, result);
        }

        return null;
    }

    /// The text with each `%XX` sequence decoded as UTF-8, as a URI template fills a variable. A
    /// `+` stays. Absent for a broken sequence or bytes that are not UTF-8.
    static @Nullable String percentDecode(String text) {
        if (text.indexOf('%') < 0) {
            return text;
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int start = 0;
        while (start < text.length()) {
            int percent = text.indexOf('%', start);
            if (percent < 0) {
                percent = text.length();
            }

            bytes.writeBytes(text.substring(start, percent).getBytes(StandardCharsets.UTF_8));
            if (percent == text.length()) {
                break;
            }

            if (percent + 2 >= text.length()) {
                return null;
            }

            int high = Character.digit(text.charAt(percent + 1), 16);
            int low = Character.digit(text.charAt(percent + 2), 16);
            if (high < 0 || low < 0) {
                return null;
            }

            bytes.write(high * 16 + low);
            start = percent + 3;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder() //
                                         .onMalformedInput(CodingErrorAction.REPORT)
                                         .onUnmappableCharacter(CodingErrorAction.REPORT)
                                         .decode(ByteBuffer.wrap(bytes.toByteArray())) //
                                         .toString();
        }
        catch (CharacterCodingException _) {
            return null;
        }
    }

    /// The structured content of a tool call, absent when the tool fails.
    private static @Nullable JsonElement call(Tool tool, //
                                              JsonObject arguments) {
        RequestMeta meta = new RequestMeta(Protocol.VERSION, //
                                           new JsonObject(),
                                           null,
                                           null);
        CallContext context = CallContext.of(meta, //
                                             _ -> {
                                             },
                                             () -> false);
        try {
            ToolResult result = tool.call(arguments, context);
            if (result.isError()) {
                return null;
            }

            return result.structuredContent();
        }
        catch (ToolFailure _) {
            return null;
        }
    }

    private static Contents contents(String uri, //
                                     @Nullable JsonElement json) {
        String text = "null";
        if (json != null) {
            text = json.toString();
        }

        return new Contents(uri, //
                            JSON,
                            text);
    }
}
