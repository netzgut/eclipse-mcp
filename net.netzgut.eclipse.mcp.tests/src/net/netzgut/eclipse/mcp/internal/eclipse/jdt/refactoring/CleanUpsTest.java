package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.service.prefs.BackingStoreException;

import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;

/// Clean Up against the JDT of the running Eclipse. An update that changes its internal classes fails here.
@NullMarked
class CleanUpsTest {

    static final String BUILT_IN = "Eclipse [built-in]";

    private static final String UNUSED = """
        package com.example;

        import java.util.List;

        public class Unused {
        }
        """;

    private @Nullable TestJavaProject project;

    @BeforeEach
    void createProject() throws CoreException {
        TestJavaProject created = new TestJavaProject("clean-ups");
        created.write("com/example/Unused.java", UNUSED);
        this.project = created;
    }

    @AfterEach
    void deleteProject() throws CoreException {
        if (this.project != null) {
            this.project.close();
        }
    }

    @Test
    void shouldFindTheBuiltInProfileByName() {
        // ACT
        Map<String, String> settings = CleanUps.profile(BUILT_IN, List.of());

        // ASSERT
        assertNotNull(settings);
        assertTrue(CleanUps.profileNames(List.of()).contains(BUILT_IN), CleanUps.profileNames(List.of()).toString());
        assertNull(CleanUps.profile("No such profile", List.of()));
    }

    @Test
    void shouldNameTheWorkspaceProfileOfAProjectWithoutItsOwn() {
        // ACT
        String name = CleanUps.profileName(project().javaProject());

        // ASSERT
        assertEquals(BUILT_IN, name);
    }

    @Test
    void shouldNameTheProjectsOwnProfile() throws BackingStoreException {
        // ARRANGE
        IEclipsePreferences preferences = new ProjectScope(project().project()).getNode("org.eclipse.jdt.ui");
        preferences.put("cleanup_profile", "_Team");
        preferences.flush();

        // ACT
        String name = CleanUps.profileName(project().javaProject());

        // ASSERT
        assertEquals("Team", name);
    }

    @Test
    void shouldRemoveAnUnusedImportWithTheBuiltInProfile() throws CoreException {
        // ARRANGE
        ICompilationUnit unit = (ICompilationUnit) project().javaProject().findType("com.example.Unused").getParent();
        CleanUps.Run run = CleanUps.refactoring(List.of(unit), CleanUps.profile(BUILT_IN, List.of()));

        // ACT
        RefactoringStatus status = run.checkAllConditions(new NullProgressMonitor());

        // ASSERT
        assertTrue(status.isOK(), status.toString());
        String text = preview(run.createChange(new NullProgressMonitor()));
        assertTrue(text.contains("import") == false, text);
        assertEquals(1, run.files().values().stream().mapToInt(Integer::intValue).max().orElse(0), run.files().toString());
    }

    private static String preview(Change change) throws CoreException {
        if (change instanceof CompositeChange composite) {
            return preview(composite.getChildren()[0]);
        }

        return ((CompilationUnitChange) change).getPreviewContent(new NullProgressMonitor());
    }

    private TestJavaProject project() {
        TestJavaProject current = this.project;
        if (current == null) {
            throw new IllegalStateException("No project");
        }
        return current;
    }
}
