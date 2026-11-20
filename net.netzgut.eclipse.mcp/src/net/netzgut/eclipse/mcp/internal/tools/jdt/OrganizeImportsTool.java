package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.manipulation.OrganizeImportsOperation;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.text.edits.TextEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaIndexes;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `organize_imports`: Eclipse's Organize Imports on a Java file or every file of a package.
///
/// A simple name that several types match is left alone and reported, unless `imports` names the one to use.
@NullMarked
public final class OrganizeImportsTool extends JdtTool {

    private static final String NAME  = "organize_imports";
    private static final String TITLE = "Organize Imports";

    private static final String DESCRIPTION =
        "Runs Eclipse's Organize Imports on a Java file or on every file of a package folder: adds missing "
                                              + "imports, removes unused ones and sorts them by the project's import order. A name several types "
                                              + "match is reported and left alone; pass the wanted type in imports. The change is saved and can "
                                              + "be undone with Edit > Undo in Eclipse. Returns the diff. Refused when a file has unsaved changes "
                                              + "in Eclipse.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "Java file or package folder; absolute client path or /project/... path"},
           "imports": {"type": "array", "items": {"type": "string"},
                       "description": "Qualified type names to choose where a simple name is ambiguous, such as java.util.List"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public OrganizeImportsTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    /// What Organize Imports did beyond the diff.
    private record Counts(List<String> notes, //
                          int added,
                          int removed) {
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String path = call.arguments().string("path");
        IResource resource = call.paths().resource(path);
        call.refresh(resource);
        List<ICompilationUnit> units = units(resource, path);

        JavaIndexes.waitUntilReady(call.monitor());
        List<String> preferred = call.arguments().strings("imports");
        UnitEdits.Applied<Counts> applied =
            UnitEdits.apply("Organize Imports", units, monitor -> plan(units, preferred, call, monitor), call);
        if (applied == null) {
            return ToolResult.error("Organize Imports was stopped before it finished; nothing was changed.");
        }

        Counts counts = applied.details();
        List<String> notes = new ArrayList<>(counts.notes());
        notes.addAll(call.notes());
        String summary = "Organized imports in %d of %d files: %d added, %d removed.".formatted(applied.diffs().size(),
                                                                                                units.size(),
                                                                                                counts.added(),
                                                                                                counts.removed());
        if (applied.diffs().isEmpty() == false) {
            summary = summary + " Edit > Undo in Eclipse reverts it.";
        }

        return EditResult.of(summary, //
                             applied.diffs(),
                             notes);
    }

    private static UnitEdits.Planned<Counts> plan(List<ICompilationUnit> units,
                                                  List<String> preferred,
                                                  JdtCall call,
                                                  IProgressMonitor monitor) throws CoreException {
        List<String> notes = new ArrayList<>();
        Map<ICompilationUnit, TextEdit> edits = new LinkedHashMap<>();
        int added = 0;
        int removed = 0;
        for (ICompilationUnit unit : units) {
            List<String> ambiguous = new ArrayList<>();
            OrganizeImportsOperation operation =
                new OrganizeImportsOperation(unit, parse(unit), true, false, false, query(preferred, ambiguous));
            TextEdit edit = operation.createTextEdit(monitor);
            String file = call.paths().output(unit.getResource());
            IProblem parseError = operation.getParseError();
            if (parseError != null) {
                notes.add("%s skipped: syntax error on line %d: %s".formatted(file,
                                                                              parseError.getSourceLineNumber(),
                                                                              parseError.getMessage()));
                continue;
            }
            if (ambiguous.isEmpty() == false) {
                notes.add("%s: ambiguous, left unimported: %s. Pass the wanted types in imports.".formatted(file,
                                                                                                            String.join("; ",
                                                                                                                        ambiguous)));
            }
            if (edit != null) {
                edits.put(unit, edit);
                added += operation.getNumberOfImportsAdded();
                removed += operation.getNumberOfImportsRemoved();
            }
        }
        return new UnitEdits.Planned<>(edits, new Counts(notes, added, removed));
    }

    private static List<ICompilationUnit> units(IResource resource, String path) throws ToolFailure, CoreException {
        IJavaElement element = JavaCore.create(resource);
        if (element instanceof ICompilationUnit unit && unit.exists()) {
            return List.of(unit);
        }
        if (element instanceof IPackageFragment fragment && fragment.exists()) {
            return Arrays.asList(fragment.getCompilationUnits());
        }
        throw new ToolFailure(path + " is no Java file or package folder on a build path.");
    }

    private static CompilationUnit parse(ICompilationUnit unit) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(unit);
        parser.setResolveBindings(true);
        return (CompilationUnit) parser.createAST(null);
    }

    /// Chooses the preferred type for each ambiguous name, and records the names without one.
    private static OrganizeImportsOperation.IChooseImportQuery query(List<String> preferred, //
                                                                     List<String> ambiguous) {
        return (choices, _) -> {
            if (choices == null) {
                return new TypeNameMatch[0];
            }

            TypeNameMatch[] chosen = new TypeNameMatch[choices.length];
            for (int i = 0; i < choices.length; i++) {
                TypeNameMatch @Nullable [] candidates = choices[i];
                if (candidates == null || candidates.length == 0) {
                    continue;
                }

                for (TypeNameMatch candidate : candidates) {
                    if (candidate != null && preferred.contains(candidate.getFullyQualifiedName())) {
                        chosen[i] = candidate;
                    }
                }

                if (chosen[i] == null) {
                    String names = Arrays.stream(candidates) //
                                         .filter(Objects::nonNull) //
                                         .map(TypeNameMatch::getFullyQualifiedName) //
                                         .collect(Collectors.joining(" or "));
                    TypeNameMatch first = candidates[0];
                    if (first != null) {
                        ambiguous.add(first.getSimpleTypeName() + " could be " + names);
                    }
                }
            }

            return chosen;
        };
    }
}
