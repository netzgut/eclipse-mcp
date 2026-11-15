package net.netzgut.eclipse.mcp.internal.paths;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// Where a result item is: its path in the best known form, plus its project and the path inside
/// it.
///
/// A client that cannot use `path`, because it is a workspace or host path, rebuilds its own path
/// from `project` and `projectPath`.
///
/// @param path the path in the client's form where known, else a workspace or host path
/// @param project the project that contains it, absent outside every project
/// @param projectPath the path inside the project, such as `src/com/x/A.java`; absent outside
///            every project
@NullMarked
public record Location(String path, @Nullable String project, @Nullable String projectPath) {

    /// The JSON schema properties [#addTo] writes, to splice into an item schema.
    public static final String SCHEMA_PROPERTIES = """
        "path": {"type": "string"},
        "project": {"type": "string"},
        "projectPath": {"type": "string", "description": "Path inside the project"}""";

    /// A location outside every project, or one whose project is unknown.
    public static Location of(String path) {
        return new Location(path, null, null);
    }

    /// Writes `path`, and `project` and `projectPath` when known.
    public void addTo(JsonObject json) {
        json.addProperty("path", this.path);
        if (this.project != null) {
            json.addProperty("project", this.project);
        }

        if (this.projectPath != null) {
            json.addProperty("projectPath", this.projectPath);
        }
    }
}
