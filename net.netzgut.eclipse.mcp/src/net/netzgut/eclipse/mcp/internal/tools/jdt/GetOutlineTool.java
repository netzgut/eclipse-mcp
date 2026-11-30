package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_outline`: the types and members of a Java file, nested, with their line ranges.
@NullMarked
public final class GetOutlineTool extends JdtTool {

    /// One type or member.
    ///
    /// @param depth 0 for a top-level type
    /// @param line the line of the name
    /// @param endLine the last line of the declaration
    /// @param symbol the qualified name to pass back as `symbol`; absent when it would not find the member
    /// @param name without `symbol`, the name to pass back with path, line and `column`; absent without a name
    record Member(int depth,
                  String kind,
                  String signature,
                  String qualifiedName,
                  String modifiers,
                  int line,
                  int endLine,
                  @Nullable String symbol,
                  @Nullable String name,
                  int column) {
    }

    private static final String NAME  = "get_outline";
    private static final String TITLE = "Get Outline";

    private static final String DESCRIPTION =
        "Lists the types and members of a Java file in source order: kind, signature, modifiers, the line "
                                              + "of the name and the last line of the declaration. Nested types are indented, and so are local and "
                                              + "anonymous types in their method. Pass symbol back to the other Java tools; a member without one "
                                              + "is addressed by path, line, name and column.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "Java file; absolute client path or /project/... path"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("members",
                                """
                                {"type": "object", "properties": {"depth": {"type": "integer"}, "kind": {"type": "string"},
                                 "signature": {"type": "string"}, "qualifiedName": {"type": "string"},
                                 "modifiers": {"type": "string"}, "line": {"type": "integer"}, "endLine": {"type": "integer"},
                                 "symbol": {"type": "string", "description": "Pass back as symbol to address this member"},
                                 "name": {"type": "string", "description": "Without symbol: pass back with path, line and column"},
                                 "column": {"type": "integer", "description": "1-based character index in the line; a tab counts as one"}},
                                 "required": ["depth", "kind", "signature", "qualifiedName", "line", "endLine"]}
                                """);

    public GetOutlineTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String path = call.arguments().string("path");
        call.refreshText(call.paths().resource(path));
        ICompilationUnit unit = SymbolResolver.compilationUnit(path, call.paths());

        List<Member> members = new ArrayList<>();
        for (IType type : unit.getTypes()) {
            add(type, 0, unit, members, call);
        }

        Page<Member> page = Page.of(members, call.arguments(), Page.DEFAULT_LIMIT);
        return call.list(ListResult.of(page, "members") //
                                   .summary("%s: %d types and members.".formatted(call.paths()
                                                                                      .output(unit.getResource()),
                                                                                  members.size())) //
                                   .line(GetOutlineTool::line) //
                                   .json(GetOutlineTool::json));
    }

    /// The outline of `member`: itself and every member inside it, in source order. Works on a class file too, whose
    /// members have no lines without attached source.
    static List<Member> members(IMember member, //
                                ITypeRoot root,
                                JdtCall call) throws CoreException {
        List<Member> members = new ArrayList<>();
        add(member, 0, root, members, call);
        return members;
    }

    private static void add(IMember member,
                            int depth,
                            ITypeRoot root,
                            List<Member> members,
                            JdtCall call) throws CoreException {
        JavaElements.Located located = call.locate(member);
        int line = located.line();
        int endLine = line;

        ISourceRange range = JavaElements.sourceRange(member);
        if (range != null) {
            endLine = call.lines().line(root, range.getOffset() + Math.max(range.getLength() - 1, 0));
        }

        members.add(new Member(depth,
                               JavaElements.kind(member),
                               JavaElements.signature(member),
                               JavaElements.qualifiedName(member),
                               Flags.toString(member.getFlags()),
                               line,
                               endLine,
                               located.symbol(),
                               located.name(),
                               located.column()));

        for (IJavaElement child : member.getChildren()) {
            if (child instanceof IMember childMember) {
                add(childMember, depth + 1, root, members, call);
            }
        }
    }

    static String line(Member member) {
        String modifiers = "";
        if (member.modifiers().isEmpty() == false) {
            modifiers = member.modifiers() + " ";
        }

        return "%s%d-%d %s%s %s".formatted("  ".repeat(member.depth()),
                                           member.line(),
                                           member.endLine(),
                                           modifiers,
                                           member.kind(),
                                           member.signature());
    }

    static JsonObject json(Member member) {
        JsonObject json = new JsonObject();
        json.addProperty("depth", member.depth());
        json.addProperty("kind", member.kind());
        json.addProperty("signature", member.signature());
        json.addProperty("qualifiedName", member.qualifiedName());

        if (member.modifiers().isEmpty() == false) {
            json.addProperty("modifiers", member.modifiers());
        }

        json.addProperty("line", member.line());
        json.addProperty("endLine", member.endLine());

        if (member.symbol() != null) {
            json.addProperty("symbol", member.symbol());
        }
        else if (member.name() != null && member.column() > 0) {
            json.addProperty("name", member.name());
            json.addProperty("column", member.column());
        }

        return json;
    }
}
