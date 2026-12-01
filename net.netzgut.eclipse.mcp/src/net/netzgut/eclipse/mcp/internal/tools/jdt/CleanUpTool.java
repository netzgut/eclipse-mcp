package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.JavaCore;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.CleanUps;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `clean_up`: Eclipse's Source > Clean Up on a file, folder or project, with the project's profile or a named one.
@NullMarked
public final class CleanUpTool extends JdtTool {

    /// More files than this need `acceptLarge`, and a preview of them shows the count only.
    static final int LARGE = 200;

    private static final String NAME  = "clean_up";
    private static final String TITLE = "Clean Up";

    private static final String DESCRIPTION =
        "Runs Eclipse's Source > Clean Up on a Java file, a folder or a project, with the Clean Up profile the "
                                              + "project uses, or the profile named in profile. Returns the diff and each clean-up that "
                                              + "changed something, with its number of files. More than " + LARGE
                                              + " files is refused unless acceptLarge is true; a preview of that many shows the count only. "
                                              + "The change is saved and can be undone with Edit > Undo in Eclipse. Refused when a file has "
                                              + "unsaved changes in Eclipse.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string",
                    "description": "Java file, folder or project; absolute client path or /project/... path"},
           "profile": {"type": "string",
                       "description": "Name of a Clean Up profile of the workspace or of the project, such as Eclipse [built-in]; default the project's"},
           "acceptLarge": {"type": "boolean",
                           "description": "Run on more than %d files; default false"},
           %s},
         "required": ["path"], "additionalProperties": false}
        """.formatted(LARGE, Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public CleanUpTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String path = call.arguments().string("path");
        IResource resource = call.paths().resource(path);
        call.refresh(resource);
        List<ICompilationUnit> units = units(resource);
        if (units.isEmpty()) {
            throw new ToolFailure(path + " holds no Java file on a build path.");
        }

        String profileName = call.arguments().optionalString("profile");
        @Nullable Map<String, String> settings = null;
        if (profileName != null) {
            List<IJavaProject> projects = units.stream().map(ICompilationUnit::getJavaProject).distinct().toList();
            settings = CleanUps.profile(profileName, projects);
            if (settings == null) {
                throw new ToolFailure("Neither the workspace nor the project keeps a Clean Up profile %s. They have: %s."
                    .formatted(profileName, String.join(", ", CleanUps.profileNames(projects))));
            }
        }

        String profiles = profileName != null ? "the profile " + profileName : projectProfiles(units);
        boolean preview = call.arguments().bool("preview", false);
        if (units.size() > LARGE) {
            if (preview) {
                List<String> notes = new ArrayList<>(call.notes());
                return EditResult.of(("Preview, nothing was changed. Clean Up with %s would run on %d files. That is more "
                                      + "than %d, so no diff is shown; pass acceptLarge: true to run it.").formatted(profiles,
                                                                                                                     units.size(),
                                                                                                                     LARGE),
                                     List.of(),
                                     notes,
                                     new EditResult.Refactored(true, List.of(), List.of(), List.of(), List.of(), true));
            }

            if (call.arguments().bool("acceptLarge", false) == false) {
                throw new ToolFailure(("%s holds %d Java files, more than %d. Pass acceptLarge: true to clean them up, "
                                       + "or name a smaller folder.").formatted(path, units.size(), LARGE));
            }
        }

        CleanUps.Run run = CleanUps.refactoring(units, settings);
        Refactorings.Outcome outcome =
            Refactorings.run(call, Refactorings.Request.of(run, "clean up", "Clean Up", call.arguments()));

        String counts = counts(run.files());
        String summary = outcome.preview()
            ? "Clean Up with %s changes %d of %d files.%s".formatted(profiles, outcome.fileCount(), units.size(), counts)
            : "Cleaned up %d of %d files with %s.%s Edit > Undo in Eclipse reverts it.".formatted(outcome.fileCount(),
                                                                                                units.size(),
                                                                                                profiles,
                                                                                                counts);
        return outcome.result(summary, call);
    }

    /// The Java files below `resource` that are on a build path.
    private static List<ICompilationUnit> units(IResource resource) throws CoreException {
        List<ICompilationUnit> units = new ArrayList<>();
        resource.accept(member -> {
            if (member instanceof IFile file && "java".equals(file.getFileExtension())) {
                IJavaElement element = JavaCore.create(file);
                if (element instanceof ICompilationUnit unit && unit.getJavaProject().isOnClasspath(unit)) {
                    units.add(unit);
                }
            }
            return true;
        });
        return units;
    }

    /// The profile each project of `units` uses, as the summary names them.
    private static String projectProfiles(List<ICompilationUnit> units) {
        Set<String> names = new LinkedHashSet<>();
        for (ICompilationUnit unit : units) {
            names.add(CleanUps.profileName(unit.getJavaProject()));
        }

        return (names.size() == 1 ? "the profile " : "the profiles ") + String.join(", ", names);
    }

    private static String counts(Map<String, Integer> files) {
        if (files.isEmpty()) {
            return "";
        }

        List<String> parts = new ArrayList<>();
        files.forEach((name, count) -> parts.add("%s (%d %s)".formatted(name, count, count == 1 ? "file" : "files")));
        return " " + String.join("; ", parts) + ".";
    }
}
