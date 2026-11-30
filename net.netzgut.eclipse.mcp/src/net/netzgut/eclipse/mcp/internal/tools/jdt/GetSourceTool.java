package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_source`: the source of a type or member anywhere on the classpath, by qualified name.
///
/// A top-level type returns its whole file, a nested type or a member its own range with its Javadoc. A type is paged
/// by lines. Without attached source the result is the outline of the class file.
@NullMarked
public final class GetSourceTool extends JdtTool {

    /// Lines per page of a type.
    static final int PAGE_LINES = 400;

    private static final String NAME  = "get_source";
    private static final String TITLE = "Get Source";

    private static final String DESCRIPTION =
        "Returns the source of a Java type or member anywhere on the classpath, library types included, by "
                                              + "qualified name. A top-level type returns its whole file, a nested type or a member its own "
                                              + "source with Javadoc. A type comes in pages of "
                                              + PAGE_LINES
                                              + " lines; each line starts with its line number. A library without attached source "
                                              + "returns the outline of the class file instead. To go to a symbol from where it is used, "
                                              + "use get_definition.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "symbol": {"type": "string",
                      "description": "Qualified name, such as java.util.ArrayList, java.util.List#add(Object) or com.x.Foo.Inner"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page of a type"}},
         "required": ["symbol"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "element": %s,
                                  "source": {"type": "string", "description": "The lines of this page, without line numbers; absent without source"},
                                  "startLine": {"type": "integer", "description": "Line in the file of the first line of source"},
                                  "endLine": {"type": "integer", "description": "Line in the file of the last line of source"},
                                  "totalLines": {"type": "integer", "description": "Lines of the whole type or member"},
                                  "nextCursor": {"type": "string", "description": "Pass as cursor to get the next page"},
                                  "sourceAttachment": {"type": "string", "description": "Source attachment of the library"},
                                  "outline": {"type": "array", "items": {"type": "object"},
                                              "description": "Members of the class file, without attached source"},
                                  "notes": {"type": "array", "items": {"type": "string"}},
                                  "unsavedFiles": {"type": "array", "items": {"type": "string"}}},
                                "required": ["element"]}
                               """.formatted(JavaElements.SCHEMA))
                  .getAsJsonObject();

    public GetSourceTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        if ((element instanceof IMember) == false) {
            throw new ToolFailure("get_source takes a type, method or field. %s is a %s."
                                                                                .formatted(JavaElements.qualifiedName(element),
                                                                                           JavaElements.kind(element)));
        }

        IMember member = (IMember) element;
        ITypeRoot root = JavaElements.typeRoot(member);
        JavaElements.Located located = call.locate(member);

        JsonObject json = new JsonObject();
        json.add("element", located.json());
        StringBuilder text = new StringBuilder("%s %s\n%s".formatted(located.kind(),
                                                                     located.qualifiedName(),
                                                                     located.location()));

        String attachment = sourceAttachment(member, call);
        if (attachment != null) {
            json.addProperty("sourceAttachment", attachment);
            text.append("\nSource attachment: ").append(attachment);
        }

        Source source = source(member, root, call);
        if (source == null) {
            return outline(member, root, call, text, json);
        }

        List<String> lines = lines(source.text());
        boolean whole = member instanceof IType;
        Page<String> page = whole ? Page.of(lines, call.arguments(), PAGE_LINES) : Page.all(lines);

        int first = source.firstLine() + page.offset();
        int last = first + page.items().size() - 1;
        StringBuilder numbered = new StringBuilder();
        for (int index = 0; index < page.items().size(); index++) {
            numbered.append('\n').append("%6d\t%s".formatted(first + index, page.items().get(index)));
        }

        json.addProperty("source", String.join("\n", page.items()));
        json.addProperty("startLine", first);
        json.addProperty("endLine", last);
        json.addProperty("totalLines", lines.size());
        text.append(numbered);

        String next = page.nextCursor();
        if (page.shrunk()) {
            call.note("The source is shorter than when the cursor was handed out. Call again without a cursor.");
        }
        else if (page.isPartial()) {
            String more = "";
            if (next != null) {
                json.addProperty("nextCursor", next);
                more = " Call again with cursor \"%s\" for more.".formatted(next);
            }

            text.append("\nShowing lines %d-%d of %d-%d.%s".formatted(first,
                                                                     last,
                                                                     source.firstLine(),
                                                                     source.firstLine() + lines.size() - 1,
                                                                     more));
        }

        return call.single(text.toString(), json);
    }

    /// The source of a member and the line its first line has in the file.
    private record Source(String text, int firstLine) {
    }

    /// The whole file for a top-level type, the member's own range otherwise. Absent without source.
    private static @Nullable Source source(IMember member, //
                                           @Nullable ITypeRoot root,
                                           JdtCall call) throws CoreException {
        if (root == null) {
            return null;
        }

        if (member instanceof IType type && type.getDeclaringType() == null && type.isLocal() == false
            && type.isAnonymous() == false) {
            String whole = root.getSource();
            return whole == null ? null : new Source(whole, 1);
        }

        String own = member.getSource();
        ISourceRange range = member.getSourceRange();
        if (own == null || range == null || range.getOffset() < 0) {
            return null;
        }

        return new Source(own, Math.max(call.lines().line(root, range.getOffset()), 1));
    }

    private static ToolResult outline(IMember member, //
                                      @Nullable ITypeRoot root,
                                      JdtCall call,
                                      StringBuilder text,
                                      JsonObject json) throws CoreException {
        call.note("No source is attached, so this is the outline of the class file.");
        if (root == null) {
            return call.single(text.toString(), json);
        }

        JsonArray outline = new JsonArray();
        for (GetOutlineTool.Member entry : GetOutlineTool.members(member, root, call)) {
            text.append('\n').append(GetOutlineTool.line(entry));
            outline.add(GetOutlineTool.json(entry));
        }

        json.add("outline", outline);
        return call.single(text.toString(), json);
    }

    /// The source attachment of the library a member is in, absent for a source folder or a library without one.
    private static @Nullable String sourceAttachment(IMember member, //
                                                     JdtCall call) throws CoreException {
        IJavaElement ancestor = member.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
        if (ancestor instanceof IPackageFragmentRoot packageRoot && packageRoot.getKind() == IPackageFragmentRoot.K_BINARY) {
            IPath attachment = packageRoot.getSourceAttachmentPath();
            if (attachment != null) {
                return call.paths().output(attachment.toOSString());
            }
        }

        return null;
    }

    /// The lines of `text`, without the empty line after a final line break.
    static List<String> lines(String text) {
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\\R", -1)));
        if (lines.size() > 1 && lines.getLast().isEmpty()) {
            lines.removeLast();
        }

        return lines;
    }
}
