package net.netzgut.eclipse.mcp.internal.tools.jdt;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.Extractions;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.Visibility;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `extract_code`: Eclipse's extract method, extract local variable and extract constant refactorings.
@NullMarked
public final class ExtractCodeTool extends JdtTool {

    private static final String NAME  = "extract_code";
    private static final String TITLE = "Extract Code";

    private static final String DESCRIPTION =
        "Extracts Java code into a new method, local variable or constant with Eclipse's extract refactorings. "
                                              + "text is the exact code, and must occur exactly once between startLine and endLine; any run "
                                              + "of whitespace matches any other, so code over several lines can be given on one, and "
                                              + "whitespace next to punctuation is optional. A name in the text never matches part of a "
                                              + "longer name. Only that "
                                              + "occurrence is replaced, unless replaceAll is set. Code Eclipse cannot extract, such as half "
                                              + "a statement, is refused with Eclipse's message. The change is saved and can be undone with "
                                              + "Edit > Undo in Eclipse. Returns the diff and the compile errors in the changed file "
                                              + "afterwards. preview returns the diff without changing anything. Refused when the file has "
                                              + "unsaved changes in Eclipse, when the refactoring reports an error, or when it reports a "
                                              + "warning and acceptWarnings is not set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "The Java file; absolute client path or /project/... path"},
           "startLine": {"type": "integer", "minimum": 1, "description": "First line that holds the code, 1-based"},
           "endLine": {"type": "integer", "minimum": 1, "description": "Last line that holds the code, 1-based"},
           "text": {"type": "string", "description": "The exact code to extract, such as price * count"},
           "kind": {"type": "string", "enum": ["method", "variable", "constant"], "description": "What to extract into"},
           "name": {"type": "string", "description": "The name of the new method, variable or constant"},
           "replaceAll": {"type": "boolean",
                          "description": "Also replace the other occurrences in the same scope; default false"},
           "visibility": {"type": "string", "enum": ["public", "protected", "package", "private"],
                          "description": "For a method or constant; default private"},
           %s},
         "required": ["path", "startLine", "endLine", "text", "kind", "name"],
         "additionalProperties": false}
        """.formatted(Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public ExtractCodeTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String path = call.arguments().string("path");
        String kind = call.arguments().string("kind");
        String name = call.arguments().string("name");
        boolean replaceAll = call.arguments().bool("replaceAll", false);

        String visibilityName = call.arguments().optionalString("visibility");
        if (visibilityName != null && "variable".equals(kind)) {
            throw new ToolFailure("A local variable has no visibility, so visibility does not apply.");
        }

        Visibility visibility = Visibility.named(visibilityName);
        if (visibility == null) {
            visibility = Visibility.PRIVATE;
        }

        call.refreshWorkspace();
        ICompilationUnit unit = SymbolResolver.compilationUnit(path, call.paths());

        String source = unit.getSource();
        if (source == null) {
            throw new ToolFailure("Cannot read " + path + ".");
        }

        CodeRange code = CodeRange.find(source,
                                        call.arguments().integer("startLine", 1),
                                        call.arguments().integer("endLine", 1),
                                        call.arguments().string("text"));
        Refactoring refactoring = switch (kind) {
            case "method" -> Extractions.method(unit, code.offset(), code.length(), name, visibility, replaceAll);
            case "variable" -> Extractions.variable(unit, code.offset(), code.length(), name, replaceAll);
            default -> Extractions.constant(unit, code.offset(), code.length(), name, visibility, replaceAll);
        };

        Refactorings.Outcome outcome =
            Refactorings.run(call,
                             Refactorings.Request.of(refactoring, "extraction", "Extract " + name, call.arguments()));

        String what = "%s %s".formatted(describe(kind), name);
        if (outcome.preview()) {
            return outcome.result("Extracting %s changes %d files.".formatted(what, outcome.fileCount()), call);
        }

        return outcome.result("Extracted %s in %d files. Edit > Undo in Eclipse reverts it.".formatted(what,
                                                                                                       outcome.fileCount()),
                              call);
    }

    private static String describe(String kind) {
        return switch (kind) {
            case "variable" -> "the local variable";
            case "constant" -> "the constant";
            default -> "the method";
        };
    }
}
