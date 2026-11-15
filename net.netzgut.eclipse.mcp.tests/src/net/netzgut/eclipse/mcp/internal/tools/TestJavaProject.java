package net.netzgut.eclipse.mcp.internal.tools;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A Java project in the test workbench's workspace: a `src` folder and the default JRE, at the running VM's Java
/// level. JDT may know a newer level than the VM offers, and the builder refuses to build for it. [#close] deletes it.
@NullMarked
public final class TestJavaProject implements AutoCloseable {

    private final IProject     project;
    private final IJavaProject javaProject;

    /// A project with the JRE only.
    public TestJavaProject(String name) throws CoreException {
        this(name, false);
    }

    /// A project with the JRE, and JUnit 6 when `junit` is set.
    public TestJavaProject(String name, boolean junit) throws CoreException {
        this(name, junit ? JUnitCore.JUNIT6_CONTAINER_PATH : null);
    }

    /// A project with the JRE and a JUnit classpath container, such as [JUnitCore#JUNIT4_CONTAINER_PATH].
    public TestJavaProject(String name, @Nullable IPath junitContainer) throws CoreException {
        NullProgressMonitor monitor = new NullProgressMonitor();
        this.project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (this.project.exists() == false) {
            this.project.create(monitor);
        }

        this.project.open(monitor);

        IProjectDescription description = this.project.getDescription();
        description.setNatureIds(new String[] { JavaCore.NATURE_ID });
        this.project.setDescription(description, monitor);

        IFolder source = this.project.getFolder("src");
        if (source.exists() == false) {
            source.create(true, true, monitor);
        }

        IJavaProject javaProject = JavaCore.create(this.project);
        this.javaProject = javaProject;
        Map<String, String> options = javaProject.getOptions(false);
        JavaCore.setComplianceOptions(String.valueOf(Runtime.version().feature()), options);
        javaProject.setOptions(options);

        List<IClasspathEntry> classpath = new ArrayList<>();
        classpath.add(JavaCore.newSourceEntry(source.getFullPath()));
        classpath.add(JavaRuntime.getDefaultJREContainerEntry());

        if (junitContainer != null) {
            classpath.add(JavaCore.newContainerEntry(junitContainer));
        }

        javaProject.setRawClasspath(classpath.toArray(IClasspathEntry[]::new),
                                    this.project.getFullPath().append("bin"),
                                    monitor);
    }

    public String name() {
        return this.project.getName();
    }

    /// Writes a source file below `src` and returns its workspace path, such as `/p/src/com/x/A.java`.
    public String write(String relativePath, String content) throws CoreException {
        IFile file = this.project.getFile("src/" + relativePath);
        createParents(file);

        ByteArrayInputStream stream = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
        if (file.exists()) {
            file.setContents(stream, IResource.FORCE, new NullProgressMonitor());
        }
        else {
            file.create(stream, IResource.FORCE, new NullProgressMonitor());
        }

        return file.getFullPath().toString();
    }

    /// Puts `other` on this project's build path, as a required project.
    public void requires(TestJavaProject other) throws CoreException {
        List<IClasspathEntry> classpath = new ArrayList<>(List.of(this.javaProject.getRawClasspath()));
        classpath.add(JavaCore.newProjectEntry(other.project().getFullPath()));
        this.javaProject.setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());
    }

    public IProject project() {
        return this.project;
    }

    public IJavaProject javaProject() {
        return this.javaProject;
    }

    private static void createParents(IResource resource) throws CoreException {
        if (resource.getParent() instanceof IFolder folder && folder.exists() == false) {
            createParents(folder);
            folder.create(true, true, new NullProgressMonitor());
        }
    }

    @Override
    public void close() throws CoreException {
        this.project.delete(IResource.ALWAYS_DELETE_PROJECT_CONTENT | IResource.FORCE, new NullProgressMonitor());
    }
}
