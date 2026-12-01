package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.MemberPattern;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SourceActions.Action;
import net.netzgut.eclipse.mcp.internal.tools.TestJavaProject;

/// Each generator against the JDT of the running Eclipse. An update that changes one of JDT's internal operations
/// fails here.
@NullMarked
class SourceActionsTest {

    private static final String BASE = """
        package com.example;

        public abstract class Base {

            public Base() {
            }

            public Base(String label) {
            }

            public abstract void run();

            public String describe() {
                return "";
            }
        }
        """;

    private static final String PERSON = """
        package com.example;

        public class Person extends Base {

            private static int count;

            private String name;

            private int age;

            @Override
            public void run() {
            }
        }
        """;

    private static final String TASK = """
        package com.example;

        public class Task extends Base {
        }
        """;

    private @Nullable TestJavaProject project;

    @BeforeEach
    void createProject() throws CoreException {
        TestJavaProject created = new TestJavaProject("source-actions");
        created.write("com/example/Base.java", BASE);
        created.write("com/example/Person.java", PERSON);
        created.write("com/example/Task.java", TASK);
        this.project = created;
    }

    @AfterEach
    void deleteProject() throws CoreException {
        if (this.project != null) {
            this.project.close();
        }
    }

    @Test
    void shouldGenerateGettersAndSetters() throws CoreException {
        // ACT
        String text = generate(Action.ACCESSORS, "Person", List.of("name"), List.of(), List.of());

        // ASSERT
        assertTrue(text.contains("public String getName() {"), text);
        assertTrue(text.contains("public void setName(String name) {"), text);
    }

    @Test
    void shouldGenerateAConstructorFromFields() throws CoreException {
        // ACT
        String text = generate(Action.CONSTRUCTOR, "Person", List.of("name", "age"), List.of(), List.of());

        // ASSERT
        assertTrue(text.contains("public Person(String name, int age) {"), text);
        assertTrue(text.contains("this.name = name;"), text);
    }

    @Test
    void shouldGenerateAConstructorFromASuperConstructor() throws CoreException {
        // ACT
        String text = generate(Action.CONSTRUCTOR, "Person", List.of(), List.of(), List.of("(String)"));

        // ASSERT
        assertTrue(text.contains("public Person(String label) {"), text);
        assertTrue(text.contains("super(label);"), text);
    }

    @Test
    void shouldGenerateEqualsAndHashCodeFromTheInstanceFields() throws CoreException {
        // ACT
        String text = generate(Action.EQUALS_HASH_CODE, "Person", List.of(), List.of(), List.of());

        // ASSERT
        assertTrue(text.contains("public boolean equals(Object obj) {"), text);
        assertTrue(text.contains("Objects.hash("), text);
        assertEquals(text.indexOf("count"), text.lastIndexOf("count"), text);
    }

    @Test
    void shouldGenerateToString() throws CoreException {
        // ACT
        String text = generate(Action.TO_STRING, "Person", List.of(), List.of(), List.of());

        // ASSERT
        assertTrue(text.contains("public String toString() {"), text);
        assertTrue(text.contains("Person [name="), text);
    }

    @Test
    void shouldImplementEveryAbstractMethod() throws CoreException {
        // ACT
        String text = generate(Action.OVERRIDE, "Task", List.of(), List.of(), List.of());

        // ASSERT
        assertTrue(text.contains("public void run() {"), text);
        assertTrue(text.contains("describe") == false, text);
    }

    @Test
    void shouldOverrideANamedMethod() throws CoreException {
        // ACT
        String text = generate(Action.OVERRIDE, "Task", List.of(), List.of("describe()"), List.of());

        // ASSERT
        assertTrue(text.contains("public String describe() {"), text);
    }

    @Test
    void shouldRefuseAMemberThatExists() throws CoreException {
        // ARRANGE
        SourceActions.Generation generation =
            SourceActions.refactoring(request(Action.OVERRIDE, "Person", List.of(), List.of("run()"), List.of(), false),
                                      "Override");

        // ACT
        RefactoringStatus status = generation.checkFinalConditions(new NullProgressMonitor());

        // ASSERT
        assertTrue(status.hasFatalError());
        assertTrue(status.getMessageMatchingSeverity(RefactoringStatus.FATAL).startsWith("run() exists already in Person."),
                   status.toString());
    }

    @Test
    void shouldReplaceAMemberThatExistsInPlace() throws CoreException {
        // ACT
        String text = generate(request(Action.OVERRIDE, "Person", List.of(), List.of("run()"), List.of(), true));

        // ASSERT
        assertEquals(text.indexOf("public void run() {"), text.lastIndexOf("public void run() {"), text);
        assertTrue(text.contains("// TODO"), text);
    }

    @Test
    void shouldReadTheDefaultEqualsStyle() {
        // ACT
        CodeSettings.EqualsStyle style = CodeSettings.equalsStyle();

        // ASSERT
        assertTrue(style.objectsHash(), style.toString());
    }

    private String generate(Action action,
                            String typeName,
                            List<String> fields,
                            List<String> methods,
                            List<String> superConstructors) throws CoreException {
        return generate(request(action, typeName, fields, methods, superConstructors, false));
    }

    private static String generate(SourceActions.Request request) throws CoreException {
        SourceActions.Generation generation = SourceActions.refactoring(request, "Generate");
        RefactoringStatus status = generation.checkFinalConditions(new NullProgressMonitor());
        assertTrue(status.isOK(), status.toString());
        CompilationUnitChange change = (CompilationUnitChange) generation.createChange(new NullProgressMonitor());
        return change.getPreviewContent(new NullProgressMonitor());
    }

    private SourceActions.Request request(Action action,
                                          String typeName,
                                          List<String> fields,
                                          List<String> methods,
                                          List<String> superConstructors,
                                          boolean replace) throws CoreException {
        IType type = project().javaProject().findType("com.example." + typeName);
        List<IField> resolved = fields.stream().map(type::getField).toList();
        return new SourceActions.Request(action,
                                         type,
                                         resolved,
                                         true,
                                         true,
                                         methods.stream().map(MemberPattern::parse).toList(),
                                         superConstructors.stream().map(MemberPattern::parse).toList(),
                                         null,
                                         replace);
    }

    private TestJavaProject project() {
        TestJavaProject current = this.project;
        if (current == null) {
            throw new IllegalStateException("No project");
        }
        return current;
    }
}
