package net.netzgut.eclipse.mcp.internal.eclipse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.Output;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.Resolution;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.View;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;

/// The paths of one tool call: resolves the client's paths to workspace resources and writes result
/// paths in the client's form where possible.
///
/// Every resolved input path adds its implied view, so results of the same call use the client's
/// form. Create one per call; it is not thread-safe.
@NullMarked
public final class PathContext {

    private static final String WORKSPACE_PATH_NOTE = "Some paths are workspace paths (/project/...), because "
                                                      + "this call had no client path and no path mapping is set "
                                                      + "in Preferences > MCP Server. Every tool accepts them.";
    private static final String HOST_PATH_NOTE      = "Items with clientPath false carry a path on the Eclipse host, "
                                                      + "such as a library archive outside every project.";

    private final PathMapper     mapper;
    private final IWorkspaceRoot root;
    private final List<View>     views = new ArrayList<>();
    private boolean              workspacePathWritten;
    private boolean              hostPathWritten;

    PathContext(PathMapper mapper, IWorkspaceRoot root) {
        this.mapper = mapper;
        this.root = root;
    }

    /// A context over the open projects of the workspace and the configured mappings.
    public static PathContext forWorkspace(List<PathMapping> mappings) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        List<PathMapper.Project> projects = Arrays.stream(root.getProjects()) //
                                                  .filter(IProject::isOpen) //
                                                  .filter(project -> project.getLocation() != null) //
                                                  .map(PathContext::project) //
                                                  .toList();
        PathMapper mapper = new PathMapper(projects, //
                                           mappings,
                                           path -> Files.exists(Path.of(path)));

        return new PathContext(mapper, root);
    }

    /// The workspace resource behind a client path. The file or folder must exist on disk. It may
    /// not be known to the workspace yet; [Freshness] adds it.
    ///
    /// @throws ToolFailure when the path cannot be mapped or lies outside every open project
    public IResource resource(String clientPath) throws ToolFailure {
        Resolution resolution = this.mapper.resolve(clientPath);
        if (resolution instanceof Resolution.Failed(String message)) {
            throw new ToolFailure(message);
        }

        Resolution.Resolved resolved = (Resolution.Resolved) resolution;
        View view = resolved.view();
        if (view != null && this.views.contains(view) == false) {
            this.views.add(view);
        }

        String hostPath = onDiskCase(resolved.hostPath());
        IPath location = IPath.fromOSString(hostPath);
        IResource resource;
        if (Files.isDirectory(Path.of(hostPath))) {
            resource = this.root.getContainerForLocation(location);
        }
        else {
            resource = this.root.getFileForLocation(location);
        }

        if (resource == null) {
            throw new ToolFailure(clientPath + " is not inside an open project of the workspace.");
        }

        IProject project = resource.getProject();
        if (project != null && project.isOpen() == false) {
            throw new ToolFailure("%s is in the project %s, which is closed in Eclipse. Open it first.".formatted(clientPath,
                                                                                                                  project.getName()));
        }

        requireInsideProject(clientPath, Path.of(hostPath), resource.getProject());

        return resource;
    }

    /// A resource's path in the best known form, with its project and the path inside it.
    public Location locate(IResource resource) {
        String path = output(resource);
        IProject project = resource.getProject();
        if (project == null) {
            return Location.of(path);
        }

        return new Location(path, //
                            project.getName(),
                            resource.getProjectRelativePath().toString());
    }

    /// A resource's path in the best known form.
    public String output(IResource resource) {
        IPath location = resource.getLocation();
        if (location == null) {
            this.workspacePathWritten = true;
            return resource.getFullPath().toString();
        }

        return output(location.toString());
    }

    /// A host path in the best known form.
    public String output(String hostPath) {
        Output output = this.mapper.toOutput(hostPath, this.views);
        if (output.clientForm() == false) {
            this.workspacePathWritten = true;
        }

        return output.path();
    }

    /// A host path outside every project, such as a library archive, in the client's form when a
    /// mapping covers it. Otherwise it stays the host path, and [#note] says so.
    public Output outputHost(String hostPath) {
        Output output = this.mapper.toOutput(hostPath, this.views);
        if (output.clientForm() == false) {
            this.hostPathWritten = true;
            return new Output(hostPath, false);
        }

        return output;
    }

    /// The note a result needs when some of its paths are not in the client's form.
    /// Absent otherwise.
    public @Nullable String note() {
        if (this.workspacePathWritten && this.hostPathWritten) {
            return WORKSPACE_PATH_NOTE + " " + HOST_PATH_NOTE;
        }

        if (this.workspacePathWritten) {
            return WORKSPACE_PATH_NOTE;
        }

        if (this.hostPathWritten) {
            return HOST_PATH_NOTE;
        }

        return null;
    }

    /// The path as the file system spells it. On a case-insensitive file system, such as macOS's,
    /// `a.java` finds `A.java`, but Eclipse knows the file only as `A.java`. Links are not followed.
    private static String onDiskCase(String hostPath) {
        try {
            return Path.of(hostPath).toRealPath(LinkOption.NOFOLLOW_LINKS).toString();
        }
        catch (IOException _) {
            return hostPath;
        }
    }

    /// Refuses a path that leaves its project through a symbolic link, such as `escape
    /// -> /Users/me/.ssh`.
    private static void requireInsideProject(String clientPath,
                                             Path hostPath,
                                             @Nullable IProject project) throws ToolFailure {
        IPath location = null;
        if (project != null) {
            location = project.getLocation();
        }

        if (location == null) {
            return;
        }

        Path projectFolder = Path.of(location.toOSString());
        Path existing = hostPath;
        while (existing != null && Files.exists(existing, LinkOption.NOFOLLOW_LINKS) == false) {
            existing = existing.getParent();
        }

        if (existing == null) {
            return;
        }

        try {
            if (existing.toRealPath().startsWith(projectFolder.toRealPath())) {
                return;
            }
        }
        catch (IOException e) {
            throw new ToolFailure("Cannot resolve %s: %s".formatted(clientPath, e.getMessage()));
        }

        throw new ToolFailure("%s leads outside its project through the symbolic link %s. Links out of a project ".formatted(clientPath,
                                                                                                                             firstLink(projectFolder,
                                                                                                                                       hostPath))
                              + "are refused.");
    }

    /// The first symbolic link on the way from the project folder to the path, as a
    /// project-relative path.
    private static String firstLink(Path projectFolder, Path hostPath) {
        Path relative = projectFolder.relativize(hostPath);
        Path current = projectFolder;
        for (Path segment : relative) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                return projectFolder.relativize(current).toString();
            }
        }

        return relative.toString();
    }

    private static PathMapper.Project project(IProject project) {
        IPath location = project.getLocation();
        String path = "";
        if (location != null) {
            path = location.toString();
        }

        return new PathMapper.Project(project.getName(), path);
    }
}
