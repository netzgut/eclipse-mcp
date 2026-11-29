package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.core.IClasspathContainer;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IVMInstall;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Globs;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `get_classpath`: the build path of a Java project as Eclipse compiles it, with every container resolved.
@NullMarked
public final class GetClasspathTool extends BaseTool {

    /// One entry of the build path.
    ///
    /// @param kind      `source`, `library`, `project`, `jre` or `unresolved`
    /// @param name      the last segment of the path, such as a jar's file name or a project's name
    /// @param container the container the entry comes from, such as `Project and External Dependencies`
    /// @param output    the output folder of a source folder with its own
    /// @param sources    the source attachment of a library, absent when it is the library itself
    /// @param clientPath false when `path` is a path on the Eclipse host that no mapping covers
    record Entry(String kind,
                 String name,
                 String path,
                 @Nullable String container,
                 @Nullable String output,
                 @Nullable String sources,
                 boolean test,
                 boolean missing,
                 boolean clientPath) {
    }

    /// Entries per page. A plug-in project has over a hundred, each with a long host path.
    static final int PAGE_SIZE = 50;

    private static final String NAME  = "get_classpath";
    private static final String TITLE = "Get Classpath";

    private static final String DESCRIPTION =
        "Shows the build path of a Java project as Eclipse compiles it: source folders, libraries, required "
                                              + "projects and the JRE. Containers such as Gradle or Maven dependencies are resolved into their "
                                              + "jars, with the container's name. A library shows its source attachment, and missing marks an "
                                              + "entry that is not on disk. filter keeps the entries whose name matches a glob, such as "
                                              + "*jackson*. A Gradle or Maven project shows the state of its last sync_gradle or sync_maven.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "A Java project, or any file or folder in it; absolute client path or /project/... path"},
           "filter": {"type": "string", "description": "Glob on the entry name, such as *jackson* or junit-*.jar; * and ? only"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final String ENTRY_SCHEMA =
        """
        {"type": "object", "properties": {
           "kind": {"type": "string", "enum": ["source", "library", "project", "jre", "unresolved"]},
           "name": {"type": "string", "description": "File name of a jar, name of a project or folder"},
           "path": {"type": "string"},
           "container": {"type": "string", "description": "The container the entry comes from"},
           "output": {"type": "string", "description": "Output folder of a source folder with its own"},
           "sources": {"type": "string", "description": "Source attachment of a library"},
           "test": {"type": "boolean", "description": "Present and true for test code only"},
           "missing": {"type": "boolean", "description": "Present and true when the entry is not on disk"},
           "clientPath": {"type": "boolean", "description": "false when path is a path on the Eclipse host"}},
         "required": ["kind", "name", "path"]}
        """;

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    private final Environment environment;

    public GetClasspathTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    private static JsonObject outputSchema() {
        JsonObject schema = ListResult.outputSchema("entries", ENTRY_SCHEMA);
        JsonObject properties = schema.getAsJsonObject("properties");
        properties.add("project", JsonParser.parseString("""
                                                         {"type": "string"}"""));
        properties.add("output", JsonParser.parseString("""
                                                        {"type": "string", "description": "Default output folder"}"""));
        properties.add("javaVersion", JsonParser.parseString("""
                                                             {"type": "string", "description": "Compiler compliance level"}"""));
        schema.getAsJsonArray("required").add("project");
        return schema;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        String path = arguments.string("path");
        PathContext paths = this.environment.paths();
        IProject project = paths.resource(path).getProject();
        if (project == null || project.isOpen() == false) {
            throw new ToolFailure(path + " is not inside an open project.");
        }

        if (hasJavaNature(project) == false) {
            throw new ToolFailure(project.getName() + " is not a Java project.");
        }

        IJavaProject javaProject = JavaCore.create(project);

        List<Entry> all;
        String output;
        try {
            all = entries(javaProject, paths);
            output = paths.output(workspaceResource(javaProject.getOutputLocation()));
        }
        catch (CoreException e) {
            throw new ToolFailure("The build path of %s cannot be read: %s".formatted(project.getName(), e.getMessage()));
        }

        String filter = arguments.optionalString("filter");
        List<Entry> matching = all.stream() //
                                  .filter(entry -> filter == null || Globs.matches(filter, entry.name()))
                                  .toList();
        long missing = matching.stream().filter(Entry::missing).count();

        String javaVersion = javaProject.getOption(JavaCore.COMPILER_COMPLIANCE, true);
        String summary = "%s: %d entries, output %s".formatted(project.getName(), matching.size(), output);
        if (javaVersion != null) {
            summary += ", Java " + javaVersion;
        }

        if (missing > 0) {
            summary += ", %d missing".formatted(missing);
        }

        ListResult<Entry> result = ListResult.of(Page.of(matching, arguments, PAGE_SIZE), "entries")
                                             .summary(summary)
                                             .line(GetClasspathTool::line)
                                             .json(GetClasspathTool::json)
                                             .extra("project", new JsonPrimitive(project.getName()))
                                             .extra("output", new JsonPrimitive(output));
        if (javaVersion != null) {
            result.extra("javaVersion", new JsonPrimitive(javaVersion));
        }

        String note = paths.note();
        if (note != null) {
            result.note(note);
        }

        return result.build();
    }

    private static boolean hasJavaNature(IProject project) {
        try {
            return project.hasNature(JavaCore.NATURE_ID);
        }
        catch (CoreException _) {
            return false;
        }
    }

    /// The entries in build path order, each container replaced by its own entries.
    private static List<Entry> entries(IJavaProject javaProject, //
                                       PathContext paths) throws CoreException {
        List<Entry> entries = new ArrayList<>();
        for (IClasspathEntry raw : javaProject.getRawClasspath()) {
            switch (raw.getEntryKind()) {
                case IClasspathEntry.CPE_CONTAINER -> entries.addAll(container(raw, javaProject, paths));
                case IClasspathEntry.CPE_VARIABLE -> {
                    IClasspathEntry resolved = JavaCore.getResolvedClasspathEntry(raw);
                    entries.add(resolved != null ? entry(resolved, null, false, paths) : unresolved(raw, null));
                }
                default -> entries.add(entry(raw, null, false, paths));
            }
        }

        return entries;
    }

    private static List<Entry> container(IClasspathEntry raw, //
                                         IJavaProject javaProject,
                                         PathContext paths) throws CoreException {
        IClasspathContainer container = JavaCore.getClasspathContainer(raw.getPath(), javaProject);
        if (container == null) {
            return List.of(unresolved(raw, null));
        }

        String description = container.getDescription();
        if (JavaRuntime.JRE_CONTAINER.equals(raw.getPath().segment(0))) {
            return List.of(jre(javaProject, description, paths));
        }

        List<Entry> entries = new ArrayList<>();
        for (IClasspathEntry child : container.getClasspathEntries()) {
            entries.add(entry(child, description, raw.isTest(), paths));
        }

        return entries;
    }

    /// The JRE as one entry: its name and install folder, not the modules inside it.
    private static Entry jre(IJavaProject javaProject, //
                             String description,
                             PathContext paths) throws CoreException {
        IVMInstall vm = JavaRuntime.getVMInstall(javaProject);
        if (vm == null || vm.getInstallLocation() == null) {
            return new Entry("jre", description, description, null, null, null, false, true, true);
        }

        PathMapper.Output location = paths.outputHost(vm.getInstallLocation().getAbsolutePath());
        return new Entry("jre",
                         vm.getName(),
                         location.path(),
                         description,
                         null,
                         null,
                         false,
                         false,
                         location.clientForm());
    }

    private static Entry entry(IClasspathEntry entry, //
                               @Nullable String container,
                               boolean testContainer,
                               PathContext paths) {
        IPath path = entry.getPath();
        boolean test = testContainer || entry.isTest();
        return switch (entry.getEntryKind()) {
            case IClasspathEntry.CPE_SOURCE -> {
                IPath output = entry.getOutputLocation();
                IResource folder = workspaceResource(path);
                yield new Entry("source",
                                path.lastSegment(),
                                paths.output(folder),
                                container,
                                output != null ? paths.output(workspaceResource(output)) : null,
                                null,
                                test,
                                folder.exists() == false,
                                true);
            }
            case IClasspathEntry.CPE_PROJECT -> {
                IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(path.lastSegment());
                yield new Entry("project",
                                project.getName(),
                                paths.output(project),
                                container,
                                null,
                                null,
                                test,
                                project.isOpen() == false,
                                true);
            }
            case IClasspathEntry.CPE_LIBRARY -> {
                PathMapper.Output library = libraryPath(path, paths);
                IPath attachment = entry.getSourceAttachmentPath();
                String sources = null;
                if (attachment != null && attachment.isEmpty() == false && attachment.equals(path) == false) {
                    sources = libraryPath(attachment, paths).path();
                }

                yield new Entry("library",
                                path.lastSegment(),
                                library.path(),
                                container,
                                null,
                                sources,
                                test,
                                exists(path) == false,
                                library.clientForm());
            }
            default -> unresolved(entry, container);
        };
    }

    private static Entry unresolved(IClasspathEntry entry, //
                                    @Nullable String container) {
        String path = entry.getPath().toString();
        return new Entry("unresolved", path, path, container, null, null, entry.isTest(), true, true);
    }

    /// A library's path: a workspace path for a jar inside a project, the host path otherwise.
    private static PathMapper.Output libraryPath(IPath path, //
                                                 PathContext paths) {
        IResource member = ResourcesPlugin.getWorkspace().getRoot().findMember(path);
        if (member != null) {
            return new PathMapper.Output(paths.output(member), true);
        }

        return paths.outputHost(path.toOSString());
    }

    private static boolean exists(IPath path) {
        if (ResourcesPlugin.getWorkspace().getRoot().findMember(path) != null) {
            return true;
        }

        return path.toFile().exists();
    }

    /// The workspace resource for a workspace path, whether or not it exists.
    private static IResource workspaceResource(IPath path) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        if (path.segmentCount() == 1) {
            return root.getProject(path.lastSegment());
        }

        return root.getFolder(path);
    }

