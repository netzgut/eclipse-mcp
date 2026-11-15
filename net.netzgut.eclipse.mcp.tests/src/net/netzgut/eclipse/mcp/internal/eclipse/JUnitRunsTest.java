package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.junit.JUnitCore;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;

@NullMarked
class JUnitRunsTest {

    @ParameterizedTest
    @CsvSource({ "junit-jupiter-api-6.1.3.jar,6",
                 "junit-jupiter-api_5.11.0.jar,5",
                 "junit-platform-commons-1.10.2.jar,1",
                 "junit-jupiter-api.jar,-1" })
    void shouldReadTheMajorVersionOfAJar(String fileName, int major) {
        assertEquals(major, JUnitRuns.majorVersion(fileName));
    }

    @Test
    void shouldRefuseAProjectWithOnlyJUnit4() throws CoreException {
        try (TestJavaProject project = new TestJavaProject("junit-four", JUnitCore.JUNIT4_CONTAINER_PATH)) {
            ToolFailure failure = assertThrows(ToolFailure.class, () -> JUnitRuns.testKind(project.javaProject()));
            assertEquals("There is no JUnit 5 or 6 on the build path of junit-four.", failure.getMessage());
        }
    }

    /// The JUnit 5 container of the test runtime holds no Jupiter, so a source root named like the JUnit 5 jar stands
    /// in for it: detection reads the type and the version in the root's name.
    @Test
    void shouldDetectJUnit5() throws CoreException, ToolFailure {
        try (TestJavaProject project = new TestJavaProject("junit-five")) {
            IFolder root = project.project().getFolder("junit-jupiter-api-5.11.0");
            root.create(true, true, new NullProgressMonitor());
            IFolder api = root.getFolder("org");
            api.create(true, true, new NullProgressMonitor());
            api = api.getFolder("junit");
            api.create(true, true, new NullProgressMonitor());
            api = api.getFolder("jupiter");
            api.create(true, true, new NullProgressMonitor());
            api = api.getFolder("api");
            api.create(true, true, new NullProgressMonitor());
            api.getFile("Test.java")
               .create(new ByteArrayInputStream("package org.junit.jupiter.api;\n\npublic @interface Test {\n}\n".getBytes(StandardCharsets.UTF_8)),
                       true,
                       new NullProgressMonitor());
            IJavaProject javaProject = project.javaProject();
            List<IClasspathEntry> classpath = new ArrayList<>(List.of(javaProject.getRawClasspath()));
            classpath.add(JavaCore.newSourceEntry(root.getFullPath()));
            javaProject.setRawClasspath(classpath.toArray(IClasspathEntry[]::new), new NullProgressMonitor());

            assertEquals(JUnitRuns.JUNIT5, JUnitRuns.testKind(javaProject));
        }
    }

    @Test
    void shouldDetectJUnit6() throws CoreException, ToolFailure {
        try (TestJavaProject project = new TestJavaProject("junit-six", true)) {
            assertEquals(JUnitRuns.JUNIT6, JUnitRuns.testKind(project.javaProject()));
        }
    }

    @Test
    void shouldRefuseAProjectWithoutJUnit() throws CoreException {
        try (TestJavaProject project = new TestJavaProject("junit-none")) {
            assertThrows(ToolFailure.class, () -> JUnitRuns.testKind(project.javaProject()));
        }
    }

    @Test
    void shouldDropTheFramesOfJUnitAndReflection() {
        // ARRANGE
        String trace = """
            org.opentest4j.AssertionFailedError: values differ ==> expected: <a> but was: <b>
            \tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:42)
            \tat tests.SampleTest.fails(SampleTest.java:12)
            \tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
            \tat org.eclipse.jdt.internal.junit6.runner.JUnit6TestReference.run(JUnit6TestReference.java:99)
            """;

        // ACT
        String trimmed = JUnitRuns.trimTrace(trace);

        // ASSERT
        assertEquals("""
            org.opentest4j.AssertionFailedError: values differ ==> expected: <a> but was: <b>
            \tat tests.SampleTest.fails(SampleTest.java:12)""", trimmed);
    }
}
