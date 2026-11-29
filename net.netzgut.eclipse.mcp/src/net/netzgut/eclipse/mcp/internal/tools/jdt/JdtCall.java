package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IJavaElement;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SourceLines;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.SymbolResolver;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;

/// One call of a JDT tool: its arguments, paths, progress monitor and source lines, and the notes its result gets.
///
/// [#list] and [#single] add the notes, the files with unsaved editor changes and the path note to the result.
@NullMarked
final class JdtCall {

    private final Arguments        arguments;
    private final PathContext      paths;
    private final CallContext      context;
    private final IProgressMonitor monitor;
    private final Jobs.Deadline    deadline;
    private final SourceLines      lines = new SourceLines();
    private final List<String>     notes = new ArrayList<>();
    private final Freshness.Build  build;

    JdtCall(Arguments arguments,
            PathContext paths,
            Freshness.Build build,
            CallContext context,
            Jobs.Deadline deadline) {
        this.arguments = arguments;
        this.paths = paths;
        this.build = build;
        this.context = context;
        this.deadline = deadline;
        this.monitor = Jobs.monitor(context, deadline);
    }

    /// The note for a list the deadline cut short.
    static final String PARTIAL =
        "The time ran out, so this list is incomplete. Pass a larger timeoutSeconds, " + "up to 1800.";

    /// Runs a search that collects as it goes. When the time runs out, keeps what it found and notes that.
    void collect(Jobs.Collecting search) throws CoreException {
        if (Jobs.runUntil(this.deadline, search)) {
            note(PARTIAL);
        }
    }

    /// The end of this call's time, for work it hands to a job.
    Jobs.Deadline deadline() {
        return this.deadline;
    }

    /// The MCP call, for work that runs as a job.
    CallContext context() {
        return this.context;
    }

    Arguments arguments() {
        return this.arguments;
    }

    PathContext paths() {
        return this.paths;
    }

    IProgressMonitor monitor() {
        return this.monitor;
    }

    SourceLines lines() {
        return this.lines;
    }

    /// Refreshes every open project from disk and waits for the build, so the Java model matches the files.
    void refreshWorkspace() throws CoreException {
        this.notes.addAll(Freshness.ensureWorkspace(this.build, this.monitor));
    }

    /// Refreshes one resource from disk and waits for the build.
    void refresh(IResource resource) throws CoreException {
        this.notes.addAll(Freshness.ensure(List.of(resource), this.build, this.monitor));
    }

    /// Waits for, or runs, the build after a change this call made through the workspace, such as a refactoring. Call
    /// it outside every job.
    ///
    /// @return whether the build ran, so the problem markers belong to the changed code
    boolean buildAfterChange(Collection<IResource> resources) throws CoreException {
        List<String> added = Freshness.afterChange(resources, this.build, this.monitor);
        this.notes.addAll(added);
        return added.contains(Freshness.NOT_CHECKED) == false && added.contains(Freshness.NOT_BUILT) == false;
    }

    /// Refreshes only one file from disk, for a call that reads its text alone.
    void refreshText(IResource resource) throws CoreException {
        this.notes.addAll(Freshness.ensureText(resource, this.monitor));
    }

    /// The element the arguments name, after refreshing the workspace.
    IJavaElement symbol() throws ToolFailure, CoreException {
        SymbolAddress address = SymbolAddress.from(this.arguments);
        refreshWorkspace();
        return SymbolResolver.resolve(address, this.paths, this.lines, this.monitor);
    }

    JavaElements.Located locate(IJavaElement element) throws CoreException {
        return JavaElements.locate(element, this.paths, this.lines);
    }

    void note(String text) {
        this.notes.add(text);
    }

    /// Builds a list result with the call's notes.
    <T> ToolResult list(ListResult<T> result) {
        result.unsavedFiles(unsavedFiles());
        allNotes().forEach(result::note);
        return result.build();
    }

    /// The call's notes, the path note included.
    List<String> notes() {
        return allNotes();
    }

    /// A single result with the call's notes appended to the text and to `notes`.
    ToolResult single(String text, //
                      JsonObject json) {
        StringBuilder full = new StringBuilder(text);
        List<String> unsaved = unsavedFiles();
        if (unsaved.isEmpty() == false) {
            full.append("\nUnsaved changes in the editor, results may differ from the files on disk: ")
                .append(String.join(", ", unsaved));
            json.add("unsavedFiles", strings(unsaved));
        }

        List<String> all = allNotes();
        if (all.isEmpty() == false) {
            all.forEach(note -> full.append('\n').append(note));
            json.add("notes", strings(all));
        }

        return ToolResult.of(full.toString(), json);
    }

    private List<String> unsavedFiles() {
        return UnsavedFiles.hostPaths() //
                           .stream() //
                           .map(this.paths::output) //
                           .toList();
    }

    private List<String> allNotes() {
        List<String> all = new ArrayList<>(this.notes);
        String pathNote = this.paths.note();
        if (pathNote != null) {
            all.add(pathNote);
        }

        return all;
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }
}
