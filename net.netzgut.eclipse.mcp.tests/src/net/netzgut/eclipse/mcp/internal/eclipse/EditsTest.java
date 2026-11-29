package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.NullChange;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.ltk.core.refactoring.TextFileChange;
import org.eclipse.text.edits.ReplaceEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Applying a change on the workspace.
@NullMarked
class EditsTest {

    private final TestWorkspace workspace = new TestWorkspace();

    @AfterEach
    void deleteProjects() throws CoreException {
        this.workspace.close();
    }

    @Test
    void shouldApplyEveryFileOnceStartedAlthoughTheCallIsCancelled() throws CoreException, ToolFailure {
        // ARRANGE
        IProject project = this.workspace.project("edits-cancel");
        IFile first = file(project, "first.txt", "one");
        IFile second = file(project, "second.txt", "two");
        NullProgressMonitor call = new NullProgressMonitor();
        CompositeChange change = new CompositeChange("Both");
        change.add(replace(first, "ONE"));
        change.add(new CancelCall(call));
        change.add(replace(second, "TWO"));

        // ACT
        Edits.perform(change, "Both", ResourcesPlugin.getWorkspace().getRoot(), call);

        // ASSERT
        assertEquals("ONE", Edits.read(first));
        assertEquals("TWO", Edits.read(second));
    }

    /// A step that cancels the call while the change runs, as a deadline that passes does.
    private static final class CancelCall extends Change {

        private final IProgressMonitor call;

        CancelCall(IProgressMonitor call) {
            this.call = call;
        }

        @Override
        public String getName() {
            return "Cancel the call";
        }

        @Override
        public void initializeValidationData(@Nullable IProgressMonitor monitor) {
            // Nothing to validate
        }

        @Override
        public RefactoringStatus isValid(@Nullable IProgressMonitor monitor) {
            return new RefactoringStatus();
        }

        @Override
        public @Nullable Change perform(@Nullable IProgressMonitor monitor) {
            this.call.setCanceled(true);
            return new NullChange();
        }

        @Override
        public @Nullable Object getModifiedElement() {
            return null;
        }
    }

    private static IFile file(IProject project, //
                              String name,
                              String content) throws CoreException {
        IFile file = project.getFile(name);
        file.create(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), true, null);
        file.setCharset(StandardCharsets.UTF_8.name(), null);
        return file;
    }

    private static TextFileChange replace(IFile file, //
                                          String content) {
        TextFileChange change = new TextFileChange(file.getName(), file);
        change.setEdit(new ReplaceEdit(0, 3, content));
        return change;
    }
}
