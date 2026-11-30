package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaModelMarker;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.paths.Location;

/// Problem markers as the tools report them: errors first, then by path and line.
@NullMarked
public final class Problems {

    /// The JSON schema of [#json], to splice into an output schema.
    public static final String SCHEMA =
        """
        {"type": "object", "properties": {%s, "line": {"type": "integer"},
         "severity": {"type": "string"}, "message": {"type": "string"}, "type": {"type": "string"},
         "markerId": {"type": "integer"}}, "required": ["path", "severity", "message", "markerId"]}""".formatted(Location.SCHEMA_PROPERTIES);

    private static final Map<String, Integer> MIN_SEVERITY   = Map.of("error",                  //
                                                                      IMarker.SEVERITY_ERROR,
                                                                      "warning",
                                                                      IMarker.SEVERITY_WARNING,
                                                                      "info",
                                                                      IMarker.SEVERITY_INFO);
    private static final Map<Integer, String> SEVERITY_NAMES = Map.of(IMarker.SEVERITY_ERROR,   //
                                                                      "error",
                                                                      IMarker.SEVERITY_WARNING,
                                                                      "warning",
                                                                      IMarker.SEVERITY_INFO,
                                                                      "info");

    /// One problem marker.
    ///
    /// @param problemId the compiler's problem id, or the marker type for a problem without one
    public record Problem(Location location, //
                          int line,
                          int severity,
                          String message,
                          String type,
                          long markerId,
                          String problemId) {

        /// The path in the best known form.
        public String path() {
            return this.location.path();
        }
    }

    private Problems() {
        // Static functions only
    }

    /// The lowest severity a `severity` argument names: error, warning or info. Warning when absent.
    public static int minimum(@Nullable String severity) {
        if (severity == null) {
            return IMarker.SEVERITY_WARNING;
        }

        return MIN_SEVERITY.getOrDefault(severity, IMarker.SEVERITY_WARNING);
    }

    /// The problems below `scope` with at least the given severity, errors first, then by path and line.
    public static List<Problem> collect(IResource scope, //
                                        int minimum,
                                        PathContext paths) throws CoreException {
        List<Problem> problems = new ArrayList<>();
        if (scope.exists() == false) {
            return problems;
        }

        for (IMarker marker : scope.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE)) {
            int severity = marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
            if (severity >= minimum) {
                problems.add(new Problem(paths.locate(marker.getResource()),
                                         marker.getAttribute(IMarker.LINE_NUMBER, 0),
                                         severity,
                                         marker.getAttribute(IMarker.MESSAGE, ""),
                                         marker.getType(),
                                         marker.getId(),
                                         problemId(marker)));
            }
        }
        problems.sort(Comparator.comparingInt(Problem::severity) //
                                .reversed() //
                                .thenComparing(Problem::path) //
                                .thenComparingInt(Problem::line));
        return problems;
    }

    /// Counts per severity and files, such as `2 errors, 1 warning in 2 files.`
    public static String summary(List<Problem> problems) {
        if (problems.isEmpty()) {
            return "No problems.";
        }

        Map<Integer, Long> counts = problems.stream() //
                                            .collect(Collectors.groupingBy(Problem::severity, Collectors.counting()));
        List<String> parts = new ArrayList<>();
        for (int severity : List.of(IMarker.SEVERITY_ERROR, IMarker.SEVERITY_WARNING, IMarker.SEVERITY_INFO)) {
            Long count = counts.get(severity);
            if (count != null) {
                parts.add(count + " " + severityName(severity) + (count == 1 ? "" : "s"));
            }
        }

        long filesCount = problems.stream() //
                                  .map(Problem::path) //
                                  .distinct() //
                                  .count();

        return String.join(", ", parts) + " in " + filesCount + (filesCount == 1 ? " file" : " files") + ".";
    }

    /// The number of errors in the list.
    public static long errors(List<Problem> problems) {
        return problems.stream().filter(problem -> problem.severity() == IMarker.SEVERITY_ERROR).count();
    }

    /// One line of text, such as `/p/A.java:12: error: x cannot be resolved [marker 42]`.
    public static String line(Problem problem) {
        String location = problem.path();
        if (problem.line() > 0) {
            location = location + ":" + problem.line();
        }

        return "%s: %s: %s [marker %d]".formatted(location,
                                                  severityName(problem.severity()),
                                                  problem.message(),
                                                  problem.markerId());
    }

    public static JsonObject json(Problem problem) {
        JsonObject json = new JsonObject();
        problem.location().addTo(json);
        if (problem.line() > 0) {
            json.addProperty("line", problem.line());
        }
        json.addProperty("severity", severityName(problem.severity()));
        json.addProperty("message", problem.message());
        json.addProperty("type", problem.type());
        json.addProperty("markerId", problem.markerId());

        return json;
    }

    private static String problemId(IMarker marker) throws CoreException {
        int id = marker.getAttribute(IJavaModelMarker.ID, -1);
        if (id == -1) {
            return marker.getType();
        }

        return Integer.toString(id);
    }

    private static String severityName(int severity) {
        String name = SEVERITY_NAMES.get(severity);
        if (name == null) {
            return "info";
        }

        return name;
    }
}
