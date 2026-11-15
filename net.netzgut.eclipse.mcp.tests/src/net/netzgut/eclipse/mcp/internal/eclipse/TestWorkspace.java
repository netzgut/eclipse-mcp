package net.netzgut.eclipse.mcp.internal.eclipse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.jspecify.annotations.NullMarked;

/// Plain projects in the test workbench's workspace, deleted again by [#close].
@NullMarked
final class TestWorkspace implements AutoCloseable {

    private final List<IProject> projects = new ArrayList<>();

    /// An open project at the default location, the workspace folder plus its name.
    IProject project(String name) throws CoreException {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (project.exists() == false) {
            project.create(new NullProgressMonitor());
        }
        project.open(new NullProgressMonitor());
        this.projects.add(project);
        return project;
    }

    /// An open project whose folder lies inside `outer`'s folder, as an imported subproject does.
    IProject nested(String name, IProject outer, String folder) throws CoreException {
        IPath outerLocation = outer.getLocation();
        if (outerLocation == null) {
            throw new IllegalStateException("Project has no location: " + outer.getName());
        }
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        IProjectDescription description = ResourcesPlugin.getWorkspace().newProjectDescription(name);
        description.setLocation(outerLocation.append(folder));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        this.projects.addFirst(project);
        return project;
    }

    /// Writes a file on disk, behind the workspace's back, as an agent does.
    static Path writeOnDisk(IProject project, String relativePath, String content) throws IOException {
        IPath location = project.getLocation();
        if (location == null) {
            throw new IllegalStateException("Project has no location: " + project.getName());
        }
        Path file = location.toPath().resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    static void setAutoBuilding(boolean value) throws CoreException {
        IWorkspaceDescription description = ResourcesPlugin.getWorkspace().getDescription();
        description.setAutoBuilding(value);
        ResourcesPlugin.getWorkspace().setDescription(description);
    }

    @Override
    public void close() throws CoreException {
        for (IProject project : this.projects) {
            project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
        }
    }
}
