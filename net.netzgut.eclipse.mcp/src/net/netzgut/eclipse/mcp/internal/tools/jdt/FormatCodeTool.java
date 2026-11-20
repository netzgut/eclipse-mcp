package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.ToolFactory;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.text.edits.TextEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `format_code`: formats a Java file, or a range of its lines, with the project's formatter settings.
@NullMarked
public final class FormatCodeTool extends JdtTool {

    private static final String NAME  = "format_code";
    private static final String TITLE = "Format Code";

    private static final String DESCRIPTION =
        "Formats a Java file, or the lines from startLine to endLine, with the formatter settings of its "
                                              + "project, as Source > Format does. The change is saved and can be undone with Edit > Undo in "
                                              + "Eclipse. Returns the diff. Refused when the file has unsaved changes in Eclipse.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "Java file; absolute client path or /project/... path"},
           "startLine": {"type": "integer", "minimum": 1, "description": "First line to format; default the whole file"},
           "endLine": {"type": "integer", "minimum": 1, "description": "Last line to format; default the end of the file"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public FormatCodeTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String path = call.arguments().string("path");
        call.refreshText(call.paths().resource(path));
        ICompilationUnit unit = SymbolResolver.compilationUnit(path, call.paths());
        @Nullable
        Integer startLine = call.arguments().optionalInteger("startLine");
        @Nullable
        Integer endLine = call.arguments().optionalInteger("endLine");

        UnitEdits.Applied<Boolean> applied =
            UnitEdits.apply("Format", List.of(unit), _ -> plan(unit, path, startLine, endLine, call), call);
        if (applied == null) {
            return ToolResult.error("Formatting was stopped before it finished; nothing was changed.");
        }

        String summary = "Already formatted: " + call.paths().output(unit.getResource());

        if (applied.diffs().isEmpty() == false) {
            summary = "Formatted %s. Edit > Undo in Eclipse reverts it.".formatted(applied.diffs().getFirst().path());
        }

        return EditResult.of(summary, //
                             applied.diffs(),
                             call.notes());
    }

    /// The formatter's edit for the lines, computed from the unit's current source.
    private static UnitEdits.Planned<Boolean> plan(ICompilationUnit unit,
                                                   String path,
                                                   @Nullable Integer startLine,
                                                   @Nullable Integer endLine,
                                                   JdtCall call) throws ToolFailure, CoreException {
        String source = unit.getSource();
        if (source == null) {
            throw new ToolFailure("Cannot read " + path + ".");
        }

        int lineCount = call.lines().count(unit);
        int start = startLine == null ? 1 : startLine;
        int end = endLine == null ? lineCount : endLine;
        if (start > end || start > lineCount) {
            throw new ToolFailure("%s has %d lines; lines %d to %d are no range in it.".formatted(path,
                                                                                                  lineCount,
                                                                                                  start,
                                                                                                  end));
        }

        int offset = call.lines().start(unit, start);
        int endOffset = source.length();
        if (end < lineCount) {
            endOffset = call.lines().start(unit, end + 1);
        }

        CodeFormatter formatter = ToolFactory.createCodeFormatter(unit.getJavaProject().getOptions(true));
        TextEdit edit = formatter.format(CodeFormatter.K_COMPILATION_UNIT | CodeFormatter.F_INCLUDE_COMMENTS,
                                         source,
                                         offset,
                                         endOffset - offset,
                                         0,
                                         unit.findRecommendedLineSeparator());
        if (edit == null) {
            throw new ToolFailure(path + " has syntax errors the formatter cannot handle. get_problems lists them.");
        }

        return new UnitEdits.Planned<>(Map.of(unit, edit), //
                                       Boolean.TRUE);
    }
}
