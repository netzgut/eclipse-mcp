package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.Problems;

/// The [ProblemKey] of a problem, reading the text of its line from the file.
///
/// One instance reads each file once. A problem without a line, or in a file that cannot be read, has an empty line
/// text.
@NullMarked
public final class ProblemKeys {

    private final Map<String, List<String>> lines = new HashMap<>();

    /// The key of `problem`.
    public ProblemKey key(Problems.Problem problem) {
        String path = workspacePath(problem);
        return new ProblemKey(path == null ? problem.path() : path,
                              problem.problemId(),
                              problem.message(),
                              lineText(path, problem.line()));
    }

    private String lineText(@Nullable String path, //
                            int line) {
        if (path == null || line < 1) {
            return "";
        }

        List<String> fileLines = this.lines.computeIfAbsent(path, ProblemKeys::read);
        if (line > fileLines.size()) {
            return "";
        }

        return fileLines.get(line - 1).strip();
    }

    private static @Nullable String workspacePath(Problems.Problem problem) {
        String project = problem.location().project();
        String projectPath = problem.location().projectPath();
        if (project == null || projectPath == null) {
            return null;
        }

        return "/" + project + "/" + projectPath;
    }

    private static List<String> read(String path) {
        IResource resource = ResourcesPlugin.getWorkspace().getRoot().findMember(path);
        if (resource instanceof IFile file && file.exists()) {
            try (InputStream contents = file.getContents(true)) {
                Charset charset = Charset.forName(file.getCharset());
                return new String(contents.readAllBytes(), charset).lines().toList();
            }
            catch (CoreException | IOException | IllegalArgumentException _) {
                return List.of();
            }
        }

        return List.of();
    }
}
