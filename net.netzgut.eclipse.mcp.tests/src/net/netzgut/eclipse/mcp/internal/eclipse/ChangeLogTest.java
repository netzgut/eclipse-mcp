package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

@NullMarked
class ChangeLogTest {

    private final TestWorkspace workspace = new TestWorkspace();

    @AfterEach
    void cleanUp() throws CoreException {
        this.workspace.close();
    }

    @Test
    void shouldNameThePhasePathAndKindOfEachChange() throws CoreException, IOException {
        // ARRANGE
        IProject project = this.workspace.project("changes-a");
        TestWorkspace.writeOnDisk(project, "A.txt", "a");
        IFile file = project.getFile("A.txt");
        List<String> entries;

        // ACT
        try (ChangeLog log = ChangeLog.record(ResourcesPlugin.getWorkspace())) {
            project.refreshLocal(IResource.DEPTH_ONE, new NullProgressMonitor());
            log.phase("build");
            file.setContents(new ByteArrayInputStream("b".getBytes(StandardCharsets.UTF_8)),
                             IResource.FORCE,
                             new NullProgressMonitor());
            entries = log.entries();
        }

        // ASSERT
        assertEquals(List.of("refresh /changes-a/A.txt added", "build /changes-a/A.txt content"), entries);
    }
}
