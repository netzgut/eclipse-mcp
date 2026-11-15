package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.text.BadLocationException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;

/// The workspace adapters against the test workbench's real workspace.
@NullMarked
class WorkspaceAdaptersTest {

    private final TestWorkspace workspace = new TestWorkspace();

    @AfterEach
    void cleanUp() throws CoreException {
        this.workspace.close();
    }

    @Nested
    class Paths {

        @Test
        void shouldResolveAWorkspacePath() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-a");
            TestWorkspace.writeOnDisk(project, "src/A.txt", "a");
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT
            IResource resource = paths.resource("/paths-a/src/A.txt");

            // ASSERT
            assertEquals("/paths-a/src/A.txt", resource.getFullPath().toString());
        }

        @Test
        void shouldAnswerInTheFormTheClientUsed() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-b");
            Path file = TestWorkspace.writeOnDisk(project, "src/B.txt", "b");
            PathContext paths = PathContext.forWorkspace(List.of());
            IResource resource = paths.resource(file.toString());

            // ACT
            String output = paths.output(resource);

            // ASSERT
            assertEquals(file.toString(), output);
            assertNull(paths.note());
        }

        @Test
        void shouldFallBackToWorkspacePathsWithANote() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-c");
            Path file = TestWorkspace.writeOnDisk(project, "C.txt", "c");
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT
            String output = paths.output(file.toString());

            // ASSERT
            assertEquals("/paths-c/C.txt", output);
            assertTrue(paths.note() != null);
        }

        @Test
        void shouldRefuseAPathOutsideEveryProject() {
            // ARRANGE
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT & ASSERT
            assertThrows(ToolFailure.class, () -> paths.resource("/nowhere/at/all.txt"));
        }

        @Test
        void shouldResolveAFileToItsInnermostProject() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject outer = WorkspaceAdaptersTest.this.workspace.project("nest-outer");
            IProject inner = WorkspaceAdaptersTest.this.workspace.nested("nest-inner", outer, "inner");
            Path file = TestWorkspace.writeOnDisk(inner, "src/I.txt", "i");
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT
            IResource resource = paths.resource(file.toString());

            // ASSERT
            assertEquals("nest-inner", resource.getProject().getName());
        }

        @Test
        void shouldUseTheCaseOnDiskOnACaseInsensitiveFileSystem() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-case");
            Path file = TestWorkspace.writeOnDisk(project, "Upper.txt", "u");
            assumeTrue(Files.exists(file.resolveSibling("upper.txt")), "The file system is case-sensitive");
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT
            IResource resource = paths.resource(file.resolveSibling("upper.txt").toString());

            // ASSERT
            assertEquals("Upper.txt", resource.getName());
        }

        @Test
        void shouldNameAClosedProject() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-closed");
            Path file = TestWorkspace.writeOnDisk(project, "F.txt", "f");
            PathContext paths = PathContext.forWorkspace(List.of(new PathMapping("/c", file.getParent().toString())));
            project.close(new NullProgressMonitor());

            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> paths.resource("/c/F.txt"));

            // ASSERT
            assertTrue(failure.getMessage().contains("closed"), failure.getMessage());
        }

        @Test
        void shouldRefuseAPathThatLeavesItsProjectThroughALink() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-link");
            Path outside = Files.createTempDirectory("outside-");
            Files.writeString(outside.resolve("secret.txt"), "s");
            Path projectFolder = Path.of(String.valueOf(project.getLocation()));
            Files.createSymbolicLink(projectFolder.resolve("escape"), outside);
            PathContext paths = PathContext.forWorkspace(List.of());
            try {
                // ACT
                ToolFailure failure =
                    assertThrows(ToolFailure.class, () -> paths.resource("/paths-link/escape/secret.txt"));

                // ASSERT
                assertTrue(failure.getMessage().contains("escape"), failure.getMessage());
            }
            finally {
                Files.delete(projectFolder.resolve("escape"));
                Files.delete(outside.resolve("secret.txt"));
                Files.delete(outside);
            }
        }

        @Test
        void shouldAcceptALinkThatStaysInsideItsProject() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("paths-inner-link");
            Path target = TestWorkspace.writeOnDisk(project, "real/R.txt", "r");
            Path projectFolder = Path.of(String.valueOf(project.getLocation()));
            Files.createSymbolicLink(projectFolder.resolve("alias"), target.getParent());
            PathContext paths = PathContext.forWorkspace(List.of());

            // ACT
            IResource resource = paths.resource("/paths-inner-link/alias/R.txt");

            // ASSERT
            assertEquals("/paths-inner-link/alias/R.txt", resource.getFullPath().toString());
        }
    }

    @Nested
    class Fresh {

        @Test
        void shouldMakeAFileWrittenOnDiskKnownToTheWorkspace() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("fresh-a");
            TestWorkspace.writeOnDisk(project, "new/N.txt", "n");
            IResource resource = PathContext.forWorkspace(List.of()).resource("/fresh-a/new/N.txt");
            assertFalse(resource.exists());

            // ACT
            List<String> notes =
                Freshness.ensure(List.of(resource), Freshness.Build.ALLOWED, new NullProgressMonitor());

            // ASSERT
            assertTrue(resource.exists());
            assertEquals(List.of(), notes);
        }

        @Test
        void shouldBuildAndSaySoWhenAutoBuildIsOff() throws CoreException, IOException {
            // ARRANGE
            try (TestJavaProject project = new TestJavaProject("fresh-b")) {
                TestWorkspace.setAutoBuilding(false);
                try {
                    TestWorkspace.writeOnDisk(project.project(), "src/b/B.java", "package b;\n\npublic class B {\n}\n");

                    // ACT
                    List<String> notes = Freshness.ensure(List.of(project.project()),
                                                          Freshness.Build.ALLOWED,
                                                          new NullProgressMonitor());

                    // ASSERT
                    assertTrue(project.project().getFile("bin/b/B.class").exists(), "No build ran");
                    assertEquals(1, notes.size());
                    assertTrue(notes.getFirst().contains("fresh-b"), notes.getFirst());
                }
                finally {
                    TestWorkspace.setAutoBuilding(true);
                }
            }
        }

        @Test
        void shouldNotSitOutTheAutoBuildDelay() throws CoreException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("fresh-delay");
            IFile file = project.getFile("D.txt");
            // Any workspace operation schedules the auto-build after a delay of at least 100 ms
            file.create(new ByteArrayInputStream("d".getBytes(StandardCharsets.UTF_8)),
                        true,
                        new NullProgressMonitor());

            // ACT
            long start = System.nanoTime();
            List<String> notes = Freshness.ensure(List.of(file), Freshness.Build.ALLOWED, new NullProgressMonitor());
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            // ASSERT
            assertTrue(millis < 80, "The call waited " + millis + " ms for an auto-build with nothing to do");
            assertEquals(List.of(), notes);
        }

        @Test
        void shouldWaitForTheAutoBuild() throws CoreException, IOException {
            // ARRANGE
            try (TestJavaProject project = new TestJavaProject("fresh-auto")) {
                TestWorkspace.writeOnDisk(project.project(), "src/a/A.java", "package a;\n\npublic class A {\n}\n");

                // ACT
                List<String> notes =
                    Freshness.ensure(List.of(project.project()), Freshness.Build.ALLOWED, new NullProgressMonitor());

                // ASSERT
                assertTrue(project.project().getFile("bin/a/A.class").exists(), "The auto-build was not waited for");
                assertEquals(List.of(), notes);
            }
        }
    }

    @Nested
    class FreshDependencies {

        @Test
        void shouldRefreshAndBuildTheProjectsAProjectRequires() throws CoreException, IOException {
            // ARRANGE
            try (TestJavaProject core = new TestJavaProject("fresh-core");
                 TestJavaProject web = new TestJavaProject("fresh-web")) {
                core.write("core/Api.java", "package core;\n\npublic class Api {\n}\n");
                web.requires(core);
                TestWorkspace.setAutoBuilding(false);
                try {
                    TestWorkspace.writeOnDisk(core.project(),
                                              "src/core/Late.java",
                                              "package core;\n\npublic class Late {\n}\n");

                    // ACT
                    List<String> notes =
                        Freshness.ensure(List.of(web.project()), Freshness.Build.ALLOWED, new NullProgressMonitor());

                    // ASSERT
                    assertTrue(core.project().getFile("src/core/Late.java").exists());
                    assertTrue(core.project().getFile("bin/core/Late.class").exists());
                    assertTrue(notes.getFirst().contains("fresh-core"), notes.toString());
                }
                finally {
                    TestWorkspace.setAutoBuilding(true);
                }
            }
        }
    }

    @Nested
    class FreshCode {

        @Test
        void shouldRefreshANewFolderButNotADerivedOne() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("code-a");
            project.getFolder("build").create(true, true, new NullProgressMonitor());
            project.getFolder("build").setDerived(true, new NullProgressMonitor());
            TestWorkspace.writeOnDisk(project, "build/Out.txt", "out");
            TestWorkspace.writeOnDisk(project, "src/a/A.txt", "a");

            // ACT
            List<String> notes = Freshness.ensure(List.of(project), Freshness.Build.ALLOWED, new NullProgressMonitor());

            // ASSERT
            assertTrue(project.getFile("src/a/A.txt").exists(), "A new source folder was missed");
            assertFalse(project.getFile("build/Out.txt").exists(), "A derived folder was refreshed");
            assertEquals(List.of(), notes);
        }

        @Test
        void shouldSkipTheCachesOfGitAndGradle() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("code-caches");
            TestWorkspace.writeOnDisk(project, ".git/HEAD", "ref");
            TestWorkspace.writeOnDisk(project, ".gradle/9.8.1/checksums/checksums.lock", "lock");

            // ACT
            Freshness.ensure(List.of(project), Freshness.Build.ALLOWED, new NullProgressMonitor());

            // ASSERT
            assertFalse(project.getFile(".git/HEAD").exists(), ".git was walked");
            assertFalse(project.getFile(".gradle/9.8.1/checksums/checksums.lock").exists(), ".gradle was walked");
        }

        @Test
        void shouldLeaveANestedProjectToItself() throws CoreException, IOException {
            // ARRANGE
            IProject outer = WorkspaceAdaptersTest.this.workspace.project("code-outer");
            WorkspaceAdaptersTest.this.workspace.nested("code-inner", outer, "inner");
            TestWorkspace.writeOnDisk(outer, "inner/src/I.txt", "i");

            // ACT
            Freshness.ensure(List.of(outer), Freshness.Build.ALLOWED, new NullProgressMonitor());

            // ASSERT
            assertTrue(outer.getFolder("inner").exists());
            assertFalse(outer.getFile("inner/src/I.txt").exists(), "The nested project was walked through its parent");
        }

        @Test
        void shouldRefreshEverythingWhenAsked() throws CoreException, IOException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("code-all");
            project.getFolder("build").create(true, true, new NullProgressMonitor());
            project.getFolder("build").setDerived(true, new NullProgressMonitor());
            TestWorkspace.writeOnDisk(project, "build/Out.txt", "out");

            // ACT
            Freshness.ensure(List.of(project),
                             Freshness.Reach.EVERYTHING,
                             Freshness.Build.ALLOWED,
                             new NullProgressMonitor());

            // ASSERT
            assertTrue(project.getFile("build/Out.txt").exists());
        }
    }

    @Nested
    class FreshText {

        @Test
        void shouldRefreshOnlyTheFileAndNotBuild() throws CoreException, IOException, ToolFailure {
            // ARRANGE
            try (TestJavaProject core = new TestJavaProject("text-core");
                 TestJavaProject web = new TestJavaProject("text-web")) {
                web.requires(core);
                TestWorkspace.setAutoBuilding(false);
                try {
                    TestWorkspace.writeOnDisk(core.project(),
                                              "src/core/Late.java",
                                              "package core;\n\npublic class Late {\n}\n");
                    TestWorkspace.writeOnDisk(web.project(),
                                              "src/web/Page.java",
                                              "package web;\n\npublic class Page {\n}\n");
                    IResource page = PathContext.forWorkspace(List.of()).resource("/text-web/src/web/Page.java");

                    // ACT
                    List<String> notes = Freshness.ensureText(page, new NullProgressMonitor());

                    // ASSERT
                    assertTrue(page.exists());
                    assertFalse(core.project().getFile("src/core/Late.java").exists(),
                                "A required project was refreshed");
                    assertFalse(web.project().getFile("bin/web/Page.class").exists(), "A build ran");
                    assertEquals(List.of(), notes);
                }
                finally {
                    TestWorkspace.setAutoBuilding(true);
                }
            }
        }
    }

    @Nested
    class FreshDuringABuild {

        @Test
        void shouldNotWaitForARunningBuild() throws CoreException, IOException, InterruptedException, ToolFailure {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("fresh-busy");
            TestWorkspace.writeOnDisk(project, "B.txt", "b");
            IResource resource = PathContext.forWorkspace(List.of()).resource("/fresh-busy/B.txt");
            CountDownLatch building = new CountDownLatch(1);
            Job build = Job.create("long build", monitor -> {
                building.countDown();
                try {
                    Thread.sleep(3000);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            });
            build.setRule(ResourcesPlugin.getWorkspace().getRuleFactory().buildRule());
            build.schedule();
            assertTrue(building.await(5, TimeUnit.SECONDS));

            // ACT
            long start = System.nanoTime();
            List<String> notes =
                Freshness.ensure(List.of(resource), Freshness.Build.ALLOWED, new NullProgressMonitor());
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            build.join();

            // ASSERT
            assertTrue(millis < 1500, "The read waited " + millis + " ms for the build. Notes: " + notes);
            assertEquals(List.of(Freshness.BUSY), notes);
        }
    }

    @Nested
    class FreshWithoutBuildTier {

        @Test
        void shouldNotBuildAndSayResultsMayBeStale() throws CoreException, IOException {
            // ARRANGE
            try (TestJavaProject project = new TestJavaProject("fresh-c")) {
                TestWorkspace.setAutoBuilding(false);
                try {
                    TestWorkspace.writeOnDisk(project.project(), "src/c/C.java", "package c;\n\npublic class C {\n}\n");

                    // ACT
                    List<String> notes = Freshness.ensure(List.of(project.project()),
                                                          Freshness.Build.NOT_ALLOWED,
                                                          new NullProgressMonitor());

                    // ASSERT
                    assertTrue(project.project().getFile("src/c/C.java").exists(), "No refresh ran");
                    assertFalse(project.project().getFile("bin/c/C.class").exists(), "A build ran");
                    assertEquals(List.of(Freshness.NOT_BUILT), notes);
                }
                finally {
                    TestWorkspace.setAutoBuilding(true);
                }
            }
        }
    }

    @Nested
    class Unsaved {

        @Test
        void shouldListAFileWithADirtyBuffer() throws CoreException, IOException, BadLocationException {
            // ARRANGE
            IProject project = WorkspaceAdaptersTest.this.workspace.project("unsaved-a");
            Path onDisk = TestWorkspace.writeOnDisk(project, "D.txt", "d");
            project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            IFile file = project.getFile("D.txt");
            ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
            IPath fullPath = file.getFullPath();
            manager.connect(fullPath, LocationKind.IFILE, new NullProgressMonitor());
            try {
                ITextFileBuffer buffer = manager.getTextFileBuffer(fullPath, LocationKind.IFILE);
                assertInstanceOf(ITextFileBuffer.class, buffer).getDocument().replace(0, 0, "changed ");

                // ACT
                List<String> unsaved = UnsavedFiles.hostPaths();

                // ASSERT
                assertEquals(List.of(onDisk.toString()), unsaved);
            }
            finally {
                manager.disconnect(fullPath, LocationKind.IFILE, new NullProgressMonitor());
            }
        }
    }
}