    private static String line(Entry entry) {
        StringBuilder line = new StringBuilder(entry.kind()).append(' ').append(entry.path());
        if (entry.kind().equals("jre")) {
            line.append(" (").append(entry.name()).append(')');
        }

        if (entry.output() != null) {
            line.append(" -> ").append(entry.output());
        }

        if (entry.sources() != null) {
            line.append(" sources ").append(entry.sources());
        }

        if (entry.container() != null) {
            line.append(" [").append(entry.container()).append(']');
        }

        if (entry.test()) {
            line.append(" test");
        }

        if (entry.missing()) {
            line.append(" MISSING");
        }

        return line.toString();
    }

    private static JsonObject json(Entry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", entry.kind());
        json.addProperty("name", entry.name());
        json.addProperty("path", entry.path());
        if (entry.container() != null) {
            json.addProperty("container", entry.container());
        }

        if (entry.output() != null) {
            json.addProperty("output", entry.output());
        }

        if (entry.sources() != null) {
            json.addProperty("sources", entry.sources());
        }

        if (entry.test()) {
            json.addProperty("test", true);
        }

        if (entry.missing()) {
            json.addProperty("missing", true);
        }

        if (entry.clientPath() == false) {
            json.addProperty("clientPath", false);
        }

        return json;
    }
}
